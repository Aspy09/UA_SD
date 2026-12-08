package wm;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

// TLS del monitor (con la central por socket y con el registry por https).
// El certificado de la central y del registry es autofirmado: el monitor solo tiene su parte publica
// (CERT_FILE, ej. certs/wm.crt) y se fia de el. Ademas se fia de los certificados normales de java,
// por si el registry esta detras del https de railway
public class Seguridad {

    // null si no hay certificado: entonces todo va sin tls, como en la release 1
    public static SSLContext contexto() throws Exception {
        String archivo = System.getenv("CERT_FILE");
        if (archivo == null || archivo.isBlank() || !Files.exists(Path.of(archivo))) return null;

        KeyStore confianza = KeyStore.getInstance(KeyStore.getDefaultType());
        try (InputStream in = Files.newInputStream(Path.of(System.getProperty("java.home"), "lib", "security", "cacerts"))) {
            confianza.load(in, "changeit".toCharArray()); // los certificados que trae java
        } catch (Exception e) {
            confianza.load(null, null); // si no se pueden leer, solo el nuestro
        }
        try (InputStream in = Files.newInputStream(Path.of(archivo))) {
            confianza.setCertificateEntry("wm", CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(confianza);

        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, tmf.getTrustManagers(), null); // el monitor no presenta certificado, solo comprueba el del otro
        return ssl;
    }
}
