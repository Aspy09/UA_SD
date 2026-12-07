package wm;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

// acceso a la bd sqlite de la central (wm.db)
// solo guardamos lo que tiene que seguir despues de reiniciar: estaciones y operarios
// el estado en tiempo real no se guarda
public class BaseDatos {
    private static final String URL = "jdbc:sqlite:wm.db";

    // una sola conexion para toda la central, por eso los metodos son synchronized
    private static Connection conexion;

    //1.abrir la conexion y crear las tablas si no existen
    public static synchronized void iniciar() throws SQLException {
        conexion = DriverManager.getConnection(URL);

        try (Statement st = conexion.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS estaciones ("
                    + "id TEXT PRIMARY KEY, "
                    + "ubicacion TEXT NOT NULL, "
                    + "bloqueada INTEGER NOT NULL DEFAULT 0, " // sqlite no tiene boolean: 0 no, 1 si
                    + "region TEXT NOT NULL DEFAULT 'ALICANTE')");
            // si la bd es de antes y no tiene la columna region, se la añado (si ya la tiene da error y no pasa nada)
            try {
                st.execute("ALTER TABLE estaciones ADD COLUMN region TEXT NOT NULL DEFAULT 'ALICANTE'");
            } catch (SQLException e) {
                // ya existia
            }
            st.execute("CREATE TABLE IF NOT EXISTS operarios ("
                    + "id TEXT PRIMARY KEY, "
                    + "nombre TEXT NOT NULL, "
                    + "region TEXT NOT NULL DEFAULT 'ALICANTE')");
            // igual que con las estaciones: si la bd es antigua le añado la columna region
            try {
                st.execute("ALTER TABLE operarios ADD COLUMN region TEXT NOT NULL DEFAULT 'ALICANTE'");
            } catch (SQLException e) {
                // ya existia
            }
            // release 2: clave aes de cada ws autenticada. dura hasta que la central la revoca,
            // asi si la central se reinicia la ws no se tiene que volver a autenticar
            st.execute("CREATE TABLE IF NOT EXISTS claves ("
                    + "id TEXT PRIMARY KEY, "
                    + "clave TEXT NOT NULL, "
                    + "creada TEXT NOT NULL)");
            // release 2: auditoria estructurada, se puede consultar por ws, accion, ip o fechas
            st.execute("CREATE TABLE IF NOT EXISTS auditoria ("
                    + "num INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "fecha TEXT NOT NULL, "     // 2026-12-07 09:07:04, asi se puede ordenar y filtrar por texto
                    + "ip TEXT, "                 // null si no se sabe
                    + "quien TEXT NOT NULL, "
                    + "accion TEXT NOT NULL, "
                    + "detalle TEXT)");
            st.execute("CREATE INDEX IF NOT EXISTS auditoria_quien ON auditoria (quien, accion)");
        }
        cargarOperarios();
    }

    // dar de alta los operarios de operarios.txt (va dentro del jar, una linea por operario: FO-01#nombre#provincia)
    // si ya estaban se actualizan, asi si añado operarios al fichero se dan de alta al arrancar
    private static void cargarOperarios() throws SQLException {
        String sql = "INSERT INTO operarios (id, nombre, region) VALUES (?, ?, ?) "
                + "ON CONFLICT(id) DO UPDATE SET nombre = excluded.nombre, region = excluded.region";
        try (InputStream in = BaseDatos.class.getResourceAsStream("/operarios.txt");
             PreparedStatement ps = conexion.prepareStatement(sql)) {
            if (in == null) return; // no hay fichero, no se da de alta ninguno
            BufferedReader lector = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String linea;
            while ((linea = lector.readLine()) != null) {
                String[] c = linea.trim().split("#");
                if (c.length != 3) continue; // linea vacia o mal escrita
                // con ? y setString evitamos inyeccion sql
                ps.setString(1, c[0]);
                ps.setString(2, c[1]);
                ps.setString(3, c[2]);
                ps.executeUpdate();
            }
        } catch (java.io.IOException e) {
            System.out.println("[BD] No se puede leer operarios.txt: " + e.getMessage());
        }
    }

    // todos los operarios (id, nombre, provincia), para el panel
    public static synchronized List<String[]> listarOperarios() throws SQLException {
        List<String[]> lista = new ArrayList<>();
        try (Statement st = conexion.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, nombre, region FROM operarios ORDER BY id")) {
            while (rs.next()) {
                lista.add(new String[] { rs.getString("id"), rs.getString("nombre"), rs.getString("region") });
            }
        }
        return lista;
    }

    // devuelve todas las estaciones guardadas (empiezan desconectadas)
    public static synchronized List<Estacion> cargarEstaciones() throws SQLException {
        List<Estacion> lista = new ArrayList<>();
        try (Statement st = conexion.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, ubicacion, bloqueada, region FROM estaciones")) {
            while (rs.next()) {
                Estacion ws = new Estacion(rs.getString("id"), rs.getString("ubicacion"));
                ws.setBloqueada(rs.getInt("bloqueada") == 1);
                ws.setRegion(rs.getString("region"));
                lista.add(ws);
            }
        }
        return lista;
    }

    // inserta la estacion y si ya existe actualiza sus datos
    public static synchronized void guardarEstacion(Estacion ws) throws SQLException {
        String sql = "INSERT INTO estaciones (id, ubicacion, bloqueada, region) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(id) DO UPDATE SET ubicacion = excluded.ubicacion, bloqueada = excluded.bloqueada, region = excluded.region";
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            ps.setString(1, ws.getId());
            ps.setString(2, ws.getUbicacion());
            ps.setInt(3, ws.isBloqueada() ? 1 : 0);
            ps.setString(4, ws.getRegion());
            ps.executeUpdate();
        }
    }

    // dar de baja una estacion: borrarla de la bd
    public static synchronized void borrarEstacion(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement("DELETE FROM estaciones WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }

    // provincia de un operario, o null si no esta dado de alta
    public static synchronized String regionOperario(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement("SELECT region FROM operarios WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString("region") : null;
            }
        }
    }

    // ---------- claves de cifrado ----------

    public static synchronized void guardarClave(String id, String clave, String creada) throws SQLException {
        String sql = "INSERT INTO claves (id, clave, creada) VALUES (?, ?, ?) "
                + "ON CONFLICT(id) DO UPDATE SET clave = excluded.clave, creada = excluded.creada";
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, clave);
            ps.setString(3, creada);
            ps.executeUpdate();
        }
    }

    public static synchronized void borrarClave(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement("DELETE FROM claves WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
    }

    // {id, clave} de todas, para cargarlas al arrancar
    public static synchronized List<String[]> cargarClaves() throws SQLException {
        List<String[]> lista = new ArrayList<>();
        try (Statement st = conexion.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, clave FROM claves")) {
            while (rs.next()) lista.add(new String[] { rs.getString(1), rs.getString(2) });
        }
        return lista;
    }

    // ---------- auditoria ----------

    public static synchronized void guardarAuditoria(String fecha, String ip, String quien, String accion, String detalle)
            throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement(
                "INSERT INTO auditoria (fecha, ip, quien, accion, detalle) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, fecha);
            ps.setString(2, ip);
            ps.setString(3, quien);
            ps.setString(4, accion);
            ps.setString(5, detalle);
            ps.executeUpdate();
        }
    }

    // consulta con filtros (los que vengan null no se usan). devuelve {fecha, ip, quien, accion, detalle}
    // ej. quien=WS-08 y accion=MENSAJE_INCORRECTO -> todos los mensajes mal escritos de la WS-08
    public static synchronized List<String[]> consultarAuditoria(String quien, String accion, String ip,
            String desde, String hasta, String texto, int limite) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT fecha, ip, quien, accion, detalle FROM auditoria WHERE 1 = 1");
        List<String> valores = new ArrayList<>();
        if (quien != null) { sql.append(" AND quien = ?"); valores.add(quien); }
        if (accion != null) { sql.append(" AND accion = ?"); valores.add(accion); }
        if (ip != null) { sql.append(" AND ip = ?"); valores.add(ip); }
        if (desde != null) { sql.append(" AND fecha >= ?"); valores.add(desde); }
        if (hasta != null) { sql.append(" AND fecha <= ?"); valores.add(hasta); }
        if (texto != null) { sql.append(" AND detalle LIKE ?"); valores.add("%" + texto + "%"); }
        sql.append(" ORDER BY num DESC LIMIT ?");
        List<String[]> lista = new ArrayList<>();
        try (PreparedStatement ps = conexion.prepareStatement(sql.toString())) {
            // los valores van siempre con ? (nunca pegados al sql): asi no hay inyeccion sql
            for (int i = 0; i < valores.size(); i++) ps.setString(i + 1, valores.get(i));
            ps.setInt(valores.size() + 1, limite);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lista.add(new String[] { rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5) });
                }
            }
        }
        return lista;
    }

    // para comprobar las peticiones de riego de los operarios
    public static synchronized boolean existeOperario(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement("SELECT 1 FROM operarios WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
