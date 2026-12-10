package wm;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

// auditoria estructurada (quien = la ws o el operario al que le pasa): cada evento es una fila de la tabla auditoria de la bd (fecha, ip, quien, accion, detalle)
// asi se puede consultar, ej. "mensajes mal escritos de la WS-08": /api/auditoria?quien=WS-08&accion=MENSAJE_INCORRECTO
// acciones: AUTENTICACION_OK, AUTENTICACION_FALLIDA, RECONEXION_OK/FALLIDA, CAMBIO_ESTADO, RIEGO_AUTORIZADO, RIEGO_DENEGADO,
//           BLOQUEO, ACTIVACION, CLAVE_REVOCADA, ALERTA_CLIMA, FIN_ALERTA_CLIMA, MENSAJE_INCORRECTO,
//           MENSAJE_NO_COMPRENSIBLE, MENSAJE_SIN_CIFRAR, CLAVE_ALTERADA, CLAVE_RESTAURADA, COMUNICACION_RESTABLECIDA, ERROR_MODULO
public class Auditoria {
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    // ip: desde donde (la del socket, la de la peticion http o la que manda el modulo en kafka). null si no se sabe
    public static void evento(String ip, String quien, String accion, String detalle) {
        String fecha = LocalDateTime.now().format(FECHA);
        try {
            BaseDatos.guardarAuditoria(fecha, ip, quien == null ? "?" : quien, accion, detalle);
        } catch (Exception e) {
            // si la bd falla que por lo menos salga por la terminal
            System.out.println("[AUDITORIA] " + fecha + " " + ip + " " + quien + " " + accion + " " + detalle
                    + " (no se pudo guardar: " + e.getMessage() + ")");
        }
    }

    // json con los eventos que cumplen los filtros (los null no filtran), el mas nuevo primero
    public static String json(String quien, String accion, String ip, String desde, String hasta, String texto, int limite)
            throws Exception {
        List<String[]> filas = BaseDatos.consultarAuditoria(quien, accion, ip, desde, hasta, texto, limite);
        StringBuilder json = new StringBuilder("[");
        for (int i = 0; i < filas.size(); i++) {
            String[] f = filas.get(i);
            if (i > 0) json.append(",");
            json.append("{\"fecha\":").append(PanelWeb.texto(f[0]))
                .append(",\"ip\":").append(PanelWeb.texto(f[1]))
                .append(",\"quien\":").append(PanelWeb.texto(f[2]))
                .append(",\"accion\":").append(PanelWeb.texto(f[3]))
                .append(",\"detalle\":").append(PanelWeb.texto(f[4])).append("}");
        }
        return json.append("]").toString();
    }
}
