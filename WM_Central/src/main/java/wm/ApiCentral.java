package wm;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

// API_Central: api rest de la central (release 2). la usan el Front y WM_W
//   GET    /api/estaciones               -> todas las estaciones
//   GET    /api/estaciones/WS-14         -> una estacion
//   PUT    /api/estaciones/WS-14/clima   -> WM_W avisa de mal tiempo (?motivo=lluvia)
//   DELETE /api/estaciones/WS-14/clima   -> WM_W avisa de que el tiempo vuelve a ser bueno
//   GET    /api/operarios                -> operarios dados de alta
//   GET    /api/riegos                   -> ultimos riegos con sus pasos
//   GET    /api/alertas                  -> ultimas alertas
//   POST   /api/alertas?origen=WM_W&texto=...  -> otro modulo avisa de un error (ej. OpenWeather no disponible)
//   GET    /api/mensajes                 -> ultimos mensajes de actividad normal
//   DELETE /api/estaciones/WS-14/clave   -> revocar la clave de cifrado de una ws
//   GET    /api/auditoria                -> ultimos eventos de auditoria
// todo devuelve json. va en el mismo servidor http que el panel
public class ApiCentral {

    public static void registrar(HttpServer servidor) {
        servidor.createContext("/api/estaciones", ApiCentral::estaciones);
        servidor.createContext("/api/operarios", ApiCentral::operarios);
        servidor.createContext("/api/riegos", ApiCentral::riegos);
        servidor.createContext("/api/alertas", ApiCentral::alertas);
        servidor.createContext("/api/mensajes", ApiCentral::mensajes);
        servidor.createContext("/api/auditoria", ApiCentral::auditoria);
    }

    // /api/estaciones[/id[/clima]]
    private static void estaciones(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        // "/api/estaciones/WS-14/clima" -> ["", "api", "estaciones", "WS-14", "clima"]
        String[] partes = ex.getRequestURI().getPath().split("/");
        String metodo = ex.getRequestMethod();

        if (partes.length == 3 && metodo.equals("GET")) {
            StringBuilder json = new StringBuilder("[");
            synchronized (Estaciones.class) { // leerlas todas sin que cambien a medias
                List<Estacion> lista = new ArrayList<>(Estaciones.todas());
                lista.sort(Comparator.comparing(Estacion::getId));
                for (int i = 0; i < lista.size(); i++) {
                    if (i > 0) json.append(",");
                    json.append(json(lista.get(i)));
                }
            }
            PanelWeb.responder(ex, 200, "application/json; charset=utf-8", json.append("]").toString());
            return;
        }

        if (partes.length < 4) {
            error(ex, 405, "Metodo no permitido");
            return;
        }
        String id = partes[3];

        if (partes.length == 4 && metodo.equals("GET")) {
            String json;
            synchronized (Estaciones.class) {
                Estacion ws = Estaciones.buscar(id);
                json = ws == null ? null : json(ws);
            }
            if (json == null) error(ex, 404, "No existe la estacion " + id);
            else PanelWeb.responder(ex, 200, "application/json; charset=utf-8", json);
            return;
        }

        if (partes.length == 5 && partes[4].equals("clima")) {
            boolean existe;
            if (metodo.equals("PUT")) {
                String motivo = PanelWeb.parametros(ex.getRequestURI().getRawQuery()).getOrDefault("motivo", "mal tiempo");
                existe = Estaciones.alertaClima(id, motivo);
                if (existe) Auditoria.evento(ip(ex), id, "ALERTA_CLIMA", "WM_W: " + motivo);
            } else if (metodo.equals("DELETE")) {
                existe = Estaciones.finClima(id);
                if (existe) Auditoria.evento(ip(ex), id, "FIN_ALERTA_CLIMA", "WM_W");
            } else {
                error(ex, 405, "Usa PUT o DELETE");
                return;
            }
            if (!existe) error(ex, 404, "No existe la estacion " + id);
            else PanelWeb.responder(ex, 200, "application/json; charset=utf-8", "{\"resultado\":\"OK\"}");
            return;
        }
        if (partes.length == 5 && partes[4].equals("clave") && metodo.equals("DELETE")) {
            if (!Estaciones.revocar(id, ip(ex))) error(ex, 404, "No existe la estacion " + id);
            else PanelWeb.responder(ex, 200, "application/json; charset=utf-8", "{\"resultado\":\"Clave revocada\"}");
            return;
        }
        error(ex, 404, "Ruta no encontrada");
    }

    private static void mensajes(HttpExchange ex) throws IOException {
        if (preflight(ex) || !soloGet(ex)) return;
        PanelWeb.responder(ex, 200, "application/json; charset=utf-8", lista(Mensajes.ultimos()));
    }

    // /api/auditoria?quien=WS-08&accion=MENSAJE_INCORRECTO&ip=...&desde=2026-12-07 09:00&hasta=...&texto=...&limite=100
    private static void auditoria(HttpExchange ex) throws IOException {
        if (preflight(ex) || !soloGet(ex)) return;
        java.util.Map<String, String> p = PanelWeb.parametros(ex.getRequestURI().getRawQuery());
        try {
            int limite = Math.min(Integer.parseInt(p.getOrDefault("limite", "100")), 1000);
            PanelWeb.responder(ex, 200, "application/json; charset=utf-8", Auditoria.json(p.get("quien"), p.get("accion"),
                    p.get("ip"), p.get("desde"), p.get("hasta"), p.get("texto"), limite));
        } catch (Exception e) {
            error(ex, 400, "Consulta de auditoria no valida: " + e.getMessage());
        }
    }

    // ip de quien hace la peticion http (WM_W, el front, postman...), para la auditoria
    static String ip(HttpExchange ex) {
        String reenviada = ex.getRequestHeaders().getFirst("X-Forwarded-For"); // en railway la pone su proxy
        if (reenviada != null) return reenviada.split(",")[0].trim();
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }

    private static void operarios(HttpExchange ex) throws IOException {
        if (preflight(ex) || !soloGet(ex)) return;
        StringBuilder json = new StringBuilder("[");
        try {
            List<String[]> lista = BaseDatos.listarOperarios();
            for (int i = 0; i < lista.size(); i++) {
                String[] o = lista.get(i);
                if (i > 0) json.append(",");
                json.append("{\"id\":").append(PanelWeb.texto(o[0]))
                    .append(",\"nombre\":").append(PanelWeb.texto(o[1]))
                    .append(",\"region\":").append(PanelWeb.texto(o[2])).append("}");
            }
        } catch (Exception e) {
            error(ex, 500, "Error en la base de datos");
            return;
        }
        PanelWeb.responder(ex, 200, "application/json; charset=utf-8", json.append("]").toString());
    }

    private static void riegos(HttpExchange ex) throws IOException {
        if (preflight(ex) || !soloGet(ex)) return;
        StringBuilder json = new StringBuilder("[");
        synchronized (Operaciones.class) {
            List<Operaciones.Operacion> ops = Operaciones.todas();
            for (int i = 0; i < ops.size(); i++) {
                Operaciones.Operacion op = ops.get(i);
                if (i > 0) json.append(",");
                json.append("{\"id\":").append(PanelWeb.texto(op.id))
                    .append(",\"ws\":").append(PanelWeb.texto(op.ws))
                    .append(",\"origen\":").append(PanelWeb.texto(op.origen))
                    .append(",\"segundos\":").append(op.segundos)
                    .append(",\"estado\":").append(PanelWeb.texto(op.estado))
                    .append(",\"volumen\":").append(op.volumen)
                    .append(",\"pasos\":").append(lista(op.pasos)).append("}");
            }
        }
        PanelWeb.responder(ex, 200, "application/json; charset=utf-8", json.append("]").toString());
    }

    private static void alertas(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (ex.getRequestMethod().equals("POST")) {
            // aviso de error de otro modulo: sale en las alertas (central y front) y queda en la auditoria
            // parametros en la url o en el cuerpo (como un formulario)
            java.util.Map<String, String> p = PanelWeb.parametros(ex.getRequestURI().getRawQuery());
            p.putAll(PanelWeb.parametros(new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
            String origen = p.get("origen"), texto = p.get("texto");
            if (origen == null || texto == null || origen.isBlank() || texto.isBlank()) {
                error(ex, 400, "Faltan origen y texto");
                return;
            }
            Mensajes.alerta(origen + ": " + texto);
            Auditoria.evento(ip(ex), origen, "ERROR_MODULO", texto);
            PanelWeb.responder(ex, 201, "application/json; charset=utf-8", "{\"resultado\":\"OK\"}");
            return;
        }
        if (!soloGet(ex)) return;
        PanelWeb.responder(ex, 200, "application/json; charset=utf-8", lista(Mensajes.ultimasAlertas()));
    }

    // una estacion en json
    private static String json(Estacion ws) {
        return "{\"id\":" + PanelWeb.texto(ws.getId())
            + ",\"ubicacion\":" + PanelWeb.texto(ws.getUbicacion())
            + ",\"region\":" + PanelWeb.texto(ws.getRegion())
            + ",\"estado\":" + PanelWeb.texto(ws.getEstado().toString())
            + ",\"bloqueada\":" + ws.isBloqueada()
            + ",\"alertaClima\":" + PanelWeb.texto(ws.getAlertaClima())
            + ",\"autenticada\":" + Claves.tiene(ws.getId())
            + ",\"revocada\":" + ws.isRevocada()
            + ",\"claveAlterada\":" + Claves.alterada(ws.getId())
            + ",\"caudal\":" + ws.getCaudal()
            + ",\"volumen\":" + ws.getVolumen()
            + ",\"operario\":" + PanelWeb.texto(ws.getOperario()) + "}";
    }

    private static String lista(List<String> textos) {
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < textos.size(); i++) {
            if (i > 0) json.append(",");
            json.append(PanelWeb.texto(textos.get(i)));
        }
        return json.append("]").toString();
    }

    private static boolean soloGet(HttpExchange ex) throws IOException {
        if (ex.getRequestMethod().equals("GET")) return true;
        error(ex, 405, "Usa GET");
        return false;
    }

    // antes de un PUT o DELETE desde otro dominio el navegador pregunta con OPTIONS si se puede
    private static boolean preflight(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equals("OPTIONS")) return false;
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, PUT, DELETE, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        PanelWeb.responder(ex, 200, "text/plain", "");
        return true;
    }

    private static void error(HttpExchange ex, int codigo, String texto) throws IOException {
        PanelWeb.responder(ex, codigo, "application/json; charset=utf-8", "{\"error\":" + PanelWeb.texto(texto) + "}");
    }
}
