package wm;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import javax.net.ssl.SSLContext;

// la central pregunta al WM_Registry (por https) si el token de una ws es valido
// configuracion: REGISTRY_URL (ej. https://localhost:8443) y REGISTRY_CLAVE (la de la cabecera X-API-Key)
public class ClienteRegistry {
    private static HttpClient cliente;
    private static String url;
    private static String clave;

    // si no hay REGISTRY_URL no hay autenticacion con token (modo release 1)
    public static boolean iniciar(SSLContext ssl) {
        url = Certificado.variable("REGISTRY_URL");
        clave = Certificado.variable("REGISTRY_CLAVE");
        if (url == null || clave == null || ssl == null) return false;
        // solo nos fiamos de nuestro propio certificado, asi que no hace falta que su nombre coincida
        // con el del servidor (en railway el registry se llama distinto que en local)
        System.setProperty("jdk.internal.httpclient.disableHostnameVerification", "true");
        cliente = HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(5)).build();
        return true;
    }

    public static boolean activo() {
        return cliente != null;
    }

    // devuelve null si el token es bueno, o el motivo: NO_REGISTRADA, TOKEN_INCORRECTO, TOKEN_CADUCADO, REGISTRY_NO_RESPONDE
    public static String validar(String idWS, String token) {
        try {
            String cuerpo = "id=" + URLEncoder.encode(idWS, StandardCharsets.UTF_8)
                    + "&token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
            HttpRequest peticion = HttpRequest.newBuilder(URI.create(url + "/validar"))
                    .timeout(Duration.ofSeconds(5))
                    .header("X-API-Key", clave)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(cuerpo))
                    .build();
            String json = cliente.send(peticion, HttpResponse.BodyHandlers.ofString()).body();
            if (json.contains("\"valido\":true")) return null;
            // {"valido":false,"motivo":"TOKEN_CADUCADO"} -> TOKEN_CADUCADO
            int i = json.indexOf("\"motivo\":\"");
            return i < 0 ? "REGISTRY_ERROR" : json.substring(i + 10, json.indexOf('"', i + 10));
        } catch (Exception e) {
            Mensajes.alerta("WM_Registry no responde: " + e.getMessage());
            return "REGISTRY_NO_RESPONDE";
        }
    }
}
