package wm;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

// WM_Registry: alta y baja de estaciones por una api rest con https
// todo lo secreto (certificado, su contraseña y la clave de la api) viene de variables de entorno, nunca del codigo
public class App {

    public static void main(String[] args) {
        //1.configuracion
        int puerto = 8443;
        if (args.length >= 1) puerto = Integer.parseInt(args[0]);
        else if (System.getenv("PORT") != null) puerto = Integer.parseInt(System.getenv("PORT"));
        String clave = variable("REGISTRY_CLAVE");
        String pass = variable("KEYSTORE_PASS");
        long horas = System.getenv("TOKEN_HORAS") != null ? Long.parseLong(System.getenv("TOKEN_HORAS")) : 24;
        if (clave == null || pass == null) {
            System.out.println("Faltan variables de entorno: REGISTRY_CLAVE y KEYSTORE_PASS (y KEYSTORE_B64 o KEYSTORE_FILE)");
            System.exit(1);
        }
        Registro.configurar(clave, horas);

        try {
            //2.bd
            BaseDatos.iniciar();

            //3.certificado: el .p12 en base64 (railway) o la ruta del archivo (local)
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = abrirCertificado()) {
                ks.load(in, pass.toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pass.toCharArray());
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(kmf.getKeyManagers(), null, null);

            //4.servidor https: igual que el http del panel pero con el certificado
            HttpsServer servidor = HttpsServer.create(new InetSocketAddress(puerto), 0);
            servidor.setHttpsConfigurator(new HttpsConfigurator(ssl));
            servidor.createContext("/registro", Registro::registro);
            servidor.createContext("/validar", Registro::validar);
            servidor.setExecutor(Executors.newFixedThreadPool(8)); // varias peticiones a la vez
            servidor.start();
            System.out.println("WM_Registry escuchando por https en el puerto " + puerto + " (tokens de " + horas + " h)");
        } catch (Exception e) {
            System.out.println("No se puede arrancar el registry: " + e);
            System.exit(1);
        }
    }

    private static InputStream abrirCertificado() throws Exception {
        String b64 = variable("KEYSTORE_B64");
        if (b64 != null) return new ByteArrayInputStream(Base64.getDecoder().decode(b64.trim()));
        String archivo = variable("KEYSTORE_FILE");
        if (archivo == null) throw new IllegalStateException("falta KEYSTORE_B64 o KEYSTORE_FILE");
        return Files.newInputStream(Path.of(archivo));
    }

    // una variable vacia cuenta como no puesta: con REGISTRY_CLAVE vacia cualquiera podria dar altas
    private static String variable(String nombre) {
        String v = System.getenv(nombre);
        return v == null || v.isBlank() ? null : v;
    }
}
