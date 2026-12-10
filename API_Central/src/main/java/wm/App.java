package wm;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

// API_Central: la api rest publica del sistema (la usan el Front, WM_W, postman...).
// Es un modulo aparte de WM_Central: recibe las peticiones y se las pasa a la central por la red interna.
//   - si API_Central se cae, la central sigue funcionando (riegos, sockets, kafka) sin enterarse
//   - si la central se cae, API_Central sigue viva y contesta 503 "WM_Central no disponible" (el Front lo muestra)
// Solo deja pasar las rutas de la api; el resto (ej. las ordenes del panel) no se exponen.
// Configuracion por variables de entorno:
//   CENTRAL_URL: direccion interna de la central (ej. http://central:8080, en railway http://wmcentral.railway.internal:8080)
//   PORT:        puerto de la api (si no hay, 8081)
public class App {
    // rutas publicas: /api/estaciones[/id[/clima|/clave]], /api/operarios, /api/riegos, /api/alertas, /api/mensajes, /api/auditoria
    private static final List<String> RUTAS = List.of("estaciones", "operarios", "riegos", "alertas", "mensajes", "auditoria");

    private static String central;
    private static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static volatile boolean centralCaida = false; // para escribir el aviso una vez, no en cada peticion

    public static void main(String[] args) throws IOException {
        //1.configuracion
        central = System.getenv("CENTRAL_URL");
        if (central == null || central.isBlank()) {
            System.out.println("Falta la variable de entorno CENTRAL_URL (ej. http://central:8080)");
            System.exit(1);
        }
        central = central.trim().replaceAll("/+$", "");
        int puerto = System.getenv("PORT") != null ? Integer.parseInt(System.getenv("PORT").trim()) : 8081;

        //2.servidor http con varios hilos (el front pide 6 rutas cada 2 s y puede haber muchos navegadores)
        HttpServer servidor = HttpServer.create(new InetSocketAddress(puerto), 0);
        servidor.createContext("/api", App::reenviar);
        servidor.createContext("/", ex -> responder(ex, 200, "{\"servicio\":\"API_Central\",\"estado\":\"OK\"}")); // salud
        servidor.setExecutor(Executors.newFixedThreadPool(16));
        servidor.start();
        System.out.println("API_Central en el puerto " + puerto + ", reenvia a WM_Central en " + central);
    }

    // pasa la peticion a la central tal cual (metodo, ruta, parametros y cuerpo) y devuelve su respuesta
    private static void reenviar(HttpExchange ex) throws IOException {
        try {
            String metodo = ex.getRequestMethod();
            if (metodo.equals("OPTIONS")) { // preflight de cors del navegador
                responder(ex, 200, "");
                return;
            }
            //1.solo las rutas de la api
            String[] partes = ex.getRequestURI().getPath().split("/"); // "/api/estaciones/WS-14" -> ["", "api", "estaciones", "WS-14"]
            if (partes.length < 3 || !RUTAS.contains(partes[2])) {
                responder(ex, 404, "{\"error\":\"Ruta no encontrada\"}");
                return;
            }
            String query = ex.getRequestURI().getRawQuery();
            String url = central + ex.getRequestURI().getRawPath() + (query == null ? "" : "?" + query);

            //2.misma peticion hacia la central. X-Forwarded-For: la ip de quien llama, para la auditoria de la central
            byte[] cuerpo = ex.getRequestBody().readAllBytes();
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("X-Forwarded-For", ipCliente(ex))
                    .method(metodo, cuerpo.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(cuerpo));
            String tipo = ex.getRequestHeaders().getFirst("Content-Type");
            if (tipo != null) req.header("Content-Type", tipo);
            HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());

            if (centralCaida) {
                centralCaida = false;
                System.out.println("WM_Central vuelve a responder");
            }
            responder(ex, resp.statusCode(), resp.body());
        } catch (Exception e) {
            //3.la central no contesta: la api sigue viva y lo dice
            if (!centralCaida) {
                centralCaida = true;
                System.out.println("WM_Central no disponible (" + e.getClass().getSimpleName() + "). Sigo atendiendo y respondo 503");
            }
            responder(ex, 503, "{\"error\":\"WM_Central no disponible\"}");
        }
    }

    // ip de quien hace la peticion. Si ya viene de un proxy (railway), la primera de X-Forwarded-For
    private static String ipCliente(HttpExchange ex) {
        String reenviada = ex.getRequestHeaders().getFirst("X-Forwarded-For");
        if (reenviada != null && !reenviada.isBlank()) return reenviada.split(",")[0].trim();
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }

    // json con cors (el front esta en otro dominio y el navegador lo exige)
    private static void responder(HttpExchange ex, int codigo, String cuerpo) throws IOException {
        byte[] bytes = cuerpo.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        ex.sendResponseHeaders(codigo, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) ex.getResponseBody().write(bytes);
        ex.close();
    }
}
