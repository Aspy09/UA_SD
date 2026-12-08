package wm;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Properties;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;

// hilo que lee las ordenes de central y se queda solo con las de esta estacion
public class ConsumidorOrdenes extends Thread {
    private final String broker;
    private final String idWS;
    private final String region; // provincia: solo se leen las ordenes de su topic

    // volatile: los escribe el hilo del shutdown hook y los lee este hilo
    private volatile boolean cerrando = false;               // el programa se esta cerrando
    private volatile KafkaConsumer<String, String> actual;   // consumidor en uso (cambia si se relanza)

    public ConsumidorOrdenes(String broker, String idWS, String region) {
        this.broker = broker;
        this.idWS = idWS;
        this.region = region;
    }

    public void run() {
        // al cerrar el programa (Ctrl+C o docker stop) despedirse del grupo.
        // Se registra una sola vez aqui fuera: si el consumidor se relanza no hay que repetirlo
        Thread hiloConsumidor = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            cerrando = true;
            KafkaConsumer<String, String> c = actual;
            if (c != null) c.wakeup(); // hace que poll() lance WakeupException
            try {
                hiloConsumidor.join(3000); // esperar a que se cierre bien
            } catch (InterruptedException e) {
                // nada
            }
        }));

        // Si el consumidor falla (ej. kafka lento o reiniciandose) se crea otro a los 5 s.
        // Antes el hilo moria: el engine seguia vivo y respondiendo al monitor pero ya no
        // recibia ordenes, y nadie se enteraba
        boolean primeraVez = true;
        while (!cerrando) {
            try {
                consumir(primeraVez);
                return; // consumir solo vuelve normal si el programa se esta cerrando
            } catch (WakeupException e) {
                return; // cierre normal. try-with-resources hace close() y kafka nos saca del grupo
            } catch (Exception e) {
                System.out.println("[KAFKA] Error en el consumidor de ordenes: " + e + ". Lo relanzo en 5 s");
                primeraVez = false;
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    // crea el consumidor y lee ordenes hasta que falle o se cierre el programa
    private void consumir(boolean primeraVez) {
        //1.configurar el consumidor
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, idWS); // cada engine su grupo: recibe todas las ordenes de su provincia
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        // si el engine muere sin despedirse, kafka lo expulsa a los 10 s (por defecto 45)
        props.put(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, 10000);

        try (KafkaConsumer<String, String> consumidor = new KafkaConsumer<>(props)) {
            actual = consumidor;
            if (cerrando) return; // el cierre llego mientras se creaba

             //2.suscribirse a las ordenes y al latido de la central
            consumidor.subscribe(List.of(KafkaEngine.ordenes(region), KafkaEngine.LATIDO), new ConsumerRebalanceListener() {
                public void onPartitionsAssigned(Collection<TopicPartition> particiones) {
                    for (TopicPartition p : particiones) {
                        // latido: siempre desde el final (uno viejo haria creer que la central esta viva)
                        // ordenes: al arrancar desde el final; al relanzar, donde se quedo (no perder ninguna)
                        if (p.topic().equals(KafkaEngine.LATIDO) || primeraVez) {
                            consumidor.seekToEnd(List.of(p));
                            consumidor.position(p); // calcular la posicion ya (seekToEnd es perezoso)
                        }
                    }
                    // solo estamos listos si kafka nos ha dado particiones de verdad
                    if (!particiones.isEmpty()) {
                        System.out.println("[KAFKA] Listo para recibir ordenes de " + idWS);
                        Estacion.vigilarCentral();
                        App.iniciarMenu();
                    }
                }
                public void onPartitionsRevoked(Collection<TopicPartition> particiones) {
                }
            });

            //3.pedir mensajes nuevos todo el rato (si no hay, espera 1 s)
            while (!cerrando) {
                for (ConsumerRecord<String, String> m : consumidor.poll(Duration.ofSeconds(1))) {
                    if (m.topic().equals(KafkaEngine.LATIDO)) {
                        Estacion.latidoCentral();
                        continue;
                    }
                    
                    String orden = m.value();
                    String[] c = orden.split("#");

                    // orden cifrada para nosotros: id_ws#cifrado. Si no se puede descifrar
                    // (clave distinta o mensaje cambiado por el camino) no se entiende
                    boolean cifrada = c.length == 2 && c[0].equals(idWS);
                    if (cifrada) {
                        try {
                            String k = KafkaEngine.getClave();
                            if (k == null) throw new IllegalStateException("sin clave");
                            orden = Cifrado.descifrar(c[1], k);
                        } catch (Exception e) {
                            System.out.println(">> Mensajes con WM_Central no comprensibles");
                            continue;
                        }
                        c = orden.split("#");
                    }

                    // ORDEN#id_ws#... -> solo las nuestras o las de TODAS
                    // (las cifradas de otras estaciones tambien se saltan aqui)
                    if (c.length < 2) continue;
                    if (!c[1].equals(idWS) && !c[1].equals("TODAS")) continue;

                    // con clave todo tiene que venir cifrado: una orden en claro puede ser falsa
                    if (!cifrada && KafkaEngine.getClave() != null) {
                        System.out.println(">> Mensajes con WM_Central no comprensibles (orden sin cifrar: " + orden + ")");
                        continue;
                    }
                    System.out.println("[KAFKA] <- orden: " + orden + (cifrada ? " (cifrada)" : ""));
                    // try dentro del for: una orden mal escrita no debe parar el hilo
                    try {
                        Estacion.procesarOrden(c);
                    } catch (Exception e) {
                        System.out.println("[KAFKA] Orden incorrecta (" + orden + "): " + e);
                    }
                }
            }
        }
    }
}