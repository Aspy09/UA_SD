package wm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

// la central con kafka: crear los topics y enviar mensajes
public class KafkaCentral {
    // nombres de los topics (los del readme)
    public static final String SOLICITUDES = "wm.solicitudes";
    public static final String TELEMETRIA = "wm.telemetria";
    public static final String NOTIFICACIONES = "wm.notificaciones";
    public static final String ESTACIONES = "wm.estaciones";
    // los otros modulos (engine, operario) mandan aqui sus errores: ERROR#quien#texto
    public static final String ERRORES = "wm.errores";

    // la central publica aqui un latido cada segundo: los FO y los engines saben si sigue viva
    public static final String LATIDO = "wm.latido";

    // provincias: cada una tiene su propio topic de ordenes (wm.ordenes.ALICANTE...)
    // asi cada engine solo recibe las ordenes de su provincia y no las de todas
    public static final String[] REGIONES = { "ALICANTE", "VALENCIA", "MADRID", "BARCELONA", "SEVILLA" };

    private static String broker;
    private static KafkaProducer<String, String> productor;

    public static void iniciar(String brokerKafka) throws Exception {
        broker = brokerKafka;

        //1.crear los topics que falten
        crearTopics();

        //2.crear el productor, los mensajes son texto
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, broker);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        productor = new KafkaProducer<>(props);

        //3.latido: un mensaje cada segundo en wm.latido. Si deja de llegar,
        // los FO y los engines saben que la central se ha caido
        Thread latido = new Thread(() -> {
            while (true) {
                try {
                    productor.send(new ProducerRecord<>(LATIDO, "CENTRAL", "LATIDO#CENTRAL")); // sin println: uno por segundo
                } catch (Exception e) {
                    // kafka no disponible: el latido no llega, que es lo que veran los demas
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        latido.setDaemon(true);
        latido.start();
    }

    private static void crearTopics() throws Exception {
        Properties props = new Properties();
        props.put("bootstrap.servers", broker);
        // si kafka esta apagado que de error a los 10s
        props.put("request.timeout.ms", "5000");
        props.put("default.api.timeout.ms", "10000");

        try (AdminClient admin = AdminClient.create(props)) {
            //1.ver que topics hay ya
            Set<String> existentes = admin.listTopics().names().get();

            //2.apuntar los que no estan
            List<NewTopic> nuevos = new ArrayList<>();
                        List<String> topics = new ArrayList<>(List.of(SOLICITUDES, TELEMETRIA, NOTIFICACIONES, ESTACIONES, ERRORES, LATIDO));
            for (String r : REGIONES) topics.add(ordenes(r)); // y uno de ordenes por provincia
            for (String topic : topics) {
                if (!existentes.contains(topic)) {
                    NewTopic nuevo = new NewTopic(topic, 1, (short) 1); // 1 particion y 1 replica
                    // los latidos solo sirven en el momento: kafka los borra al minuto para que no se acumulen
                    if (topic.equals(LATIDO)) nuevo.configs(Map.of("retention.ms", "60000", "segment.ms", "60000"));
                    nuevos.add(nuevo);
                }
            }

            //3.crearlos
            if (!nuevos.isEmpty()) {
                admin.createTopics(nuevos).all().get();
                System.out.println("[KAFKA] Topics creados: " + nuevos.size());
            }
        }
    }

    // key = id de la ws o del fo, asi sus mensajes llegan en orden
    public static void enviar(String topic, String key, String mensaje) {
        productor.send(new ProducerRecord<>(topic, key, mensaje));
        System.out.println("[KAFKA] -> " + topic + ": " + mensaje);
    }

    // orden para el engine de una ws, por el topic de su provincia.
    // si la ws esta autenticada (tiene clave) va cifrada: id_ws#cifrado (el id en claro para saber que clave usar)
    public static void orden(String region, String idWS, String mensaje) {
        String clave = Claves.de(idWS);
        String valor = mensaje;
        if (clave != null) {
            try {
                valor = idWS + "#" + Cifrado.cifrar(mensaje, clave);
            } catch (Exception e) {
                Mensajes.alerta("No se puede cifrar la orden para " + idWS + ": " + e.getMessage());
                return;
            }
        }
        productor.send(new ProducerRecord<>(ordenes(region), idWS, valor));
        System.out.println("[KAFKA] -> " + ordenes(region) + ": " + mensaje + (clave != null ? " (cifrado)" : ""));
    }

    // topic de ordenes de una provincia
    public static String ordenes(String region) {
        return "wm.ordenes." + region;
    }

    // si es una de nuestras provincias
    public static boolean esRegion(String region) {
        return List.of(REGIONES).contains(region);
    }

    public static String getBroker() {
        return broker;
    }
}
