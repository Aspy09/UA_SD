package wm;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.json.JSONObject;

// consulta el tiempo actual de una ciudad en OpenWeather
public class ClienteClima {
    private static final String URL = "https://api.openweathermap.org/data/2.5/weather";
    private final String apiKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public ClienteClima(String apiKey) {
        this.apiKey = apiKey;
    }

    // temperatura en ºC y estado del cielo (Clear, Clouds, Rain...)
    public record Tiempo(double temp, String cielo) {
        // motivo de la alerta, o null si se puede regar
        public String motivo() {
            if (temp < 0) return "helada";
            if (cielo.equals("Rain") || cielo.equals("Drizzle") || cielo.equals("Thunderstorm")) return "lluvia";
            return null;
        }
    }

    // lanza excepcion si no hay respuesta o no es 200 (key mala, ciudad mala, limite de llamadas...)
    public Tiempo consultar(String ciudad) throws Exception {
        String url = URL + "?q=" + URLEncoder.encode(ciudad, StandardCharsets.UTF_8)
                + "&units=metric&appid=" + apiKey;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new Exception("HTTP " + resp.statusCode() + " " + mensaje(resp.body()));
        }
        JSONObject json = new JSONObject(resp.body());
        double temp = json.getJSONObject("main").getDouble("temp");
        String cielo = json.getJSONArray("weather").getJSONObject(0).getString("main");
        return new Tiempo(temp, cielo);
    }

    // openweather explica el error en el campo "message"
    private static String mensaje(String body) {
        try {
            return new JSONObject(body).optString("message", "");
        } catch (Exception e) {
            return "";
        }
    }
}