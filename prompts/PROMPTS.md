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
