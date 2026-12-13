# Uso de IA — WaterManagement

**Herramienta:** Claude (Anthropic), en conversación, sin acceso al repositorio.
**Matias Argüello:** Monitor, Engine, Operario, Docker y pruebas.

La usé para planificar, para que me explicara conceptos (sockets, Kafka, Docker) y para obtener el codigo por pasos pequeños, pidiendo la explicación de cada bloque. Cada paso lo escribí en mi rama, lo probé antes del commit y si fallaba, volvía con el error para ajustarlo.

| Fecha | Prompt (resumen) | Qué hice con la respuesta |
|---|---|---|
| 14/10 | Revisar el código inicial y repartir tareas; clase de protocolo con tramas STX/ETX/LRC | Plan de fases y base de `Protocolo.java`, adaptada entre los dos |
| 15/10 | Monitor: registro en la central y servidor del Engine con SALUD cada segundo, explicado bloque a bloque | Implementado y probado contra la central local |
| 15/10 | Engine: conexión al Monitor y avería simulada con una tecla | Implementado y probado |
| 20/10 | "Si cierro la central se caen el Monitor y el Engine" | Reconexiones con timeouts y sincronización del estado de avería |
| 20/10 | Engine con Kafka: órdenes filtradas, riego con telemetría y menú; "la orden llega pero no riega" | Implementado; el menú solo aparece cuando Kafka asigna particiones |
| 20/10 | Operario: menú, notificaciones y modo fichero según el PDF | Implementado. Decidí no validar en el operario lo que ya valida la central |
| 21/10 | Docker y scripts para no abrir 6 terminales | Dockerfiles, `docker-compose.yml`, `estacion.sh` y `operario.sh` |
| 21/10 | Automatizar escenarios de prueba; mensajes que se perdían en Kafka | Script de pruebas. Rechacé cambiar a `assign()` por alterar la arquitectura del README; cierre ordenado del consumidor y `session.timeout.ms` a 10 s |
| 28/10 | Explicación de topics, particiones, grupos y escalado por provincia | Estudio para la defensa, sin cambios de código |
| 30/10 | Revisar el proyecto contra la guía de corrección | Lista de pendientes repartida entre los dos |


---

**Parte Yousra:** WM_Central (sockets, lógica de riegos, base de datos, Kafka y panel web) y despliegue en Railway.
**Herramienta:** Claude Code.

La usé para planificar, entender los conceptos y el código, implementar, depurar y desplegar la central. Le pedía que me explicara cada parte para entender lo que hacía. Yo tomaba las decisiones, probaba el funcionamiento y le comunicaba los errores para corregirlos. El panel web lo generó la IA, porque no tenía experiencia con HTML.

| Fecha | Prompt (resumen) | Qué hice con la respuesta |
|---|---|---|
| 14/10 | Planificar mi parte y organizar el trabajo con Matías | Acordamos el reparto de tareas, respetando la estructura exigida |
| 14–16/10 | Servidor de sockets de la central, protocolo STX/ETX/LRC y conexión con Kafka | Pedí la explicación de cada parte, lo probé y le pasé los errores para corregirlos |
| 15/10 | Guardar y cargar las estaciones en SQLite | Comprobé que las estaciones se recuperan al reiniciar la central |
| 18/10 | Lógica de riego y comunicación entre operario, central y estaciones | Revisé las explicaciones y probé el ciclo completo |
| 18–26/10 | Generar el panel web y mejorar su diseño y funciones | La IA generó la página; probé los estados y las órdenes desde el navegador |
| 19–26/10 | Desplegar la central y Kafka en Railway | Seguí los pasos, configuré el despliegue y lo probé en el aula |
| 28–30/10 | Escalabilidad, resiliencia y cambios pedidos por el profesor | Decidí qué cambiar, lo probé y comprobé que funcionara |


### prompts del release 2 parte YOUSRA
**Herramienta:** Claude Code.

### 28–30/11: Planificación y arquitectura

- Análisis de los requisitos principales de la Release 2 y de los criterios establecidos en la guía de corrección.
- Estudio de la arquitectura de comunicación entre la central, el Front y el módulo WM_W.
- Comprensión de las responsabilidades y del funcionamiento del módulo WM_Registry.
- Revisión e implementación de los mecanismos de registro y baja mediante HTTPS, incluyendo la gestión de tokens con caducidad y el almacenamiento seguro de sus hashes.
- Desarrollo y revisión del endpoint de validación de tokens para su integración con la central.

### 07/12: Seguridad y comunicación entre componentes

- Estudio de los fundamentos de TLS, API REST y cifrado AES-GCM.
- Análisis de los mecanismos de autenticación y protección de las comunicaciones entre estaciones y central.
- Implementación y revisión del sistema de gestión de claves AES individuales y del cifrado de órdenes y datos de telemetría.
- Revisión de los procedimientos de revocación de claves y registro de eventos de seguridad.
- Desarrollo de la estructura del Front en Node.js y análisis de su comunicación con la API de la central.
- Revisión de buenas prácticas para la protección de contraseñas y la gestión de variables de entorno.
- Estudio de las observaciones realizadas por el profesor sobre persistencia de credenciales, separación de los procesos de registro y autenticación, reconexión de estaciones y auditoría.
- Diseño e implementación de mejoras en el sistema de auditoría, incluyendo el almacenamiento estructurado de eventos, filtros de consulta y registro de direcciones IP.

### 10/12: Validación y despliegue

- Comprobación de los requisitos de la Release 2 según la guía de corrección.
- Preparación y ejecución de casos de prueba relacionados con la modificación y revocación de claves.
- Revisión del funcionamiento del endpoint POST /api/alertas y separación de API_Central como módulo independiente.
- Corrección de errores y mejora de los mensajes de respuesta mostrados en el Front.
- Configuración y despliegue de los servicios del proyecto en Railway.
- Configuración del proxy TCP del Registry y adaptación de los certificados digitales mediante codificación Base64.
- Revisión de la gestión de variables de entorno y secretos en el entorno de producción.
- Repaso de los fundamentos del algoritmo RSA, el funcionamiento de las claves pública y privada y la relación entre la longitud de las claves y su seguridad.

### 11/12: Entorno de pruebas

- Revisión de la configuración del entorno de ejecución mediante Docker.
- Análisis del funcionamiento y las responsabilidades de los scripts operario.sh, estación.sh y central.
- Configuración y comprobación de la comunicación entre equipos locales y servicios desplegados en Railway.
- Preparación y ejecución de pruebas distribuidas desde dos equipos de la Universidad de Alicante.

### 13/12: Revisión de seguridad

- Revisión de la conexión TLS entre el Monitor y la central y mejora para que el Monitor compruebe también que el nombre del servidor coincide con el certificado (cambio en el módulo de Matías, acordado con él y probado en local y contra Railway).


### prompts del release 2 parte MATIAS
**Herramienta:** Claude (Anthropic), en conversación, con acceso de solo lectura al repositorio. Los commits y los PR los hice yo.

La usé para entender lo nuevo de la Release 2 (TLS, REST, tokens, AES-GCM y OpenWeather), para obtener el código por pasos y para revisar el proyecto antes de pasarlo a main. Yo tomé las decisiones de diseño, apliqué cada cambio en mi rama mati y lo probé antes del commit.

### 29–30/11: Planificación y correcciones de la Release 1

- Lectura del enunciado de la Release 2 y de las correcciones del profesor sobre la Release 1.
- Reparto del trabajo con Yousra: WM_W, Monitor, Engine y las correcciones de la Release 1 para mí.
- Direcciones de la central, Kafka y el panel leídas de un archivo .env en lugar de estar escritas en los scripts.
- Monitor que reintenta si la central no contesta, consumidor de órdenes del Engine que se relanza a los 5 s y opciones kill y levantar en estacion.sh.

### 30/11–01/12: Detección de la caída de la central

- Latido de la central cada segundo en el topic wm.latido.
- Engine y operario que avisan si deja de llegar el latido: el Engine termina el riego en curso y no admite riegos nuevos, y el operario no envía peticiones.
- Explicación del latido y de la caída de la central en el Readme.

### 01–07/12: WM_W, oficina del clima

- Diseño del módulo: ciudades de cada estación en clima.txt, menú para cambiar ciudades y simular mal tiempo, y último estado conocido si OpenWeather no responde.
- Consulta a OpenWeather cada 4 s y aviso a API_Central con PUT y DELETE solo cuando cambia el clima de una estación.
- Obtención de la API key de OpenWeather y lectura desde el .env.

### 08/12: Seguridad en el Monitor y el Engine

- Explicación de TLS con certificado autofirmado, tokens con caducidad y cifrado AES-GCM.
- Monitor: menú de alta y baja en WM_Registry por HTTPS, socket TLS con la central, AUTENTICAR y RECONECTAR con token y clave, y envío de la clave al Engine.
- Engine: cifrado y descifrado de los mensajes de Kafka con la clave de su estación, orden CLIMA y aviso de mensajes no comprensibles.

### 10/12: Cambios finales y revisión

- Revisión del código de main y de mi PR antes de pasarlo a main.
- Cambios pedidos por Yousra: aviso de WM_W a la central con POST /api/alertas si OpenWeather no responde, IP del equipo en la cabecera de los mensajes de Kafka del Engine y del operario para la auditoría, y mensaje del Monitor cuando no puede conectar con la central.
- Apartado 11 del Readme con WM_W, el Monitor, el Engine y el despliegue mixto.

### 12/12: Pruebas en Railway y memoria

- Configuración del .env para conectar los equipos con los servicios de Railway y comprobación de los puertos de los proxies TCP.
- Guion de pruebas de la Release 2 y comandos para cada captura.
- Redacción de la memoria a partir de la de la Release 1 y de las capturas, y revisión de erratas.
