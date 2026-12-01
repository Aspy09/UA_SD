package wm;

// WM_W, oficina del clima: cada 4 s consulta OpenWeather para la ciudad de cada estacion
// (fichero clima.txt) y avisa a la central por su API REST si llueve o hiela
public class App {
    static String apiCentral; // ej. http://central:8080
    static String apiKey;     // api key de OpenWeather (secreta: solo por variable de entorno)
    static String fichero;    // estaciones y su ciudad

    public static void main(String[] args) {
        apiCentral = System.getenv("API_CENTRAL");
        apiKey = System.getenv("OPENWEATHER_API_KEY");
        fichero = System.getenv().getOrDefault("FICHERO_CLIMA", "clima.txt");

        if (apiCentral == null || apiCentral.isBlank() || apiKey == null || apiKey.isBlank()) {
            System.out.println("Faltan variables de entorno: API_CENTRAL (ej. http://central:8080) y OPENWEATHER_API_KEY");
            System.exit(1);
        }
        System.out.println("WM_W: central en " + apiCentral + ", ciudades en " + fichero);
    }
}