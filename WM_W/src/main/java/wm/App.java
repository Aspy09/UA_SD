package wm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.ConcurrentHashMap;

// WM_W: cada 4 s mira el tiempo de la ciudad de cada estacion y avisa a la central si cambia
public class App {
    private static Path fichero;
    private static ClienteClima clima;
    private static ClienteCentral central;

    // los usan el hilo de consultas y el del menu a la vez
    private static final Map<String, String> tiempoCiudad = new ConcurrentHashMap<>();  // ciudad -> "14.3 ºC, Clouds"
    private static final Map<String, String> motivoCiudad = new ConcurrentHashMap<>();  // ciudad -> motivo ("" = buen tiempo)
    private static final Map<String, String> simulado = new ConcurrentHashMap<>();      // estacion -> motivo simulado desde el menu
    private static final Map<String, String> notificado = new ConcurrentHashMap<>();    // estacion -> lo que sabe la central ("" = sin alerta)
    private static final Map<String, String> avisos = new ConcurrentHashMap<>();        // ultimo error escrito de cada cosa

    public static void main(String[] args) {
        String api = System.getenv("API_CENTRAL");
        String apiKey = System.getenv("OPENWEATHER_API_KEY");
        fichero = Path.of(System.getenv().getOrDefault("FICHERO_CLIMA", "clima.txt"));
        if (api == null || api.isBlank() || apiKey == null || apiKey.isBlank()) {
            System.out.println("Faltan variables de entorno: API_CENTRAL (ej. http://central:8080) y OPENWEATHER_API_KEY");
            System.exit(1);
        }
        System.out.println("WM_W: central en " + api + ", ciudades en " + fichero);
        clima = new ClienteClima(apiKey);
        central = new ClienteCentral(api);

        // hilo de consultas: una ronda cada 4 s. El fichero se relee en cada ronda,
        // asi un cambio de ciudad (a mano o desde el menu) vale sin reiniciar
        Thread consultas = new Thread(() -> {
            while (true) {
                try {
                    ronda();
                } catch (Exception e) {
                    System.out.println("Error en la ronda de consultas: " + e);
                }
                try {
                    Thread.sleep(4000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        consultas.start();

        menu();
    }

    // ************************** CONSULTAS **************************

    private static void ronda() {
        Map<String, String> estaciones = leerCiudades();
        LinkedHashSet<String> ciudades = new LinkedHashSet<>(estaciones.values());
        if (ciudades.size() > 4) {
            avisarUnaVez("limite", "Hay " + ciudades.size() + " ciudades: el plan gratis de OpenWeather da 60 llamadas/min (4 ciudades cada 4 s)");
        }

        //1.una consulta por ciudad distinta, aunque varias estaciones la compartan
        for (String ciudad : ciudades) {
            try {
                ClienteClima.Tiempo t = clima.consultar(ciudad);
                String m = t.motivo();
                motivoCiudad.put(ciudad, m == null ? "" : m);
                tiempoCiudad.put(ciudad, String.format("%.1f ºC, %s", t.temp(), t.cielo()));
                avisos.remove(ciudad);
            } catch (Exception e) {
                // OpenWeather no responde: se mantiene el ultimo estado conocido de la ciudad
                // y se avisa a la central (una vez, no cada 4 s) para que salga en sus alertas y en el front
                if (avisarUnaVez(ciudad, "Imposible acceder al clima de " + ciudad + " (" + e.getMessage() + "). Se mantiene el ultimo estado")) {
                    try {
                        central.alerta("Imposible acceder al clima. Conexión con OpenWeather no disponible (" + ciudad + ")");
                    } catch (Exception ex) {
                        System.out.println("Tampoco se pudo avisar a la central: " + ex.getMessage());
                    }
                }
            }
        }

        //2.avisar a la central solo de las estaciones cuyo estado ha cambiado
        for (Map.Entry<String, String> e : estaciones.entrySet()) {
            String id = e.getKey();
            String motivo = simulado.containsKey(id) ? simulado.get(id) : motivoCiudad.get(e.getValue());
            if (motivo == null) continue; // aun no se sabe el tiempo de su ciudad
            if (motivo.equals(notificado.get(id))) continue; // la central ya lo sabe
            try {
                central.avisar(id, motivo.isEmpty() ? null : motivo);
                notificado.put(id, motivo);
                avisos.remove(id);
                System.out.println(motivo.isEmpty() ? ">> " + id + ": buen tiempo, sin alerta (avisado a la central)"
                        : ">> " + id + ": ALERTA de clima (" + motivo + ") avisada a la central");
            } catch (Exception ex) {
                // se reintenta en la siguiente ronda
                avisarUnaVez(id, "Imposible avisar a la central de " + id + " (" + ex.getMessage() + "). Reintento cada 4 s");
            }
        }
    }

    // escribe un error solo si es distinto del ultimo de esa misma cosa (no repetirlo cada 4 s).
    // devuelve true si lo ha escrito (es nuevo)
    private static boolean avisarUnaVez(String clave, String texto) {
        if (texto.equals(avisos.put(clave, texto))) return false;
        System.out.println(texto);
        return true;
    }

    // ************************** FICHERO **************************

    // una linea WS-01#Ciudad,PAIS por estacion; ignora lineas vacias y comentarios
    static synchronized Map<String, String> leerCiudades() {
        Map<String, String> m = new LinkedHashMap<>();
        try {
            for (String linea : Files.readAllLines(fichero)) {
                linea = linea.trim();
                if (linea.isEmpty() || linea.startsWith("#")) continue;
                String[] p = linea.split("#", 2);
                if (p.length == 2) m.put(p[0].trim(), p[1].trim());
            }
            avisos.remove("fichero");
        } catch (Exception e) {
            avisarUnaVez("fichero", "No se pudo leer " + fichero + ": " + e.getMessage());
        }
        return m;
    }

    // cambia la ciudad de una estacion en el fichero (si no esta, la añade)
    static synchronized void cambiarCiudad(String id, String ciudad) throws Exception {
        List<String> lineas = Files.exists(fichero) ? Files.readAllLines(fichero) : new ArrayList<>();
        boolean cambiada = false;
        for (int i = 0; i < lineas.size(); i++) {
            if (lineas.get(i).trim().startsWith(id + "#")) {
                lineas.set(i, id + "#" + ciudad);
                cambiada = true;
            }
        }
        if (!cambiada) lineas.add(id + "#" + ciudad);
        Files.write(fichero, lineas);
    }

    // ************************** MENU **************************

    private static void menu() {
        Scanner sc = new Scanner(System.in);
        mostrarMenu();
        while (sc.hasNextLine()) {
            switch (sc.nextLine().trim()) {
                case "1":
                    String id = pedir(sc, "Estacion (ej. WS-01):");
                    String ciudad = pedir(sc, "Ciudad (ej. Madrid,ES):");
                    if (id == null || ciudad == null) break;
                    try {
                        cambiarCiudad(id, ciudad);
                        System.out.println(id + " pasa a " + ciudad + " (se aplica en la siguiente consulta)");
                    } catch (Exception e) {
                        System.out.println("No se pudo guardar en " + fichero + ": " + e.getMessage());
                    }
                    break;
                case "2":
                    String ws = pedir(sc, "Estacion (ej. WS-01):");
                    String motivo = pedir(sc, "Motivo (lluvia o helada):");
                    if (ws == null || motivo == null) break;
                    simulado.put(ws, motivo);
                    System.out.println("Mal tiempo simulado en " + ws + " (" + motivo + ")");
                    break;
                case "3":
                    String quitar = pedir(sc, "Estacion (ej. WS-01):");
                    if (quitar == null) break;
                    System.out.println(simulado.remove(quitar) != null
                            ? "Simulacion quitada: " + quitar + " vuelve al tiempo real"
                            : quitar + " no tenia mal tiempo simulado");
                    break;
                case "4":
                    estado();
                    break;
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
        System.out.println("1) Cambiar la ciudad de una estacion  2) Simular mal tiempo  3) Quitar simulacion  4) Ver estado");
        System.out.println("Opcion:");
    }

    // lee un dato del teclado. null si esta vacio o lleva # (romperia el fichero y la url)
    private static String pedir(Scanner sc, String pregunta) {
        System.out.println(pregunta);
        if (!sc.hasNextLine()) return null;
        String s = sc.nextLine().trim();
        if (s.isEmpty() || s.contains("#")) {
            System.out.println("Dato no valido");
            return null;
        }
        return s;
    }

    private static void estado() {
        Map<String, String> estaciones = leerCiudades();
        if (estaciones.isEmpty()) System.out.println("No hay estaciones en " + fichero);
        for (Map.Entry<String, String> e : estaciones.entrySet()) {
            String id = e.getKey(), ciudad = e.getValue();
            String sim = simulado.get(id);
            String n = notificado.get(id);
            System.out.println(id + "  " + ciudad + "  " + tiempoCiudad.getOrDefault(ciudad, "sin datos aun")
                    + (sim != null ? "  [simulado: " + sim + "]" : "")
                    + "  -> " + (n == null ? "sin avisar a la central" : n.isEmpty() ? "sin alerta" : "ALERTA (" + n + ")"));
        }
    }
}