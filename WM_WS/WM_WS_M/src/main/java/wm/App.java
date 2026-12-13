package wm;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Scanner;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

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

    // release 2: seguridad
    private static SSLContext ssl;            // null = sin certificado, todo sin tls (release 1)
    private static ClienteRegistry registry;  // null = no hay REGISTRY_URL / REGISTRY_CLAVE
    // los cambia el hilo del menu y los lee el principal: volatile
    private static volatile String token = null;   // credencial que da el registry al darse de alta
    private static volatile String clave = null;   // clave AES que da la central al autenticarse (la usa el engine)
    private static volatile boolean pedirAutenticar = false; // el menu pide autenticarse (otra vez) en la central
    private static volatile boolean esperarMenu = false;     // la central pide token y no hay: no reintentar hasta usar el menu
    private static boolean revocadaAvisada = false;
    private static boolean rechazoEngineAvisado = false; // "Engine rechazado" se dice una vez, no en cada reintento del engine

    // ************************** CREDENCIALES **************************

    // el token y la clave se guardan en datos/ (en docker un volumen): si el monitor se reinicia,
    // no hace falta darse de alta otra vez ni pedir una clave nueva
    private static Path fichero(String que) {
        return Path.of("datos", que + "_" + idWS + ".txt");
    }

    private static String leer(String que) {
        try {
            String v = Files.readString(fichero(que)).trim();
            return v.isEmpty() ? null : v;
        } catch (IOException e) {
            return null;
        }
    }

    private static void guardar(String que, String valor) {
        try {
            if (valor == null) {
                Files.deleteIfExists(fichero(que));
            } else {
                Files.createDirectories(Path.of("datos"));
                Files.writeString(fichero(que), valor);
            }
        } catch (IOException e) {
            System.out.println("No se pudo guardar el " + que + ": " + e.getMessage());
        }
    }

    private static void setToken(String t) {
        token = t;
        guardar("token", t);
    }

    private static void setClave(String k) {
        clave = k;
        guardar("clave", k);
    }

    // OK#id#clave -> guardar la clave nueva
    private static void claveRecibida(String respuesta) {
        String[] c = respuesta.split("#");
        if (c.length >= 3) setClave(c[2]);
        revocadaAvisada = false;
    }

    // ************************** CENTRAL **************************

    // socket con la central: con tls si hay certificado. Si el certificado de la central no es el nuestro,
    // el handshake falla y no se manda nada
    private static Socket abrirSocket() throws IOException {
        Socket s = (ssl != null) ? ssl.getSocketFactory().createSocket() : new Socket();
        if (s instanceof SSLSocket t) {
            // ademas de fiarse del certificado, comprobar que es el de la direccion a la que conectamos
            // (el nombre tiene que estar en el certificado: central, localhost, *.proxy.rlwy.net...)
            SSLParameters p = t.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            t.setSSLParameters(p);
        }
        s.connect(new InetSocketAddress(ipCentral, puertoCentral), 3000); // max 3s para conectar
        s.setSoTimeout(5000); // max 5s esperando cada respuesta de central
        if (s instanceof SSLSocket t) t.startHandshake();
        return s;
    }

    // primer mensaje a la central:
    //   con clave guardada -> RECONECTAR#id#prueba (el id cifrado con la clave: demuestra que la tenemos)
    //   con token          -> AUTENTICAR#id#token#ubicacion#provincia (la central nos da una clave nueva)
    //   sin nada           -> REGISTRO de la release 1 (solo vale si la central no tiene registry)
    private static String saludo() throws Exception {
        if (clave != null && !pedirAutenticar) return "RECONECTAR#" + idWS + "#" + Cifrado.cifrar(idWS, clave);
        if (token != null) {
            pedirAutenticar = false;
            return "AUTENTICAR#" + idWS + "#" + token + "#" + ubicacion + "#" + region;
        }
        return "REGISTRO#" + idWS + "#" + ubicacion + "#" + region;
    }

    // Conecta con central, saluda y se identifica
    // Devuelve true si central nos acepta. Si nos rechaza de verdad, termina el programa
    private static boolean conectarCentral() {

        ultimoIntento = System.currentTimeMillis();

        try {
            Socket s = abrirSocket();
            Protocolo p = new Protocolo(s);
            String saludo = saludo();

            if (!p.enviarENQ() || !p.enviarTrama(saludo)) {
                System.out.println("CENTRAL no respondio al saludo");
                s.close();
                return false;
            }
            String respuesta = p.recibirTrama();

            // Sin respuesta no es un rechazo: la central puede estar arrancando
            // (el proxy de railway acepta la conexion y luego la cierra). Se reintenta
            if (respuesta == null) {
                System.out.println("Imposible conectar con WM_Central: no respondio. Reintento en 5 s");
                s.close();
                return false;
            }
            if (!respuesta.startsWith("OK#")) {
                s.close();
                return rechazo(saludo, respuesta);
            }

            // Ahora con la conexion aceptada la guardamos
            socketCentral = s;
            central = p;
            if (saludo.startsWith("AUTENTICAR")) {
                claveRecibida(respuesta);
                System.out.println("Estacion " + idWS + " autenticada en CENTRAL: clave de cifrado recibida");
            } else if (saludo.startsWith("RECONECTAR")) {
                System.out.println("Estacion " + idWS + " conectada otra vez a CENTRAL con su clave");
            } else {
                System.out.println("Estacion " + idWS + " registrada en CENTRAL");
            }

            averiaAvisada = false; // central nos acaba de registrar como DISPONIBLE
            intentosYaConectada = 0;

            return true;
        } catch (Exception e) {
            System.out.println("Imposible conectar con WM_Central (" + e.getMessage() + "). Reintento en 5 s");
            return false;
        }
    }

    // la central ha contestado KO#...: decide si se reintenta, si hay que usar el menu o si se termina
    private static boolean rechazo(String saludo, String respuesta) {
        String motivo = respuesta.substring(respuesta.lastIndexOf('#') + 1);

        // YA_CONECTADA justo tras reiniciar el monitor: la central aun no ha visto caer nuestra
        // conexion anterior (tarda hasta 5 s) y se arregla sola. Si sigue tras 3 intentos (10 s)
        // es que hay otro monitor de verdad con este ID
        if (motivo.equals("YA_CONECTADA") && ++intentosYaConectada < 3) {
            System.out.println("CENTRAL aun tiene abierta la conexion anterior de " + idWS + ". Reintento en 5 s");
            return false;
        }
        // la central ya no tiene nuestra clave (revocada o no la conoce): se tira y se usa el token
        if (saludo.startsWith("RECONECTAR")) {
            System.out.println("CENTRAL no acepta la clave guardada (" + motivo + "): hay que autenticarse otra vez");
            setClave(null);
            ultimoIntento = 0; // reintentar ya, con el token si lo hay
            return false;
        }
        if (motivo.equals("REGISTRY_NO_RESPONDE")) {
            System.out.println("CENTRAL no puede comprobar el token: WM_Registry no responde. Reintento en 5 s");
            return false;
        }
        // token malo, caducado o estacion dada de baja: darse de alta otra vez en el registry
        if (motivo.equals("TOKEN_CADUCADO") || motivo.equals("TOKEN_INCORRECTO") || motivo.equals("NO_REGISTRADA")) {
            System.out.println("Autenticacion rechazada por CENTRAL (" + motivo + "). Date de alta en WM_Registry (opcion 1 del menu)");
            setToken(null);
            esperarMenu = true;
            return false;
        }
        // la central tiene registry y no tenemos token
        if (motivo.equals("USA_AUTENTICAR")) {
            System.out.println("CENTRAL pide autenticacion con token: date de alta en WM_Registry (opcion 1 del menu)");
            esperarMenu = true;
            return false;
        }
        // rechazo de verdad (provincia desconocida, ID repetido...): reintentar no lo arregla
        System.out.println("CENTRAL rechaza la estacion: " + respuesta + ". El monitor termina");
        System.exit(1);
        return false;
    }

    // Central nunca escribe sin que preguntemos nosotros, asi que si al leer
    // nos pasa -1 o un error, es porque se cerró
    private static boolean centralViva() {
        // con tls no se mira asi (leer con timeout de 1 ms puede romper la sesion tls):
        // el mensaje de vida de cada segundo ya detecta la caida
        if (socketCentral instanceof SSLSocket) return true;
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
    // (asi tambien se detecta si se corta la red sin que se cierre el socket).
    // Si la central nos ha revocado la clave, nos lo dice aqui
    private static boolean enviarVida() {
        try {
            if (!central.enviarTrama("VIDA#" + idWS)) return false;
            String r = central.recibirTrama();
            if (r == null) return false;
            if (r.endsWith("#CLAVE_REVOCADA") && !revocadaAvisada) {
                revocadaAvisada = true;
                setClave(null); // el engine deja de usarla en la siguiente comprobacion de salud
                System.out.println(">> CENTRAL ha revocado la clave de " + idWS
                        + ": estacion fuera de servicio. Autenticate otra vez (opcion 3 del menu)");
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // opcion del menu con la conexion abierta (por ejemplo tras revocar la clave): AUTENTICAR por la misma conexion
    private static void reautenticar() {
        pedirAutenticar = false;
        String r = null;
        try {
            if (central.enviarTrama("AUTENTICAR#" + idWS + "#" + token + "#" + ubicacion + "#" + region)) {
                r = central.recibirTrama();
            }
        } catch (IOException e) {
            // r sigue a null
        }
        if (r == null) {
            System.out.println("CENTRAL no respondio a la autenticacion");
            cerrarCentral();
            return;
        }
        if (r.startsWith("OK#")) {
            claveRecibida(r);
            System.out.println("Estacion " + idWS + " autenticada en CENTRAL: clave de cifrado nueva");
            return;
        }
        String motivo = r.substring(r.lastIndexOf('#') + 1);
        System.out.println("Autenticacion rechazada por CENTRAL: " + motivo);
        if (motivo.equals("TOKEN_CADUCADO") || motivo.equals("TOKEN_INCORRECTO") || motivo.equals("NO_REGISTRADA")) {
            setToken(null);
            System.out.println("Date de alta otra vez en WM_Registry (opcion 1 del menu)");
        }
    }

    // Se llama una vez por segundo. Comprueba la conexion, reconecta si hace falta
    // y avisa a central si el estado de averia ccambió. Nunca lanza excepciones.
    private static void mantenerCentral() {
        // 1) Si estabamos conectados, comprueba que central sigue ahi
        if (central != null && !centralViva()) {
            System.out.println("Imposible conectar con WM_Central. Reintentando cada 5 s ...");
            cerrarCentral();
        }

        // 2) Si no estamos conectados reintenta (max c/5 s). Si la central pide un token
        // que no tenemos, se espera a que se use el menu
        if (central == null) {
            if (esperarMenu) {
                if (!pedirAutenticar) return;
                esperarMenu = false;
                ultimoIntento = 0;
            }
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
        // 4) El menu pide autenticarse otra vez
        else if (pedirAutenticar && token != null) {
            reautenticar();
        }
        // 5) Si no hemos mandado nada mensaje de vida (max 1 p s)
        else if (System.currentTimeMillis() - ultimaVida >= 1000) {
            ultimaVida = System.currentTimeMillis();
            if (!enviarVida()) {
                System.out.println("No se pudo mandar el mensaje de vida a CENTRAL");
                cerrarCentral();
            }
        }
    }

    // ************************** ENGINE **************************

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
                if (!rechazoEngineAvisado) {
                    System.out.println("Engine rechazado: la estacion aun no esta registrada en CENTRAL (opcion 1 o 3 del menu; el Engine sigue reintentando)");
                    rechazoEngineAvisado = true;
                }
                return;
            }
            rechazoEngineAvisado = false;
            // tambien la region y la clave de cifrado (vacia si no hay)
            String claveEngine = clave;
            engine.enviarTrama("ID#" + idWS + "#" + ubicacion + "#" + region + "#" + (claveEngine == null ? "" : claveEngine));
            System.out.println("Engine conectado");

            // Comprobacion de salud cada segundo
            while (true) {
                // si la clave ha cambiado (autenticacion nueva o revocada), se le pasa al engine
                String k = clave;
                if (!Objects.equals(k, claveEngine)) {
                    engine.enviarTrama("CLAVE#" + idWS + "#" + (k == null ? "" : k));
                    if (engine.recibirTrama() == null) {
                        System.out.println("El Engine cerro la conexion");
                        return;
                    }
                    claveEngine = k;
                }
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

    // ************************** MENU **************************

    private static void menu() {
        Scanner sc = new Scanner(System.in);
        while (sc.hasNextLine()) {
            switch (sc.nextLine().trim()) {
                case "1":
                    alta();
                    break;
                case "2":
                    baja();
                    break;
                case "3":
                    if (token == null) {
                        System.out.println("Primero date de alta en WM_Registry (opcion 1)");
                    } else {
                        pedirAutenticar = true;
                        System.out.println("Autenticando en CENTRAL...");
                    }
                    break;
                case "4":
                    System.out.println(idWS + " (" + ubicacion + ", " + region + ")"
                            + " | Registry: " + (token != null ? "con token" : "sin token")
                            + " | Central: " + (central != null ? "conectada" : "desconectada")
                            + " | Clave de cifrado: " + (clave != null ? "si" : revocadaAvisada ? "REVOCADA" : "no"));
                    break;
                case "5":
                    // salir del menu sin parar el monitor (estacion.sh corta la conexion al ver este texto)
                    System.out.println("Has salido del menu (el monitor sigue funcionando)");
                    continue;
                case "":
                    break;
                default:
                    System.out.println("Opcion no valida");
            }
            mostrarMenu();
        }
    }

    private static void mostrarMenu() {
        System.out.println();
        System.out.println("1) Alta en WM_Registry  2) Baja en WM_Registry  3) Autenticarse en CENTRAL  4) Ver estado  5) Salir del menu");
        System.out.println("Opcion:");
    }

    // alta por https: el registry devuelve el token, y con el la estacion se autentica en la central
    private static void alta() {
        if (registry == null) {
            System.out.println("Falta REGISTRY_URL o REGISTRY_CLAVE (mira .env.ejemplo)");
            return;
        }
        try {
            setToken(registry.alta(idWS, ubicacion, region));
            System.out.println("Alta en WM_Registry correcta: token recibido. Autenticando en CENTRAL...");
            pedirAutenticar = true;
        } catch (Exception e) {
            System.out.println("WM_Registry no responde o rechaza el alta: " + e.getMessage());
        }
    }

    private static void baja() {
        if (registry == null) {
            System.out.println("Falta REGISTRY_URL o REGISTRY_CLAVE (mira .env.ejemplo)");
            return;
        }
        try {
            registry.baja(idWS);
            setToken(null);
            System.out.println("Baja en WM_Registry hecha: para autenticarse otra vez hay que darse de alta");
        } catch (Exception e) {
            System.out.println("WM_Registry no responde o rechaza la baja: " + e.getMessage());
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

        // 2) Seguridad: certificado, registry y credenciales guardadas
        try {
            ssl = Seguridad.contexto();
        } catch (Exception e) {
            System.out.println("No se puede cargar el certificado " + System.getenv("CERT_FILE") + ": " + e.getMessage());
            System.exit(1);
        }
        System.out.println(ssl != null ? "TLS con el certificado " + System.getenv("CERT_FILE")
                : "Sin CERT_FILE: conexiones sin TLS (como en la release 1)");
        String urlRegistry = System.getenv("REGISTRY_URL");
        String claveRegistry = System.getenv("REGISTRY_CLAVE");
        if (urlRegistry != null && !urlRegistry.isBlank() && claveRegistry != null && !claveRegistry.isBlank()) {
            registry = new ClienteRegistry(urlRegistry, claveRegistry, ssl);
        }
        token = leer("token");
        clave = leer("clave");

        // 3) Menu en otro hilo: el principal sigue con la central y el engine
        Thread hiloMenu = new Thread(App::menu);
        hiloMenu.setDaemon(true);
        hiloMenu.start();
        mostrarMenu();

        // 4) Primera conexion. Si central no esta, se reintentara mas tarde
        // (si nos rechaza de verdad, conectarCentral termina el programa)
        conectarCentral();

        // 5) Servidor para el engine. accept() espera como mucho 1s,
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
                    // tras un rechazo no se repite: el engine vuelve a intentarlo enseguida
                    if (!rechazoEngineAvisado) System.out.println("Esperando al Engine en el puerto " + puertoEngine + "...");
                } catch (SocketTimeoutException e) {
                    // en 1s no ha llegado ningun engine, entonces damos otra vuelta
                }
            }
        } catch (IOException e) {
            System.out.println("No se puede abrir el puerto " + puertoEngine + ": " + e.getMessage());
        }
    }
}
