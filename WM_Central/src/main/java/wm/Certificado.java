package wm;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

// certificado autofirmado de la central (el mismo que el del registry), sacado de variables de entorno:
//   KEYSTORE_B64 (el .p12 en base64, para railway) o KEYSTORE_FILE (ruta del .p12) y KEYSTORE_PASS
// sirve para dos cosas:
//   - como servidor: el socket con los monitores va por TLS
//   - como cliente: la central se fia del certificado del registry porque es el nuestro
public class Certificado {

    // null si no hay certificado configurado (entonces todo va sin cifrar, como en la release 1)
    public static SSLContext contexto() throws Exception {
        String pass = variable("KEYSTORE_PASS");
        String b64 = variable("KEYSTORE_B64");
        String archivo = variable("KEYSTORE_FILE");
        if (pass == null || (b64 == null && archivo == null)) return null;

        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = b64 != null ? new ByteArrayInputStream(Base64.getDecoder().decode(b64.trim()))
                                          : Files.newInputStream(Path.of(archivo))) {
            ks.load(in, pass.toCharArray());
        }
        // claves para presentarnos como servidor
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pass.toCharArray());
        // certificados de confianza: solo el nuestro
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);

        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
        return ssl;
    }

    // una variable de entorno vacia cuenta como no puesta (docker compose las deja vacias si no estan en el .env)
    static String variable(String nombre) {
        String v = System.getenv(nombre);
        return v == null || v.isBlank() ? null : v;
    }
}
