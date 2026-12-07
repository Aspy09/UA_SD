package wm;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;

// registro de auditoria: una linea json por evento en auditoria.log (en /data en railway, que es un volumen)
//   {"fecha":"2026-12-07 10:15:02","ip":"83.45.1.2","quien":"WS-14","accion":"AUTENTICACION_OK","detalle":"..."}
// las ultimas 100 tambien en memoria para la api
public class Auditoria {
    private static final String ARCHIVO = "auditoria.log";
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final LinkedList<String> ultimas = new LinkedList<>();

    // ip: desde donde (null si llega por kafka y no la sabemos)
    public static synchronized void evento(String ip, String quien, String accion, String detalle) {
        String linea = "{\"fecha\":" + PanelWeb.texto(LocalDateTime.now().format(FECHA))
                + ",\"ip\":" + PanelWeb.texto(ip)
                + ",\"quien\":" + PanelWeb.texto(quien)
                + ",\"accion\":" + PanelWeb.texto(accion)
                + ",\"detalle\":" + PanelWeb.texto(detalle) + "}";
        ultimas.addFirst(linea);
        if (ultimas.size() > 100) ultimas.removeLast();
        // true = añadir al final del archivo sin borrar lo anterior
        try (PrintWriter out = new PrintWriter(new FileWriter(ARCHIVO, true))) {
            out.println(linea);
        } catch (IOException e) {
            System.out.println("No se puede escribir la auditoria: " + e.getMessage());
        }
    }

    // json de las ultimas (la mas nueva primero)
    public static synchronized String json() {
        return "[" + String.join(",", new ArrayList<>(ultimas)) + "]";
    }

    public static synchronized List<String> lineas() {
        return new ArrayList<>(ultimas);
    }
}
