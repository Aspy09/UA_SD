package wm;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;

// api rest del registry (todo va por https)
//   POST   /registro          -> alta (o renovar token): id, ubicacion, provincia. devuelve el token
//   GET    /registro          -> estaciones dadas de alta
//   GET    /registro/WS-14    -> una estacion (sin el token)
//   DELETE /registro/WS-14    -> baja
//   POST   /validar           -> la central comprueba el token de una ws: id, token
// alta, baja y validar necesitan la cabecera X-API-Key con la clave del registry
public class Registro {
    private static final SecureRandom azar = new SecureRandom();
    private static String clave;     // la de X-API-Key, viene de una variable de entorno
    private static long duracionMs;  // lo que dura un token

    public static void configurar(String claveApi, long horasToken) {
        clave = claveApi;
        duracionMs = horasToken * 3600_000L;
    }

    // /registro y /registro/<id>
    public static void registro(HttpExchange ex) throws IOException {
        String[] partes = ex.getRequestURI().getPath().split("/"); // "/registro/WS-14" -> ["", "registro", "WS-14"]
        String metodo = ex.getRequestMethod();
        try {
            if (partes.length == 2 && metodo.equals("POST")) {
                alta(ex);
            } else if (partes.length == 2 && metodo.equals("GET")) {
                listar(ex);
            } else if (partes.length == 3 && metodo.equals("GET")) {
                consultar(ex, partes[2]);
            } else if (partes.length == 3 && metodo.equals("DELETE")) {
                baja(ex, partes[2]);
            } else {
                responder(ex, 405, "{\"error\":\"Metodo o ruta no permitidos\"}");
            }
        } catch (Exception e) {
            responder(ex, 500, "{\"error\":" + texto("Error interno: " + e.getMessage()) + "}");
        }
    }

    private static void alta(HttpExchange ex) throws Exception {
        if (!autorizado(ex)) return;
        Map<String, String> p = parametros(ex);
        String id = p.get("id"), ubicacion = p.get("ubicacion"), provincia = p.getOrDefault("provincia", "ALICANTE");
        if (id == null || ubicacion == null || id.isBlank() || id.contains("#") || ubicacion.contains("#")) {
            responder(ex, 400, "{\"error\":\"Faltan id o ubicacion (y no pueden llevar #)\"}");
            return;
        }
        //1.token nuevo: 32 bytes al azar en base64 (no se puede adivinar)
        byte[] bytes = new byte[32];
        azar.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long caduca = System.currentTimeMillis() + duracionMs;

        //2.en la bd solo el hash
        BaseDatos.guardar(id, ubicacion, provincia.toUpperCase(), hash(token), caduca);
        System.out.println("Alta de " + id + " (" + ubicacion + ", " + provincia + "), token hasta " + Instant.ofEpochMilli(caduca));

        //3.el token solo se devuelve esta vez, por el canal https
        responder(ex, 201, "{\"id\":" + texto(id) + ",\"token\":" + texto(token)
                + ",\"caduca\":" + texto(Instant.ofEpochMilli(caduca).toString()) + "}");
    }

    private static void listar(HttpExchange ex) throws Exception {
        List<String[]> lista = BaseDatos.todas();
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < lista.size(); i++) {
            String[] e = lista.get(i);
            if (i > 0) json.append(",");
            json.append(json(e[0], e[1], e[2], Long.parseLong(e[3])));
        }
        responder(ex, 200, json.append("]").toString());
    }

    private static void consultar(HttpExchange ex, String id) throws Exception {
        String[] e = BaseDatos.buscar(id);
        if (e == null) responder(ex, 404, "{\"error\":" + texto(id + " no esta dada de alta") + "}");
        else responder(ex, 200, json(e[0], e[1], e[2], Long.parseLong(e[4])));
    }

    private static void baja(HttpExchange ex, String id) throws Exception {
        if (!autorizado(ex)) return;
        if (BaseDatos.borrar(id)) {
            System.out.println("Baja de " + id);
            responder(ex, 200, "{\"resultado\":" + texto(id + " dada de baja") + "}");
        } else {
            responder(ex, 404, "{\"error\":" + texto(id + " no esta dada de alta") + "}");
        }
    }

    // /validar: la central pregunta si el token de una ws es bueno
    // respuesta: {"valido":true} o {"valido":false,"motivo":"NO_REGISTRADA|TOKEN_CADUCADO|TOKEN_INCORRECTO"}
    public static void validar(HttpExchange ex) throws IOException {
        try {
            if (!ex.getRequestMethod().equals("POST")) {
                responder(ex, 405, "{\"error\":\"Usa POST\"}");
                return;
            }
            if (!autorizado(ex)) return;
            Map<String, String> p = parametros(ex);
            String id = p.get("id"), token = p.get("token");
            String[] e = id == null ? null : BaseDatos.buscar(id);
            String motivo = null;
            if (e == null) motivo = "NO_REGISTRADA";
            else if (token == null || !iguales(hash(token), e[3])) motivo = "TOKEN_INCORRECTO";
            else if (System.currentTimeMillis() > Long.parseLong(e[4])) motivo = "TOKEN_CADUCADO";

            System.out.println("Validar " + id + ": " + (motivo == null ? "OK" : motivo));
            if (motivo == null) responder(ex, 200, "{\"valido\":true,\"provincia\":" + texto(e[2]) + "}");
            else responder(ex, 200, "{\"valido\":false,\"motivo\":" + texto(motivo) + "}");
        } catch (Exception e) {
            responder(ex, 500, "{\"error\":" + texto("Error interno: " + e.getMessage()) + "}");
        }
    }

    // la clave de la cabecera X-API-Key tiene que coincidir con la del registry
    private static boolean autorizado(HttpExchange ex) throws IOException {
        String recibida = ex.getRequestHeaders().getFirst("X-API-Key");
        if (recibida != null && iguales(recibida, clave)) return true;
        System.out.println("Peticion sin clave valida desde " + ex.getRemoteAddress());
        responder(ex, 401, "{\"error\":\"Falta la cabecera X-API-Key o no es correcta\"}");
        return false;
    }

    // comparar siempre todo el texto, asi no se puede adivinar la clave por lo que tarda en responder
    private static boolean iguales(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    static String hash(String texto) throws NoSuchAlgorithmException {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(h);
    }

    private static String json(String id, String ubicacion, String provincia, long caduca) {
        return "{\"id\":" + texto(id) + ",\"ubicacion\":" + texto(ubicacion) + ",\"provincia\":" + texto(provincia)
                + ",\"caduca\":" + texto(Instant.ofEpochMilli(caduca).toString())
                + ",\"caducado\":" + (System.currentTimeMillis() > caduca) + "}";
    }

    // parametros de la url (?id=WS-14) y del cuerpo (id=WS-14&ubicacion=...), como manda un formulario o postman
    private static Map<String, String> parametros(HttpExchange ex) throws IOException {
        Map<String, String> p = new HashMap<>();
        leer(ex.getRequestURI().getRawQuery(), p);
        leer(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), p);
        return p;
    }

    private static void leer(String texto, Map<String, String> p) {
        if (texto == null || texto.isBlank()) return;
        for (String par : texto.split("&")) {
            String[] kv = par.split("=", 2);
            if (kv.length == 2) p.put(kv[0].trim(), URLDecoder.decode(kv[1].trim(), StandardCharsets.UTF_8));
        }
    }

    private static String texto(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void responder(HttpExchange ex, int codigo, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(codigo, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
