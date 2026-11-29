package wm;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
public class App {

    // Datos de la estacion (llegan por argumento)
    private static String ipCentral;
    private static int puertoCentral;
    private static String idWS;
    private static String ubicacion;
    private static String region; // provincia de la estacion, el engine solo recibe las ordenes de su provincia
    private static long ultimoIntento = 0; // para no reintentar mas de una vez cada 5s
    private static long ultimaVida = 0;    // ultimo mensaje de vida a central (uno por segundo)

    // enAveria = lo que le pasa al engine
    // averiaAvisada = lo que cree central
    private static boolean enAveria = false;
    private static boolean averiaAvisada = false;

    // Conexion con central: null mientras no estemos conectados
    private static Socket socketCentral = null;
    private static Protocolo central = null;

    private static int intentosYaConectada = 0; // registros seguidos respondidos con YA_CONECTADA

    // Conecta con central, saluda y se registra
    // Devuelve true si central nos acepta. Nunca tira excepciones
    // Conecta con central, saluda y se registra
    // Devuelve true si central nos acepta. Si nos rechaza de verdad, termina el programa
    // conexion anterior (tarda hasta 5 s) y se arregla sola. Si sigue tras 3 intentos (10 s)
    private static boolean conectarCentral() {

        ultimoIntento = System.currentTimeMillis();

        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(ipCentral, puertoCentral), 3000); // max 3s para conectar
            s.setSoTimeout(5000); // max 5s esperando cada respuesta de central
            Protocolo p = new Protocolo(s);

            if (!p.enviarENQ() || !p.enviarTrama("REGISTRO#" + idWS + "#" + ubicacion + "#" + region)) {
                System.out.println("CENTRAL no respondio al saludo");
                s.close();
                return false;
            }
            String respuesta = p.recibirTrama();

            // Sin respuesta no es un rechazo: la central puede estar arrancando
            // (el proxy de railway acepta la conexion y luego la cierra). Se reintenta
            if (respuesta == null) {
                System.out.println("CENTRAL no respondio al registro. Reintento en 5 s");
                s.close();
                return false;
            }
            if (!respuesta.startsWith("OK#")) {
                s.close();
                // YA_CONECTADA justo tras reiniciar el monitor: la central aun no ha visto caer nuestra
                // conexion anterior (tarda hasta 5 s) y se arregla sola. Si sigue tras 3 intentos (15 s)
                // es que hay otro monitor de verdad con este ID
                if (respuesta.endsWith("#YA_CONECTADA") && ++intentosYaConectada < 3) {
                    System.out.println("CENTRAL aun tiene abierta la conexion anterior de " + idWS + ". Reintento en 5 s");
                    return false;
                }
                // rechazo de verdad (provincia desconocida, ID repetido...): reintentar no lo arregla
                System.out.println("Registro rechazado: " + respuesta + ". El monitor termina");
                System.exit(1);
            }

            // Ahora con el registro confirmado guardamos la conexion
            socketCentral = s;
            central = p;
            System.out.println("Estacion " + idWS + " registrada en CENTRAL");

            averiaAvisada = false; // central nos acaba de registrar como DISPONIBLE
            intentosYaConectada = 0;

            return true;
        } catch (IOException e) {
            System.out.println("CENTRAL no disponible (" + e.getMessage() + ")");
            return false;
        }
    }

    // Central nunca escribe sin que preguntemos nosotros, asi que si al leer
    // nos pasa -1 o un error, es porque se cerró
    private static boolean centralViva() {
        try {
            socketCentral.setSoTimeout(1); // mirar sin quedarnos esperando
            return socketCentral.getInputStream().read() != -1;
        } catch (SocketTimeoutException e) {
            return true; // no habia nada que leer: la conexion sigue abierta
        } catch (IOException e) {
            return false;
        } finally {
            try {
                socketCentral.setSoTimeout(5000); // volver al timeout normal
            } catch (IOException e) {
                // el socket ya esta cerrado
            }
        }
    }

    // Cierra la conexion con central y deja los atributos a null
    private static void cerrarCentral() {
        try {
            if (socketCentral != null) socketCentral.close();
        } catch (IOException e) {
            // ya estaba cerrado
        }
        socketCentral = null;
        central = null;
    }

    // Envia un aviso a central y muestra su respuesta. Nunca lanza excepciones.
    private static boolean avisarCentral(String mensaje) {
        try {
            if (!central.enviarTrama(mensaje)) return false;
            String respuesta = central.recibirTrama();
            System.out.println("CENTRAL respondio a " + mensaje + ": " + respuesta);
            return respuesta != null;
        } catch (IOException e) {
            return false;
        }
    }

    // Mensaje de vida: si central pasa 5s sin recibir nada nuestro nos da por desconectados
    // (asi tambien se detecta si se corta la red sin que se cierre el socket)
    private static boolean enviarVida() {
        try {
            return central.enviarTrama("VIDA#" + idWS) && central.recibirTrama() != null;
        } catch (IOException e) {
            return false;
        }
    }

    // Se llama una vez por segundo. Comprueba la conexion, reconecta si hace falta
    // y avisa a central si el estado de averia ccambió. Nunca lanza excepciones.
    private static void mantenerCentral() {
        // 1) Si estabamos conectados, comprueba que central sigue ahi
        if (central != null && !centralViva()) {
            System.out.println("Conexion con CENTRAL perdida. Reintentando cada 5s ...");
            cerrarCentral();
        }

        // 2) Si no estamos conectados reintenta (max c/5 s)
        if (central == null) {
            if (System.currentTimeMillis() - ultimoIntento < 5000) return;
            if (!conectarCentral()) return;
        }

        // 3) Avisar solo si lo que sabe central no coincide con la realidad
        if (enAveria != averiaAvisada) {
            String mensaje = (enAveria ? "AVERIA#" : "RESUELTO#") + idWS;
            if (avisarCentral(mensaje)) {
                averiaAvisada = enAveria;
            } else {
                System.out.println("No se pudo avisar a CENTRAL de " + mensaje);
                cerrarCentral();
            }
        }
        // 4) Si no hemos mandado nada mensaje de vida (max 1 p s)
        else if (System.currentTimeMillis() - ultimaVida >= 1000) {
            ultimaVida = System.currentTimeMillis();
            if (!enviarVida()) {
                System.out.println("No se pudo mandar el mensaje de vida a CENTRAL");
                cerrarCentral();
            }
        }
    }

    // Atiende a un engine hasta que deja de responder
    private static void atenderEngine(Socket socketEngine) {
        try (socketEngine) {
            socketEngine.setSoTimeout(3000); // si tarda mas de 3s, salta SocketTimeoutException
            Protocolo engine = new Protocolo(socketEngine);

            // Saludo e identificacion
            if (!engine.esperarENQ() || !"CONECTAR".equals(engine.recibirTrama())) {
                System.out.println("Conexion rechazada: no es un Engine");
                return;
            }
            // Si central aun no nos aceptó el engine tiene que esperar
            if (central == null) {
                engine.enviarTrama("KO#NO_REGISTRADA");
                System.out.println("Engine rechazado: la estacion aun no esta registrada en CENTRAL");
                return;
            }
            engine.enviarTrama("ID#" + idWS + "#" + ubicacion + "#" + region); // tambien la region
            System.out.println("Engine conectado");

            // Comprobacion de salud cada segundo
            while (true) {
                engine.enviarTrama("SALUD#" + idWS);
                String r = engine.recibirTrama();
                if (r == null) {
                    System.out.println("El Engine cerro la conexion");
                    return;
                }
                enAveria = !r.startsWith("OK#");
                mantenerCentral();
                Thread.sleep(1000);
            }
        } catch (SocketTimeoutException e) {
            System.out.println("Engine sin respuesta");
        } catch (IOException e) {
            System.out.println("Engine perdido: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ************************** MAIN **************************

        public static void main(String[] args) {
        // 1) Argumentos
        if (args.length < 4) {
            System.out.println("Uso: java wm.App <puerto_engine> <ip_central:puerto> <id_ws> <ubicacion> [region]");
            System.exit(1);
        }
        String[] datosCentral = args[1].split(":");
        if (datosCentral.length != 2) {
            System.out.println("Error: la central debe indicarse como IP:PUERTO");
            System.exit(1);
        }
        ipCentral = datosCentral[0];
        puertoCentral = Integer.parseInt(datosCentral[1]);
        idWS = args[2];
        ubicacion = args[3];
        region = args.length >= 5 ? args[4].toUpperCase() : "ALICANTE"; // provincia, si no se dice ALICANTE
        int puertoEngine = Integer.parseInt(args[0]);

        // 2) Primer registro. Si central no esta, se reintentara mas tarde
        // (si nos rechaza de verdad, conectarCentral termina el programa)

        conectarCentral();

        // 3) Servidor para el engine. accept() espera como mucho 1s,
        // asi aunque no haya engine se sigue vigilando la conexion con central
        try (ServerSocket servidorEngine = new ServerSocket(puertoEngine)) {
            servidorEngine.setSoTimeout(1000);
            System.out.println("Esperando al Engine en el puerto " + puertoEngine + "...");

            while (true) {
                mantenerCentral();
                try {
                    Socket socketEngine = servidorEngine.accept();
                    atenderEngine(socketEngine); // vuelve cuando perdemos al engine
                    enAveria = true;              // sin engine la estacion no funciona
                    mantenerCentral();
                    System.out.println("Esperando al Engine en el puerto " + puertoEngine + "...");
                } catch (SocketTimeoutException e) {
                    // en 1s no ha llegado ningun engine, entonces damos otra vuelta
                }
            }
        } catch (IOException e) {
            System.out.println("No se puede abrir el puerto " + puertoEngine + ": " + e.getMessage());
        }
    }
}