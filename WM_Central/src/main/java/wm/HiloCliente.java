package wm;

import java.net.*;

//esto seria un hilo por monitor conectado
public class HiloCliente extends Thread {
    private Socket skCliente;
    private String idWS = null; // ID de la estacion de esta conexion (null hasta que se registre)
    private String ip;          // desde donde se conecta el monitor, para la auditoria

    public HiloCliente(Socket skCliente) {
        this.skCliente = skCliente;
        this.ip = skCliente.getInetAddress().getHostAddress();
    }

    public void run() {
        try {
            Protocolo protocolo = new Protocolo(skCliente);
            // el monitor manda un mensaje de vida cada segundo: si en 5s no llega nada
            // (se ha caido o se ha cortado la red) la lectura salta y la ws pasa a DESCONECTADA
            skCliente.setSoTimeout(5000);

            // 1. Saludo inicial: el Monitor manda ENQ y le contestamos ACK
            if (!protocolo.esperarENQ()) {
                System.out.println("Conexion rechazada: no empezo con ENQ");
                skCliente.close();
                return;
            }

            // 2. Conexion persistente: atender peticiones hasta que el Monitor se vaya
            String mensaje;
            while ((mensaje = protocolo.recibirTrama()) != null) {
                // los mensajes de vida llegan cada segundo de cada estacion, no se escriben
                if (!mensaje.startsWith("VIDA#")) System.out.println("Recibido: " + mensaje);
                String respuesta = procesar(mensaje.split("#"));

                // Si tras los reintentos no llega la respuesta, damos la conexion por perdida
                if (!protocolo.enviarTrama(respuesta)) break;
            }
        } catch (SocketTimeoutException e) {
            Mensajes.alerta((idWS != null ? idWS : "Un monitor") + " lleva 5 s sin mandar mensajes de vida");
        } catch (Exception e) {
            System.out.println("Error: " + e.toString());
        }

        // 3. Fin de la conexion (EOT, socket cerrado o error): la WS pasa a DESCONECTADA
        if (idWS != null) {
            Estaciones.desconectar(idWS);
        }
        try {
            skCliente.close();
        } catch (Exception e) {
            // ya estaba cerrado
        }
    }

    // comprobar el token con el registry y, si es bueno, dar a la ws su clave de cifrado
    private String autenticar(String[] campos) {
        if (campos.length < 5) return "KO#FORMATO_INCORRECTO";
        String id = campos[1], token = campos[2], ubicacion = campos[3], region = campos[4].toUpperCase();
        if (!ClienteRegistry.activo()) return "KO#" + id + "#SIN_REGISTRY";
        // en una conexion solo se puede autenticar una ws (la misma puede repetir si le revocan la clave)
        if (idWS != null && !idWS.equals(id)) return "KO#" + id + "#ID_INCORRECTO";
        if (!KafkaCentral.esRegion(region)) return "KO#" + id + "#REGION_DESCONOCIDA";

        //1.preguntar al registry si el token es bueno
        String motivo = ClienteRegistry.validar(id, token);
        if (motivo != null) {
            Auditoria.evento(ip, id, "AUTENTICACION_FALLIDA", motivo);
            Mensajes.alerta("Autenticacion fallida de " + id + " desde " + ip + ": " + motivo);
            return "KO#" + id + "#" + motivo;
        }

        //2.registrarla (o volver a ponerla en marcha si era una reautenticacion)
        if (idWS == null) {
            Estaciones.quitarRevocada(id);
            String respuesta = Estaciones.registrar(id, ubicacion, region);
            if (!respuesta.startsWith("OK#")) {
                Auditoria.evento(ip, id, "AUTENTICACION_FALLIDA", respuesta);
                return respuesta;
            }
            idWS = id;
        } else {
            Estaciones.quitarRevocada(id);
        }

        //3.clave aes nueva y unica para esta ws
        try {
            String clave = Claves.nueva(id);
            Auditoria.evento(ip, id, "AUTENTICACION_OK", ubicacion + " (" + region + ")");
            return "OK#" + id + "#" + clave;
        } catch (Exception e) {
            return "KO#" + id + "#ERROR_CLAVE";
        }
    }

    // la central se ha caido y ha vuelto (o el monitor se ha reiniciado): la ws ya estaba autenticada y tiene su clave
    // guardada, asi que no hace falta token ni registry. RECONECTAR#id#prueba, prueba = el id cifrado con su clave
    // (solo la ws que tiene la clave buena puede hacerla)
    private String reconectar(String[] campos) {
        if (campos.length < 3) return "KO#FORMATO_INCORRECTO";
        String id = campos[1];
        if (idWS != null && !idWS.equals(id)) return "KO#" + id + "#ID_INCORRECTO";
        String clave = Claves.de(id);
        if (clave == null || Estaciones.buscar(id) == null) {
            // no tiene clave (revocada, o nunca se autentico): tiene que registrarse y autenticarse otra vez
            Auditoria.evento(ip, id, "RECONEXION_FALLIDA", "no tiene clave");
            return "KO#" + id + "#NO_AUTENTICADA";
        }
        try {
            if (!Cifrado.descifrar(campos[2], clave).equals(id)) throw new IllegalStateException("prueba distinta");
        } catch (Exception e) {
            Auditoria.evento(ip, id, "RECONEXION_FALLIDA", "prueba incorrecta");
            Mensajes.alerta("Reconexion fallida de " + id + " desde " + ip + ": la prueba no se descifra con su clave");
            return "KO#" + id + "#PRUEBA_INCORRECTA";
        }
        if (idWS == null) {
            Estacion ws = Estaciones.buscar(id);
            String respuesta = Estaciones.registrar(id, ws.getUbicacion(), ws.getRegion());
            if (!respuesta.startsWith("OK#")) return respuesta;
            idWS = id;
        }
        Auditoria.evento(ip, id, "RECONEXION_OK", "con la clave que ya tenia");
        return "OK#" + id;
    }

    // Decide que hacer con cada peticion y devuelve la respuesta para el Monitor
    private String procesar(String[] campos) {
        String codigo = campos[0];

        // release 2: AUTENTICAR#id#token#ubicacion#provincia -> OK#id#clave_aes o KO#id#motivo
        if (codigo.equals("AUTENTICAR")) return autenticar(campos);
        // RECONECTAR#id#prueba -> OK#id (sigue con la clave que tenia) o KO#id#NO_AUTENTICADA
        if (codigo.equals("RECONECTAR")) return reconectar(campos);

        // registro sin token de la release 1: solo si la central no tiene registry configurado
        if (codigo.equals("REGISTRO") && ClienteRegistry.activo()) {
            Auditoria.evento(ip, campos.length > 1 ? campos[1] : "?", "AUTENTICACION_FALLIDA", "intenta REGISTRO sin token");
            return "KO#" + (campos.length > 1 ? campos[1] : "") + "#USA_AUTENTICAR";
        }
        if (codigo.equals("REGISTRO")) {
            if (campos.length < 3) return "KO#FORMATO_INCORRECTO";
            if (idWS != null) return "KO#" + idWS + "#YA_REGISTRADA";
            // provincia: 4o campo (si no viene, ALICANTE). Solo las que tenemos
            String region = campos.length >= 4 ? campos[3].toUpperCase() : "ALICANTE";
            if (!KafkaCentral.esRegion(region)) return "KO#" + campos[1] + "#REGION_DESCONOCIDA";
            String respuesta = Estaciones.registrar(campos[1], campos[2], region);
            if (respuesta.startsWith("OK#")) idWS = campos[1];
            return respuesta;
        }

        // El resto de peticiones solo se aceptan despues de registrarse y con su propio ID
        if (idWS == null) return "KO#NO_REGISTRADA";
        if (campos.length < 2 || !campos[1].equals(idWS)) return "KO#" + idWS + "#ID_INCORRECTO";

        switch (codigo) {
            case "VIDA": // mensaje de vida, solo hay que contestar
                // si la central le ha revocado la clave se lo decimos: tiene que volver a autenticarse
                if (ClienteRegistry.activo() && !Claves.tiene(idWS)) return "KO#" + idWS + "#CLAVE_REVOCADA";
                return "OK#" + idWS;
            case "AVERIA":
                Estaciones.averia(idWS);
                return "OK#" + idWS;
            case "RESUELTO":
                Estaciones.resuelto(idWS);
                return "OK#" + idWS;
            default:
                return "KO#" + idWS + "#CODIGO_DESCONOCIDO";
        }
    }
}
