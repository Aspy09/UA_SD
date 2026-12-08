package wm;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import javax.net.ssl.SSLContext;

// alta y baja de la estacion en WM_Registry por https:
//   POST   /registro        id, ubicacion, provincia -> {"id":...,"token":...}
//   DELETE /registro/WS-14
// las dos llevan la cabecera X-API-Key con la clave del registry
public class ClienteRegistry {
    private final String url;
    private final String clave;
    private final HttpClient http;

    public ClienteRegistry(String url, String clave, SSLContext ssl) {
        this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.clave = clave;
        HttpClient.Builder b = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
        if (ssl != null) b.sslContext(ssl);
        this.http = b.build();
    }

    // devuelve el token. Lanza excepcion si el registry no responde o rechaza el alta
    public String alta(String id, String ubicacion, String provincia) throws Exception {
        String cuerpo = "id=" + cod(id) + "&ubicacion=" + cod(ubicacion) + "&provincia=" + cod(provincia);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url + "/registro"))
                .timeout(Duration.ofSeconds(5))
                .header("X-API-Key", clave)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(cuerpo))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        String json = resp.body();
        int i = json.indexOf("\"token\":\"");
        if (resp.statusCode() != 201 || i < 0) throw new Exception("HTTP " + resp.statusCode() + " " + json);
        return json.substring(i + 9, json.indexOf('"', i + 9));
    }

    public void baja(String id) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url + "/registro/" + cod(id)))
                .timeout(Duration.ofSeconds(5))
                .header("X-API-Key", clave)
                .DELETE()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) throw new Exception("HTTP " + resp.statusCode() + " " + resp.body());
    }

    private static String cod(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
