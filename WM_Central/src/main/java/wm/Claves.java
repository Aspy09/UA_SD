package wm;

import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;

// clave AES de cada ws autenticada. se guardan en la tabla claves de la bd y duran hasta que se revocan:
// si la central se cae, al volver las carga y la ws solo tiene que reconectarse (RECONECTAR), sin token ni registry
public class Claves {
    private static final ConcurrentHashMap<String, String> claves = new ConcurrentHashMap<>();
    // clave que se acaba de revocar: solo sirve para leer el FIN del riego que se ha cortado
    private static final ConcurrentHashMap<String, String> revocadas = new ConcurrentHashMap<>();
    // prueba de la guia de correccion: la clave buena de una ws a la que se le ha cambiado la clave solo en la central
    private static final ConcurrentHashMap<String, String> originales = new ConcurrentHashMap<>();

    // al arrancar la central: las claves que habia antes de caerse
    public static int cargar() throws Exception {
        for (String[] f : BaseDatos.cargarClaves()) claves.put(f[0], f[1]);
        return claves.size();
    }

    // clave nueva para una ws (cada ws tiene la suya). se guarda antes de darsela
    public static String nueva(String idWS) throws Exception {
        String clave = Cifrado.nuevaClave();
        BaseDatos.guardarClave(idWS, clave, LocalDateTime.now().withNano(0).toString());
        claves.put(idWS, clave);
        revocadas.remove(idWS);
        originales.remove(idWS);
        return clave;
    }

    public static String de(String idWS) {
        return claves.get(idWS);
    }

    // revocar (solo a mano, desde el menu, el panel o la api): la ws tiene que autenticarse otra vez
    public static boolean quitar(String idWS) {
        String antigua = claves.remove(idWS);
        originales.remove(idWS);
        try {
            BaseDatos.borrarClave(idWS);
        } catch (Exception e) {
            System.out.println("No se pudo borrar la clave de " + idWS + " de la bd: " + e.getMessage());
        }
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

    // cambia la clave SOLO en la central (la ws sigue con la buena): los mensajes dejan de entenderse en los dos lados.
    // no se guarda en la bd, asi que la buena no se pierde
    public static boolean alterar(String idWS) throws Exception {
        String buena = claves.get(idWS);
        if (buena == null) return false;
        originales.putIfAbsent(idWS, buena);
        claves.put(idWS, Cifrado.nuevaClave());
        return true;
    }

    // vuelve a poner la clave buena: la comunicacion se recupera sola
    public static boolean restaurar(String idWS) {
        String buena = originales.remove(idWS);
        if (buena == null) return false;
        claves.put(idWS, buena);
        return true;
    }

    public static boolean alterada(String idWS) {
        return originales.containsKey(idWS);
    }

    public static boolean tiene(String idWS) {
        return claves.containsKey(idWS);
    }
}
