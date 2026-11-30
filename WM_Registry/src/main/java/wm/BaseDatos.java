package wm;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

// bd sqlite del registry (registro.db): las estaciones dadas de alta y su token
// del token solo se guarda el hash (sha-256), asi si alguien roba la bd no puede usar los tokens
public class BaseDatos {
    private static final String URL = "jdbc:sqlite:registro.db";
    private static Connection conexion; // una sola conexion, por eso los metodos son synchronized

    public static synchronized void iniciar() throws SQLException {
        conexion = DriverManager.getConnection(URL);
        try (Statement st = conexion.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS estaciones ("
                    + "id TEXT PRIMARY KEY, "
                    + "ubicacion TEXT NOT NULL, "
                    + "provincia TEXT NOT NULL, "
                    + "token_hash TEXT NOT NULL, "
                    + "caduca INTEGER NOT NULL)"); // cuando caduca el token (ms desde 1970)
        }
    }

    // alta o renovacion: si ya estaba se le cambia el token
    public static synchronized void guardar(String id, String ubicacion, String provincia, String tokenHash, long caduca)
            throws SQLException {
        String sql = "INSERT INTO estaciones (id, ubicacion, provincia, token_hash, caduca) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT(id) DO UPDATE SET ubicacion = excluded.ubicacion, provincia = excluded.provincia, "
                + "token_hash = excluded.token_hash, caduca = excluded.caduca";
        try (PreparedStatement ps = conexion.prepareStatement(sql)) {
            ps.setString(1, id);
            ps.setString(2, ubicacion);
            ps.setString(3, provincia);
            ps.setString(4, tokenHash);
            ps.setLong(5, caduca);
            ps.executeUpdate();
        }
    }

    // devuelve true si la ha borrado, false si no existia
    public static synchronized boolean borrar(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement("DELETE FROM estaciones WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    // {id, ubicacion, provincia, token_hash, caduca} o null si no esta dada de alta
    public static synchronized String[] buscar(String id) throws SQLException {
        try (PreparedStatement ps = conexion.prepareStatement(
                "SELECT id, ubicacion, provincia, token_hash, caduca FROM estaciones WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new String[] { rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        String.valueOf(rs.getLong(5)) };
            }
        }
    }

    public static synchronized List<String[]> todas() throws SQLException {
        List<String[]> lista = new ArrayList<>();
        try (Statement st = conexion.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, ubicacion, provincia, caduca FROM estaciones ORDER BY id")) {
            while (rs.next()) {
                lista.add(new String[] { rs.getString(1), rs.getString(2), rs.getString(3), String.valueOf(rs.getLong(4)) });
            }
        }
        return lista;
    }
}
