package wm;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

// avisa a la central por API_Central:
//   PUT    /api/estaciones/WS-14/clima?motivo=lluvia -> alerta
//   DELETE /api/estaciones/WS-14/clima               -> fin de la alerta
//   POST   /api/alertas?origen=WM_W&texto=...         -> avisar de un error (ej. OpenWeather caido)
public class ClienteCentral {
    private final String api;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public ClienteCentral(String api) {
        this.api = api.endsWith("/") ? api.substring(0, api.length() - 1) : api;
    }

    // motivo null = fin de la alerta. Lanza excepcion si la central no responde o no lo acepta
    public void avisar(String idWS, String motivo) throws Exception {
        String url = api + "/api/estaciones/" + URLEncoder.encode(idWS, StandardCharsets.UTF_8) + "/clima";
        HttpRequest.Builder req = HttpRequest.newBuilder().timeout(Duration.ofSeconds(3));
        if (motivo != null) {
            req.uri(URI.create(url + "?motivo=" + URLEncoder.encode(motivo, StandardCharsets.UTF_8)))
               .PUT(HttpRequest.BodyPublishers.noBody());
        } else {
            req.uri(URI.create(url)).DELETE();
        }
        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) throw new Exception("HTTP " + resp.statusCode() + " " + resp.body());
    }

    // error de WM_W para que salga en las alertas de la central y del front
    public void alerta(String texto) throws Exception {
        String url = api + "/api/alertas?origen=WM_W&texto=" + URLEncoder.encode(texto, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 201) throw new Exception("HTTP " + resp.statusCode() + " " + resp.body());
    }
}