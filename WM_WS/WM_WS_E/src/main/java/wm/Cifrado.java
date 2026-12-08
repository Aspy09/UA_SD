package wm;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

// cifrado simetrico de los mensajes entre la central y las ws: AES-256 en modo GCM
// GCM ademas de cifrar añade una etiqueta de autenticacion: si cambia un byte o la clave no es la buena,
// descifrar falla (asi detectamos mensajes no comprensibles o manipulados)
// mensaje cifrado = base64( iv de 12 bytes + texto cifrado con su etiqueta )
public class Cifrado {
    private static final SecureRandom azar = new SecureRandom();

    // clave nueva de 256 bits en base64 (la que se le da a cada ws al autenticarse)
    public static String nuevaClave() throws Exception {
        KeyGenerator gen = KeyGenerator.getInstance("AES");
        gen.init(256);
        return Base64.getEncoder().encodeToString(gen.generateKey().getEncoded());
    }

    public static String cifrar(String texto, String claveB64) throws Exception {
        byte[] iv = new byte[12];
        azar.nextBytes(iv); // un iv distinto en cada mensaje, nunca se repite con la misma clave
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, clave(claveB64), new GCMParameterSpec(128, iv));
        byte[] cifrado = c.doFinal(texto.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(12 + cifrado.length).put(iv).put(cifrado).array());
    }

    // lanza excepcion si el mensaje no se puede descifrar con esa clave
    public static String descifrar(String mensajeB64, String claveB64) throws Exception {
        byte[] todo = Base64.getDecoder().decode(mensajeB64);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, clave(claveB64), new GCMParameterSpec(128, todo, 0, 12));
        return new String(c.doFinal(todo, 12, todo.length - 12), StandardCharsets.UTF_8);
    }

    private static SecretKey clave(String claveB64) {
        return new SecretKeySpec(Base64.getDecoder().decode(claveB64), "AES");
    }
}
