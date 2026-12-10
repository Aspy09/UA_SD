package wm;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

// el engine con kafka: enviar telemetria y solicitudes
public class KafkaEngine {
    // nombres de los topics
    public static final String SOLICITUDES = "wm.solicitudes";
    // las ordenes van en un topic por provincia (wm.ordenes.ALICANTE...), asi cada engine solo lee las de su provincia
    public static String ordenes(String region) {
        return "wm.ordenes." + region;
    }
    public static final String TELEMETRIA = "wm.telemetria";
    public static final String ERRORES = "wm.errores"; // los errores se los mando a la central

    public static final String LATIDO = "wm.latido"; // la central publica aqui un latido cada segundo
    
    private static boolean escuchando = false;
    private static String broker;
    private static KafkaProducer<String, String> productor;

    // clave AES de esta estacion: la da la central al monitor al autenticarse y el monitor nos la pasa.
    // null = sin clave (release 1 o revocada): los mensajes van sin cifrar
    private static volatile String clave = null;

    // ip de este ordenador para la auditoria de la central: va en la cabecera "ip" de cada mensaje.
    // En docker la ip del contenedor no sirve, asi que los scripts pasan la del ordenador en IP_HOST
    private static final String IP = ipLocal();

    private static String ipLocal() {
        String ip = System.getenv("IP_HOST");
        if (ip != null && !ip.isBlank()) return ip.trim();
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "desconocida";
        }
    }

    private static ProducerRecord<String, String> conIp(ProducerRecord<String, String> r) {
        r.headers().add("ip", IP.getBytes(StandardCharsets.UTF_8));
        return r;
    }

    public static void setClave(String nueva) {
        clave = nueva;
    }

    public static String getClave() {
        return clave;
    }

    public static void iniciar(String brokerKafka) {
        broker = brokerKafka;

        // los mensajes son texto (clave y valor)
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        // si kafka esta caido, no quedarse bloqueado mas de 5s al enviar
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
        productor = new KafkaProducer<>(props);
    }

    // key = id de la estacion, asi todos sus mensajes llegan en orden.
    // con clave, el mensaje va cifrado: id_ws#cifrado (el id en claro para que la central sepa que clave usar)
    public static void enviar(String topic, String idWS, String mensaje) {
        String k = clave;
        String valor = mensaje;
        if (k != null) {
            try {
                valor = idWS + "#" + Cifrado.cifrar(mensaje, k);
            } catch (Exception e) {
                System.out.println("[KAFKA] No se pudo cifrar " + mensaje + ": " + e.getMessage());
                return;
            }
        }
        productor.send(conIp(new ProducerRecord<>(topic, idWS, valor)));
        System.out.println("[KAFKA] -> " + topic + ": " + mensaje + (k != null ? " (cifrado)" : ""));
    }
        // mandar un error a la central para que lo vea en sus alertas: ERROR#quien#texto
    public static void error(String idWS, String texto) {
        enviar(ERRORES, idWS, "ERROR#" + idWS + "#" + texto);
    }

    // arranca el hilo que lee las ordenes (solo una vez, aunque reconectemos con el monitor)
    public static synchronized void escucharOrdenes(String idWS, String region) {
        if (escuchando) return;
        escuchando = true;
        new ConsumidorOrdenes(broker, idWS, region).start();
    }
}