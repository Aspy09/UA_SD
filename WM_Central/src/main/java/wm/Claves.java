package wm;

import java.util.concurrent.ConcurrentHashMap;

// clave AES de cada ws autenticada. estan solo en memoria: si la central se reinicia,
// los monitores se vuelven a autenticar con su token y reciben una clave nueva
public class Claves {
    private static final ConcurrentHashMap<String, String> claves = new ConcurrentHashMap<>();
    // clave que se acaba de revocar: solo sirve para leer el FIN del riego que se ha cortado
    private static final ConcurrentHashMap<String, String> revocadas = new ConcurrentHashMap<>();

    // clave nueva para una ws (cada ws tiene la suya)
    public static String nueva(String idWS) throws Exception {
        String clave = Cifrado.nuevaClave();
        claves.put(idWS, clave);
        revocadas.remove(idWS);
        return clave;
    }

    public static String de(String idWS) {
        return claves.get(idWS);
    }

    // revocar: la ws ya no puede hablar con la central hasta que se autentique otra vez
    public static boolean quitar(String idWS) {
        String antigua = claves.remove(idWS);
        if (antigua != null) revocadas.put(idWS, antigua);
        return antigua != null;
    }

    // la clave revocada (solo para leer el final del riego cortado)
    public static String revocada(String idWS) {
        return revocadas.get(idWS);
    }

    // ya ha llegado el FIN: la clave revocada ya no sirve para nada
    public static void olvidarRevocada(String idWS) {
        revocadas.remove(idWS);
    }

    public static boolean tiene(String idWS) {
        return claves.containsKey(idWS);
    }
}
