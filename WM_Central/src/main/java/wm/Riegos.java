package wm;

import java.sql.SQLException;

// que hacer con cada mensaje de riego que llega por kafka
// cada riego tiene su numero de operacion (OP-0007) y se apuntan sus pasos en Operaciones
public class Riegos {
    // ip del modulo que mando el mensaje que se esta procesando (cabecera "ip" de kafka), para la auditoria
    static final ThreadLocal<String> IP = new ThreadLocal<>();
    // ws con las que ahora mismo no nos entendemos (para avisar una vez al empezar y otra al recuperarse, no en cada mensaje)
    private static final java.util.Set<String> incomprensibles = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // clave del mensaje de kafka (el id de quien lo manda), por si el texto viene tan mal que no se sabe de quien es
    private static final ThreadLocal<String> CLAVE = new ThreadLocal<>();

    // lo llama el consumidor con cada mensaje
    public static void procesar(String topic, String mensaje, String ip, String clave) {
        IP.set(ip);
        CLAVE.set(clave);
        try {
            procesar(topic, mensaje);
        } finally {
            IP.remove();
            CLAVE.remove();
        }
    }

    // mensaje mal escrito: alerta en el panel y fila en la auditoria (para poder buscar luego que mando cada ws)
    private static void incorrecto(String topic, String mensaje, String[] c, String que) {
        Mensajes.alerta(que + ": " + mensaje);
        String quien = c.length > 1 ? c[1] : CLAVE.get();
        Auditoria.evento(IP.get(), quien, "MENSAJE_INCORRECTO", topic + ": \"" + mensaje + "\" (" + que + ")");
    }

    public static void procesar(String topic, String mensaje) {
        String[] c = mensaje.split("#");

        // mensaje cifrado de una ws: id_ws#cifrado (el id en claro para saber con que clave descifrar)
        boolean cifrado = c.length == 2 && Estaciones.buscar(c[0]) != null;
        if (cifrado) {
            String clave = Claves.de(c[0]);
            try {
                if (clave != null) {
                    mensaje = Cifrado.descifrar(c[1], clave);
                } else {
                    // sin clave: solo se acepta el final del riego que se corto al revocarla (telemetria y FIN)
                    String antigua = Claves.revocada(c[0]);
                    if (antigua == null) throw new IllegalStateException("la ws no tiene clave");
                    mensaje = Cifrado.descifrar(c[1], antigua);
                    if (mensaje.startsWith("FIN#")) Claves.olvidarRevocada(c[0]);
                    else if (!mensaje.startsWith("RIEGO#")) throw new IllegalStateException("clave revocada");
                }
            } catch (Exception e) {
                // clave distinta, revocada o mensaje cambiado por el camino: no se entiende
                if (incomprensibles.add(c[0])) Mensajes.alerta("Imposible conectar con " + c[0] + ". Mensajes no comprensibles");
                Auditoria.evento(IP.get(), c[0], "MENSAJE_NO_COMPRENSIBLE", topic + ": " + e.getMessage());
                return;
            }
            // vuelve a entenderse despues de un fallo: la clave vuelve a ser la buena
            if (incomprensibles.remove(c[0])) {
                Mensajes.alerta("Comunicacion con " + c[0] + " restablecida: mensajes comprensibles otra vez");
                Auditoria.evento(IP.get(), c[0], "COMUNICACION_RESTABLECIDA", topic);
            }
            c = mensaje.split("#");
        } else if (ClienteRegistry.activo() && !topic.equals(KafkaCentral.ERRORES)
                && (topic.equals(KafkaCentral.TELEMETRIA) || (c.length > 1 && Estaciones.buscar(c[1]) != null))) {
            // con la seguridad activa todo lo que manda una ws tiene que venir cifrado (los operarios no cifran)
            Mensajes.alerta("Mensaje sin cifrar de una estacion, se descarta: " + mensaje);
            Auditoria.evento(IP.get(), c.length > 1 ? c[1] : "?", "MENSAJE_SIN_CIFRAR", topic);
            return;
        }

        // error de otro modulo: ERROR#quien#texto -> a las alertas del panel
        if (topic.equals(KafkaCentral.ERRORES)) {
            String[] e = mensaje.split("#", 3); // el texto puede llevar # dentro
            if (e.length == 3) Mensajes.alerta("Error en " + e[1] + ": " + e[2]);
            else Mensajes.alerta("Error de otro modulo: " + mensaje);
            return;
        }

        if (topic.equals(KafkaCentral.SOLICITUDES)) {
            // RIEGO#origen#id_ws#segundos
            if (c[0].equals("RIEGO") && c.length == 4) {
                solicitarRiego(c[1], c[2], Integer.parseInt(c[3]));
            } else {
                incorrecto(topic, mensaje, c, "Solicitud con formato incorrecto");
            }
            return;
        }

        // telemetria del engine: CODIGO#id_ws#...
        if (c.length < 2) {
            incorrecto(topic, mensaje, c, "Telemetria sin id de estacion");
            return;
        }
        String idWS = c[1];
        switch (c[0]) {
            case "INICIADO":
                riegoIniciado(idWS);
                break;
            case "RECHAZADO":
                riegoRechazado(idWS, c.length > 2 ? c[2] : "");
                break;
            case "RIEGO":
                datosRiego(idWS, Double.parseDouble(c[2]), Double.parseDouble(c[3]));
                break;
            case "FIN":
                finRiego(idWS, c[2], c[3], c[4]);
                break;
            default:
                incorrecto(topic, mensaje, c, "Telemetria desconocida");
        }
    }

    // origen puede ser un fo, la propia ws o CENTRAL
    public static void solicitarRiego(String origen, String idWS, int segundos) {
        // nueva operacion: desde aqui todos los pasos de este riego llevan su numero
        String op = Operaciones.nueva(idWS, origen, segundos);
        Mensajes.add(op + " " + origen + " pide regar " + idWS + " durante " + segundos + "s");
        notificar(origen, "INFO#" + origen + "#" + idWS + "#Validando estacion");
        Operaciones.paso(op, "INFO a " + origen + ": validando estacion");

        //1.mirar quien lo pide: solo puede ser la central (panel), la propia estacion (su menu)
        //  o un operario dado de alta en la bd. cualquier otro se deniega
        if (!origen.equals("CENTRAL") && !origen.equals(idWS)) {
            try {
                String regionOperario = BaseDatos.regionOperario(origen); // null si no esta dado de alta
                if (regionOperario == null) {
                    denegar(op, origen, idWS, "OPERARIO_NO_EXISTE");
                    return;
                }
                Operaciones.paso(op, "El operario " + origen + " existe en la bd (" + regionOperario + ")");
                // un operario solo puede regar estaciones de su provincia
                String regionEstacion = Estaciones.region(idWS);
                if (regionEstacion != null && !regionEstacion.equals(regionOperario)) {
                    denegar(op, origen, idWS, "OTRA_PROVINCIA");
                    return;
                }
            } catch (SQLException e) {
                denegar(op, origen, idWS, "ERROR_BD");
                return;
            }
        }

        //2.mirar que la ws esta disponible y reservarla
        String motivo = Estaciones.reservar(idWS, origen, op);
        if (motivo != null) {
            denegar(op, origen, idWS, motivo);
            return;
        }
        Operaciones.paso(op, idWS + " esta disponible, queda reservada");

        //3.decirle al engine que empiece, se autoriza cuando conteste INICIADO
        KafkaCentral.orden(Estaciones.region(idWS), idWS, "INICIAR#" + idWS + "#" + origen + "#" + segundos);
        Operaciones.paso(op, "INICIAR enviado por " + KafkaCentral.ordenes(Estaciones.region(idWS))
                + (Claves.tiene(idWS) ? " (cifrado)" : ""));
        notificar(origen, "INFO#" + origen + "#" + idWS + "#Esperando confirmacion de la estacion");
        Operaciones.paso(op, "INFO a " + origen + ": esperando confirmacion de la estacion");
    }

    private static void riegoIniciado(String idWS) {
        String op = Estaciones.operacion(idWS); // antes de cambiar nada, saber de que operacion es
        String origen = Estaciones.empezarRiego(idWS);
        if (origen == null) return; // nadie pidio este riego
        Operaciones.paso(op, "INICIADO: " + idWS + " ha abierto la valvula");
        Mensajes.add(op + " " + idWS + " empieza a regar (" + origen + ")");
        notificar(origen, "AUTORIZADO#" + origen + "#" + idWS);
        Auditoria.evento(IP.get(), origen, "RIEGO_AUTORIZADO", idWS + " (" + op + ")");
        Operaciones.paso(op, "AUTORIZADO enviado a " + origen);
    }

    private static void riegoRechazado(String idWS, String motivo) {
        String op = Estaciones.operacion(idWS);
        String origen = Estaciones.terminarRiego(idWS);
        if (origen == null) return;
        Operaciones.paso(op, "RECHAZADO por la estacion: " + motivo);
        Mensajes.alerta(op + " " + idWS + " ha rechazado el riego: " + motivo);
        denegar(op, origen, idWS, "RECHAZADO");
    }

    private static void datosRiego(String idWS, double caudal, double volumen) {
        String op = Estaciones.operacion(idWS);
        String origen = Estaciones.actualizarRiego(idWS, caudal, volumen);
        if (origen == null) return;
        Operaciones.telemetria(op, volumen); // llega cada segundo, solo se cuenta
        // se lo reenvio al fo para que vea como va
        notificar(origen, "RIEGO#" + origen + "#" + idWS + "#" + caudal + "#" + volumen);
    }

    private static void finRiego(String idWS, String volumen, String duracion, String motivo) {
        String op = Estaciones.operacion(idWS);
        String origen = Estaciones.terminarRiego(idWS);
        if (origen == null) return;
        Operaciones.paso(op, "FIN: " + volumen + " L en " + duracion + "s (" + motivo + ")");
        Mensajes.add(op + " " + idWS + " ha terminado: " + volumen + " L en " + duracion + "s (" + motivo + ")");
        notificar(origen, "RESUMEN#" + origen + "#" + idWS + "#" + volumen + "#" + duracion + "#" + motivo);
        Operaciones.paso(op, "RESUMEN enviado a " + origen);
        // si acaba por tiempo o a mano ha ido bien, si no se ha cortado (averia, bloqueo...)
        boolean bien = motivo.equals("TIEMPO") || motivo.equals("MANUAL");
        Operaciones.terminar(op, bien ? "TERMINADA" : "CORTADA (" + motivo + ")");
    }

    // si una estacion no confirma el riego en 15 s se cancela (si no se quedaria reservada para siempre)
    // lo llama cada 5 s un hilo de la central
    public static void revisarReservas() {
        for (String[] r : Estaciones.cancelarReservasSinRespuesta(15000)) {
            String idWS = r[0], origen = r[1], op = r[2];
            Operaciones.paso(op, idWS + " no ha contestado en 15 s, se cancela la reserva");
            denegar(op, origen, idWS, "SIN_RESPUESTA");
        }
    }

    private static void denegar(String op, String origen, String idWS, String motivo) {
        Auditoria.evento(IP.get(), origen, "RIEGO_DENEGADO", idWS + ": " + motivo);
        Mensajes.alerta(op + " Denegado " + idWS + " a " + origen + ": " + motivo);
        // los errores que pide la guia, tal cual
        if (motivo.equals("FUERA_DE_SERVICIO")) Mensajes.alerta(idWS + " no disponible. WS fuera de servicio");
        else if (motivo.equals("DESCONECTADA")) Mensajes.alerta(idWS + " no disponible. WS desconectada");
        notificar(origen, "DENEGADO#" + origen + "#" + idWS + "#" + motivo);
        Operaciones.paso(op, "DENEGADO a " + origen + ": " + motivo);
        Operaciones.terminar(op, "DENEGADA (" + motivo + ")");
    }

    // key = origen para que a cada fo le lleguen en orden
    private static void notificar(String origen, String mensaje) {
        KafkaCentral.enviar(KafkaCentral.NOTIFICACIONES, origen, mensaje);
    }
}
