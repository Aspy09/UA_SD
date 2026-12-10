# Protocolo de comunicación — WaterManagement

Este documento define cómo se hablan los módulos. **Cualquier cambio aquí se avisa a la otra persona antes de programarlo.**

---

## 1. Reglas generales

- Los campos de cada mensaje se separan con `#`. El primer campo es siempre el **código de operación**.
- Texto en ASCII, sin tildes ni `#` dentro de los campos (ej. ubicación `Parque Norte`, no `Parque Nórte`).
- IDs: estaciones `WS-01`, `WS-02`…; operarios `FO-01`, `FO-02`…; la propia central se identifica como `CENTRAL`.

### Estados de una WS

| Estado | Color en el panel | Significado |
|---|---|---|
| `DISPONIBLE` | Verde | Conectada, sin averías, esperando riego |
| `REGANDO` | Verde parpadeando | Regando ahora mismo |
| `FUGA` | Rojo | Avería detectada; no puede regar |
| `FUERA_DE_SERVICIO` | Naranja | Bloqueada por CENTRAL |
| `DESCONECTADA` | Gris | Su Monitor no está conectado a CENTRAL |

---

## 2. Sockets: formato de trama

Se usa en **Monitor ↔ CENTRAL** y en **Engine ↔ Monitor**.

```
<STX><DATA><ETX><LRC>
```

| Símbolo | Byte | Para qué sirve |
|---|---|---|
| `STX` | `0x02` | Inicio de mensaje |
| `ETX` | `0x03` | Fin de mensaje |
| `LRC` | 1 byte | XOR de todos los bytes de `DATA` |
| `ENQ` | `0x05` | "¿Estás ahí?" al abrir la conexión |
| `ACK` | `0x06` | Trama recibida correctamente |
| `NACK` | `0x15` | Trama corrupta (el LRC no coincide) → el emisor la reenvía |
| `EOT` | `0x04` | Fin de la comunicación, se va a cerrar |

**Ejemplo:** `DATA = "OK#WS-01"` → LRC = `0x0F` → se envía `02 'OK#WS-01' 03 0F`.

### Flujo

La conexión es **persistente**: se abre una vez y se mantiene. Si se cierra sin `EOT` (el `readLine`/`read` devuelve fin de flujo), el otro extremo lo trata como **desconexión**.

```
Cliente                         Servidor
  |--- ENQ ------------------------>|
  |<-------------------------- ACK -|
  |                                 |
  |--- STX PETICION ETX LRC ------->|   ┐
  |<-------------------------- ACK -|   │ se repite
  |<------ STX RESPUESTA ETX LRC ---|   │ tantas veces
  |--- ACK ------------------------>|   ┘ como haga falta
  |                                 |
  |--- EOT ------------------------>|   (solo al cerrar de forma ordenada)
```

Cualquiera de los dos extremos puede iniciar una petición (ej. el Monitor manda `AVERIA` cuando quiera; el Monitor pregunta `SALUD` al Engine cada segundo).

---

## 3. Monitor (WM_WS_M) ↔ CENTRAL (WM_Central)

El Monitor es el **cliente**; CENTRAL es el **servidor** (puerto pasado por argumento).

Argumentos del Monitor: `<puerto_para_engine> <ip_central:puerto> <id_ws> <ubicacion> [provincia]`
(la provincia es una de `ALICANTE`, `VALENCIA`, `MADRID`, `BARCELONA`, `SEVILLA`; si no se pone, `ALICANTE`).
(la ubicación se añade como 4º argumento porque el enunciado pide enviarla al registrarse).

| Petición (Monitor → CENTRAL) | Respuesta (CENTRAL → Monitor) | Qué hace CENTRAL |
|---|---|---|
| `REGISTRO#<id_ws>#<ubicacion>#<provincia>` | `OK#<id_ws>` | Si el ID no existe en BD, lo da de alta (con su provincia). Lo marca `DISPONIBLE` (o `FUERA_DE_SERVICIO` si estaba bloqueada). |
| | `KO#<id_ws>#REGION_DESCONOCIDA` | Si la provincia no es una de las 5. |
| | `KO#<id_ws>#<motivo>` | Ej. `KO#WS-01#REGION_DESCONOCIDA`. El Monitor termina. Excepción: con `YA_CONECTADA` (la CENTRAL aún ve la conexión anterior del mismo Monitor, recién reiniciado) reintenta 3 veces cada 5 s y solo termina si sigue. Si la CENTRAL no contesta, reintenta cada 5 s. |
| `AVERIA#<id_ws>` | `OK#<id_ws>` | Marca `FUGA`. Si estaba regando, ordena `PARAR`. |
| `RESUELTO#<id_ws>` | `OK#<id_ws>` | Marca `DISPONIBLE`. |
| `VIDA#<id_ws>` | `OK#<id_ws>` | Mensaje de vida: el Monitor lo manda cada segundo (si no ha mandado otra cosa). |

Desconexión → CENTRAL marca la WS como `DESCONECTADA` si se cierra el socket o si pasan **5 s sin recibir ningún mensaje** del Monitor (así se detecta también un corte de red).

---

## 4. Engine (WM_WS_E) ↔ Monitor (WM_WS_M)

El Engine es el **cliente**; el Monitor es el **servidor**.

| Petición | Respuesta | Notas |
|---|---|---|
| Engine → Monitor: `CONECTAR` | `ID#<id_ws>#<ubicacion>#<provincia>` | Así el Engine sabe qué WS es (el ID lo valida CENTRAL al registrar el Monitor) y de qué provincia, para leer solo sus órdenes. |
| | `KO#NO_REGISTRADA` | Si CENTRAL aún no ha aceptado el registro. El Engine reintenta. |
| Monitor → Engine (cada 1 s): `SALUD#<id_ws>` | `OK#<id_ws>` o `KO#<id_ws>` | El Engine responde `KO` mientras el usuario tenga simulada la avería (tecla). |

Si el Engine responde `KO` o no responde en ~3 s → el Monitor envía `AVERIA` a CENTRAL.
Cuando vuelve a responder `OK` → el Monitor envía `RESUELTO`.

---

## 5. Kafka

En Kafka **no** se usa STX/ETX/LRC: Kafka ya separa los mensajes y garantiza su integridad. Se envía solo el texto `CODIGO#campo#...`.

Como **key** de cada mensaje se pone el ID de la WS (o del FO en `wm.notificaciones`), para que los mensajes de una misma WS lleguen en orden.

| Topic | Quién escribe → quién lee |
|---|---|
| `wm.solicitudes` | FO y Engine → CENTRAL |
| `wm.ordenes.<PROVINCIA>` | CENTRAL → Engines de esa provincia (uno por provincia: `wm.ordenes.ALICANTE`, `wm.ordenes.MADRID`...) |
| `wm.telemetria` | Engines → CENTRAL |
| `wm.notificaciones` | CENTRAL → FO |
| `wm.estaciones` | CENTRAL → FO (estado de todas las WS) |
| `wm.errores` | Engines y FO → CENTRAL (sus errores, salen en las alertas del panel) |
| `wm.latido` | CENTRAL → Engines y FO (un latido por segundo para saber si sigue viva) |

**group.id:** CENTRAL usa `central`. Cada Engine usa su ID (`WS-01`) y cada FO el suyo (`FO-01`), para que **todos** reciban todos los mensajes del topic y cada uno filtre los que le tocan.

**Escalabilidad (un topic de órdenes por provincia):** si todos los Engines leyeran un único `wm.ordenes`, con millones de estaciones cada Engine recibiría las órdenes de todas. Por eso hay un topic por provincia y cada Engine solo se suscribe al de la suya: recibe únicamente las órdenes de las estaciones de su provincia.

### `wm.solicitudes` (FO / Engine → CENTRAL)
| Mensaje | Significado |
|---|---|
| `RIEGO#<origen>#<id_ws>#<segundos>` | Pide regar `<id_ws>` durante `<segundos>`. `<origen>` = ID del FO, o el ID de la WS si se pide desde el menú de la estación. |

### `wm.ordenes.<PROVINCIA>` (CENTRAL → Engine)
| Mensaje | Significado |
|---|---|
| `INICIAR#<id_ws>#<origen>#<segundos>` | Abrir electroválvula. `<origen>` = FO, WS o `CENTRAL`. |
| `PARAR#<id_ws>` | Cerrar electroválvula (por avería). |
| `BLOQUEAR#<id_ws>` | Parar si riega y pasar a `FUERA_DE_SERVICIO`. |
| `ACTIVAR#<id_ws>` | Volver a `DISPONIBLE`. |

`<id_ws>` = `TODAS` para enviar la orden a todas las estaciones.

### `wm.telemetria` (Engine → CENTRAL)
| Mensaje | Cuándo |
|---|---|
| `INICIADO#<id_ws>` | Ha abierto la electroválvula tras `INICIAR`. |
| `RECHAZADO#<id_ws>#<motivo>` | No puede regar (ej. `FUGA`). |
| `RIEGO#<id_ws>#<caudal_l_min>#<volumen_l>` | Cada segundo mientras riega. Decimales con punto: `11.4`. |
| `FIN#<id_ws>#<volumen_total_l>#<duracion_s>#<motivo>` | Fin del riego. Motivo: `TIEMPO`, `MANUAL`, `AVERIA` o `BLOQUEO`. |

### `wm.notificaciones` (CENTRAL → FO)
| Mensaje | Cuándo |
|---|---|
| `INFO#<id_fo>#<id_ws>#<texto>` | Pasos intermedios ("Validando estacion", "Esperando confirmacion de la WS"…). |
| `AUTORIZADO#<id_fo>#<id_ws>` | La WS ha confirmado `INICIADO`. |
| `DENEGADO#<id_fo>#<id_ws>#<motivo>` | Motivo: `NO_EXISTE`, `DESCONECTADA`, `FUGA`, `FUERA_DE_SERVICIO`, `OCUPADA`, `RECHAZADO`, `OPERARIO_NO_EXISTE`, `ERROR_BD`, `OTRA_PROVINCIA` (el operario pide una estación que no es de su provincia), `SIN_RESPUESTA` (la estación no confirmó el riego en 15 s: se cancela la reserva). |
| `RIEGO#<id_fo>#<id_ws>#<caudal>#<volumen>` | Reenvío de la telemetría solo al FO que pidió el riego. |
| `AVERIA#<id_fo>#<id_ws>` | La WS se ha averiado durante el riego. El RESUMEN llega cuando la WS lo cierre (si el Engine se ha caído, al volver). |
| `RESUMEN#<id_fo>#<id_ws>#<volumen_total>#<duracion_s>#<motivo>` | Al terminar. Tras esto el FO espera 4 s y pide el siguiente servicio del fichero. |

### `wm.estaciones` (CENTRAL → todos los FO)
| Mensaje | Cuándo |
|---|---|
| `ESTADO#<id_ws>#<ubicacion>#<estado>#<provincia>` | Cada vez que cambia el estado de una WS (y una vez por WS al arrancar CENTRAL). Cada FO solo guarda las de su provincia. |
| `BAJA#<id_ws>` | Cuando se da de baja una WS desde el panel. Los FO la quitan de su lista. |

---

### `wm.errores` (Engines y FO → CENTRAL)
| Mensaje | Cuándo |
|---|---|
| `ERROR#<quien>#<texto>` | Un módulo tiene un problema: el Engine pierde su Monitor, el FO no puede leer su fichero o tiene una línea mal escrita, piden una estación o unos segundos no válidos... La CENTRAL lo muestra en **Alertas**. |

### `wm.latido` (CENTRAL → Engines y FO)
| Mensaje | Cuándo |
|---|---|
| `LATIDO#CENTRAL` | Cada segundo. Engines y FO lo leen siempre desde el final. Si pasan 5 s sin latido (medidos con su propio reloj, porque los de las máquinas no están sincronizados) dan la CENTRAL por caída. Kafka borra los latidos al minuto. |

### Trazabilidad
Cada riego que llega a la CENTRAL recibe un número de operación (`OP-0001`, `OP-0002`...). La CENTRAL apunta con la hora cada paso de esa operación (solicitud, validación, `INICIAR`, `INICIADO`, telemetría, `FIN`, `RESUMEN` o `DENEGADO`) y el panel muestra la historia completa de cada riego.

### Órdenes de la CENTRAL
Las órdenes a una o todas las WS (regar, bloquear, activar, dar de baja) se pueden dar desde el panel web o desde el menú de la CENTRAL en su terminal. Con `TODAS` se puede elegir también una provincia. Si la CENTRAL corre en docker, al menú se entra con `docker attach` a su contenedor. Con la CENTRAL en Railway (sin terminal) se usa `./central.sh`: el mismo menú en tu terminal, que manda las órdenes a `/api/orden` igual que los botones del panel (`PANEL=http://localhost:8080 ./central.sh` para la local).

### Operarios
Los operarios que existen están en `WM_Central/src/main/resources/operarios.txt` (`FO-01#nombre#provincia`, 3 por provincia). La CENTRAL los da de alta en la BD al arrancar. Un operario solo ve y solo puede regar las estaciones de su provincia (`operario.sh` le pasa la provincia en la variable `REGION`; aunque no la tenga, la CENTRAL lo comprueba y deniega con `OTRA_PROVINCIA`). Para salir: opción 3 del menú del operario y opción 5 del menú de la estación (la estación sigue funcionando).

### Resiliencia
- Si cae el **Monitor** durante un riego, el Engine corta el riego (`FIN#...#MONITOR`, la CENTRAL lo marca `CORTADA (MONITOR)` y el FO recibe su RESUMEN) y se queda averiado sin dejar regar hasta que el Monitor vuelva.
- Si cae el **Engine** durante un riego, el Monitor avisa de la avería a la CENTRAL y esta manda `AVERIA` al FO. El Engine apunta cada segundo el riego en marcha en `datos/riego_<id>.txt` (en docker es el volumen `wm-riegos`); al volver encuentra el fichero y manda `FIN#...#CAIDA_ENGINE` con lo que se había regado, así el FO recibe su RESUMEN.
- Si un **FO** se cierra durante un riego, el riego sigue. Al volver, Kafka le da los avisos desde donde lo dejó (su grupo guarda el offset), así que ve el resultado.
- Si cae la **CENTRAL** (o no llega a Kafka), en unos 5 s el Engine, el Monitor y el FO muestran `Imposible conectar con WM_Central`. El riego en curso termina con normalidad (su `FIN` espera en Kafka hasta que vuelva la CENTRAL), pero no se admiten riegos nuevos ni desde la estación ni desde el FO. Cuando vuelve el latido, todos lo avisan y se puede regar otra vez; los Monitores se vuelven a registrar solos.
- Si la **CENTRAL** está viva pero no contesta a una petición en 25 s, el FO muestra `Imposible conectar con WM_Central (no contesta)`.

## 6. Ejemplo completo: un riego pedido por un operario

```
FO-01   → wm.solicitudes     RIEGO#FO-01#WS-04#60
CENTRAL → wm.notificaciones  INFO#FO-01#WS-04#Validando estacion
          (CENTRAL comprueba en su estado que WS-04 está DISPONIBLE)
CENTRAL → wm.ordenes.ALICANTE INICIAR#WS-04#FO-01#60
WS-04   → wm.telemetria      INICIADO#WS-04
CENTRAL → wm.notificaciones  AUTORIZADO#FO-01#WS-04
WS-04   → wm.telemetria      RIEGO#WS-04#11.4#0.2      (cada segundo)
CENTRAL → wm.notificaciones  RIEGO#FO-01#WS-04#11.4#0.2
   ... 60 segundos ...
WS-04   → wm.telemetria      FIN#WS-04#684.0#60#TIEMPO
CENTRAL → wm.notificaciones  RESUMEN#FO-01#WS-04#684.0#60#TIEMPO
```

---

## 7. Release 2: API_Central (REST)

**Módulo aparte** (`API_Central`): es la API pública del sistema. La usan el Front, WM_W y cualquier cliente (Postman…). Recibe cada petición y la pasa a la CENTRAL por la red interna (`CENTRAL_URL`), añadiendo `X-Forwarded-For` con la IP de quien llama (para la auditoría). Solo deja pasar las rutas de la tabla de abajo; las órdenes internas del panel (`/api/orden`) no se exponen.

- Si **API_Central se cae**, la CENTRAL sigue funcionando (sockets, Kafka, riegos) y el Front muestra `Imposible conectar con API_Central`.
- Si **la CENTRAL se cae**, API_Central sigue viva y contesta `503 {"error":"WM_Central no disponible"}`; el Front muestra `WM_Central no disponible (API_Central sí responde)`.

| Variable | Para qué |
|---|---|
| `CENTRAL_URL` | Dirección interna de la CENTRAL (docker: `http://central:8080`, Railway: `http://wmcentral.railway.internal:8080`) |
| `PORT` | Puerto de la API (por defecto 8081) |

La CENTRAL expone una API REST en el mismo puerto que el panel. Todas las respuestas son JSON y llevan la cabecera CORS `Access-Control-Allow-Origin: *` para que el Front (en otro dominio) pueda usarla.

| Método | Ruta | Qué hace |
|---|---|---|
| GET | `/api/estaciones` | Todas las estaciones (estado, caudal, volumen, operario, bloqueada, alertaClima) |
| GET | `/api/estaciones/<id_ws>` | Una estación. `404` si no existe |
| PUT | `/api/estaciones/<id_ws>/clima?motivo=<texto>` | WM_W avisa de lluvia o helada |
| DELETE | `/api/estaciones/<id_ws>/clima` | WM_W avisa de que el clima vuelve a ser favorable |
| GET | `/api/operarios` | Operarios dados de alta |
| GET | `/api/riegos` | Últimos riegos con todos sus pasos |
| GET | `/api/alertas` | Últimas alertas |
| POST | `/api/alertas` | Otro módulo avisa de un error: `origen` y `texto` (ej. WM_W: `Imposible acceder al clima. Conexión con OpenWeather no disponible`). Sale en las alertas y en la auditoría (`ERROR_MODULO`) |
| GET | `/api/mensajes` | Actividad reciente |
| DELETE | `/api/estaciones/<id_ws>/clave` | Revocar la clave de una WS |
| GET | `/api/auditoria?quien=&accion=&ip=&desde=&hasta=&texto=&limite=` | Consulta de la auditoría (ver sección 9) |

Las consultas (GET) no necesitan autenticación.

**Alerta de clima:** si la WS está libre pasa a `FUERA_DE_SERVICIO`. Si está regando, el riego termina con normalidad y después pasa a `FUERA_DE_SERVICIO`. Al cancelarse vuelve a `DISPONIBLE`, salvo que también esté bloqueada por la central. La CENTRAL avisa al Engine por `wm.ordenes.<PROVINCIA>`:

| Mensaje | Cuándo |
|---|---|
| `CLIMA#<id_ws>#ON#<motivo>` | Empieza una alerta de clima |
| `CLIMA#<id_ws>#OFF` | Termina la alerta |

## 8. Release 2: WM_Registry (HTTPS)

Módulo `WM_Registry`: API REST por **HTTPS** (TLS) para dar de alta y de baja las WS. Guarda las estaciones en su propia SQLite (`registro.db`). Del token solo se guarda el hash SHA-256.

| Método | Ruta | Parámetros | Respuesta |
|---|---|---|---|
| POST | `/registro` | `id`, `ubicacion`, `provincia` | `201 {"id","token","caduca"}`. Si ya existía, le da un token nuevo |
| GET | `/registro` | | Estaciones dadas de alta (sin token) |
| GET | `/registro/<id_ws>` | | Una estación. `404` si no está dada de alta |
| DELETE | `/registro/<id_ws>` | | Baja |
| POST | `/validar` | `id`, `token` | `{"valido":true,"provincia"}` o `{"valido":false,"motivo":"NO_REGISTRADA|TOKEN_INCORRECTO|TOKEN_CADUCADO"}` |

Los parámetros van como formulario (`id=WS-14&ubicacion=...`). Alta, baja y validar necesitan la cabecera `X-API-Key`.

Configuración por variables de entorno (nada secreto en el código):

| Variable | Para qué |
|---|---|
| `PORT` | Puerto HTTPS (por defecto 8443) |
| `KEYSTORE_FILE` o `KEYSTORE_B64` | Certificado `.p12` (ruta, o el archivo en base64 para Railway) |
| `KEYSTORE_PASS` | Contraseña del certificado |
| `REGISTRY_CLAVE` | Clave que hay que mandar en `X-API-Key` |
| `TOKEN_HORAS` | Horas que dura un token (por defecto 24) |

Certificado autofirmado de prueba (no se sube a GitHub):
```
keytool -genkeypair -alias wm -keyalg RSA -keysize 2048 -validity 365 -storetype PKCS12 \
  -keystore wm.p12 -dname "CN=localhost, OU=SD, O=UA, C=ES" -ext SAN=dns:localhost,ip:127.0.0.1
```

## 9. Release 2: autenticación, cifrado y auditoría en la CENTRAL

**Socket TLS.** Si la CENTRAL tiene certificado (`KEYSTORE_FILE` o `KEYSTORE_B64`, y `KEYSTORE_PASS`, igual que el Registry), el socket con los Monitores va por TLS. Sin certificado funciona como en la Release 1.

**Autenticación con token.** Si además tiene `REGISTRY_URL` (ej. `https://localhost:8443`) y `REGISTRY_CLAVE`, la WS ya no se registra con `REGISTRO`: tiene que autenticarse con el token que le dio el Registry. La CENTRAL lo comprueba en `/validar` del Registry.

| Petición (Monitor → CENTRAL) | Respuesta | Qué hace CENTRAL |
|---|---|---|
| `AUTENTICAR#<id_ws>#<token>#<ubicacion>#<provincia>` | `OK#<id_ws>#<clave_aes_base64>` | Token válido: registra la WS y le da una clave AES-256 **única para esa WS** |
| | `KO#<id_ws>#NO_REGISTRADA` / `TOKEN_INCORRECTO` / `TOKEN_CADUCADO` / `REGISTRY_NO_RESPONDE` | Se deniega y queda en la auditoría |
| `REGISTRO#...` (Release 1) | `KO#<id_ws>#USA_AUTENTICAR` | Con Registry configurado ya no se acepta |
| `RECONECTAR#<id_ws>#<prueba>` | `OK#<id_ws>` | La WS ya estaba autenticada (se cayó la CENTRAL o se reinició el Monitor). `prueba` = el propio `id_ws` cifrado con su clave. No hace falta token ni Registry |
| | `KO#<id_ws>#NO_AUTENTICADA` / `PRUEBA_INCORRECTA` | No tiene clave (revocada o nunca se autenticó) o la prueba no se descifra: tiene que registrarse y autenticarse otra vez |
| `VIDA#<id_ws>` | `KO#<id_ws>#CLAVE_REVOCADA` | Si la CENTRAL le ha revocado la clave. El Monitor tiene que volver a mandar `AUTENTICAR` (desde su menú) |

**Registrar y autenticar son dos pasos distintos.** Registrar = alta en el Registry (`POST /registro`), que guarda el hash del token y su caducidad. Autenticar = `AUTENTICAR` en la CENTRAL con ese token: aquí es donde se comprueba la caducidad. En el Monitor son dos opciones separadas del menú.

**Las claves se guardan.** Generar y repartir una clave cuesta, así que no se pierden: la CENTRAL las guarda en la tabla `claves` de su BD (`id`, `clave`, `creada`) y el Monitor en su archivo de claves. Si la CENTRAL se cae, al volver las carga y la WS solo manda `RECONECTAR`. La clave dura hasta que se revoca a mano. Si el aparato muere (pierde su archivo de claves) es como una WS nueva: registrarse y autenticarse otra vez. El mensaje de vida (`VIDA`) no necesita volver a autenticarse.

**Cifrado de Kafka (AES-256-GCM).** Todos los mensajes entre la CENTRAL y una WS autenticada van cifrados con su clave:
```
<id_ws>#<base64( iv de 12 bytes + mensaje cifrado con su etiqueta GCM )>
```
El id va en claro para saber con qué clave descifrar. Va así en `wm.ordenes.<PROVINCIA>` (CENTRAL → Engine) y en `wm.solicitudes` y `wm.telemetria` cuando los manda una WS. Los operarios (FO) no cifran.

¿Por qué AES-GCM? Es cifrado simétrico estándar y además autentica: si el mensaje se cambia por el camino o se cifró con otra clave, el descifrado falla. Entonces la CENTRAL muestra `Imposible conectar con <id_ws>. Mensajes no comprensibles` y lo apunta en la auditoría. Con la seguridad activa, un mensaje de una WS sin cifrar se descarta.

**Prueba: clave distinta en un solo extremo.** Opción 7 del menú de la CENTRAL (o acción `alterarclave` de `/api/orden`, o `./central.sh`) cambia la clave de una WS **solo en la central**. Desde ese momento ninguno de los dos lados entiende al otro: el Engine muestra `Mensajes con WM_Central no comprensibles`, y la CENTRAL y el Front `Imposible conectar con WS-X. Mensajes no comprensibles`. La opción 8 (`restaurarclave`) vuelve a poner la clave buena y el sistema se recupera solo (`Comunicacion con WS-X restablecida`). El cambio no se guarda en la BD.

**Revocar claves.** Opción 6 del menú de la CENTRAL, acción `revocar` de `/api/orden` o `DELETE /api/estaciones/<id_ws>/clave`. La WS pasa a `FUERA_DE_SERVICIO` (si estaba regando, se le manda `PARAR`) hasta que se vuelve a autenticar y recibe una clave nueva.

**Auditoría estructurada.** No es un log: cada evento es una fila de la tabla `auditoria` de la BD de la CENTRAL (`num`, `fecha`, `ip`, `quien`, `accion`, `detalle`), y se consulta con filtros:
```
GET /api/auditoria?quien=WS-08&accion=MENSAJE_INCORRECTO
[{"fecha":"2026-12-07 11:45:01","ip":"192.168.1.85","quien":"WS-08","accion":"MENSAJE_INCORRECTO",
  "detalle":"wm.solicitudes: \"RIEGO#WS-08#WS-08#diez\" (java.lang.NumberFormatException: For input string: \"diez\")"}]
```
Filtros (todos opcionales): `quien`, `accion`, `ip`, `desde` y `hasta` (`2026-12-07 09:00`), `texto` (busca en el detalle) y `limite` (100 por defecto, máximo 1000). El Front tiene los mismos filtros. `quien` es siempre la WS u operario al que le pasa (también cuando lo hace la CENTRAL o WM_W).

Acciones: `AUTENTICACION_OK`, `AUTENTICACION_FALLIDA`, `RECONEXION_OK`, `RECONEXION_FALLIDA`, `CAMBIO_ESTADO`, `RIEGO_AUTORIZADO`, `RIEGO_DENEGADO`, `BLOQUEO`, `ACTIVACION`, `CLAVE_REVOCADA`, `ALERTA_CLIMA`, `FIN_ALERTA_CLIMA`, `MENSAJE_INCORRECTO` (mal escrito), `MENSAJE_NO_COMPRENSIBLE` (no se descifra), `MENSAJE_SIN_CIFRAR`, `CLAVE_ALTERADA`, `CLAVE_RESTAURADA`, `COMUNICACION_RESTABLECIDA`, `ERROR_MODULO` (aviso de error de otro módulo).

**IP.** Se guarda siempre que se puede: la del socket del Monitor, la de quien llama a la API (o `X-Forwarded-For` detrás del proxy de Railway) y, en Kafka, la que manda cada módulo en la cabecera `ip` del mensaje (Engine y FO la ponen al producir).

## 10. Release 2: Front (Node.js) y despliegue local

Módulo `WM_Front`: servidor Node.js sin librerías externas (`server.js`) que sirve la página `public/index.html`. La página pide **todo** a API_Central cada 2 s: estaciones (estado y color, ubicación, provincia, caudal, volumen, operario, si está autenticada con token o con la clave revocada, alerta de clima), riegos, operarios, alertas y errores, actividad y auditoría. Si API_Central no responde muestra `Imposible conectar con API_Central` y sigue reintentando. Se puede abrir en varios navegadores a la vez.

| Variable | Para qué |
|---|---|
| `API_CENTRAL` | Dirección de API_Central que usará el navegador (ej. `http://localhost:8081`) |
| `PORT` | Puerto del Front (por defecto 3000) |

**Release 2 en local con docker compose** (perfil `release2`):
1. Copia `.env.ejemplo` a `.env` y pon `KEYSTORE_PASS`, `REGISTRY_CLAVE` y `REGISTRY_URL=https://registry:8443`. El `.env` no se sube a GitHub.
2. Crea el certificado en `certs/wm.p12` con el comando `keytool` del `.env.ejemplo` (con la misma contraseña). La carpeta `certs/` tampoco se sube.
3. `docker compose --profile release2 up -d --build` (kafka, central, registry, api y front)
4. Front en `http://localhost:3000`, API_Central en `http://localhost:8081`, panel de la CENTRAL en `http://localhost:8080`, Registry en `https://localhost:8443`.

Sin `.env` la central arranca como en la Release 1 (sin TLS ni token).

## 11. Release 2: WM_W, Monitor y Engine

### WM_W (oficina del clima)
Cada 4 s lee `clima.txt`, consulta OpenWeather (*Current weather data*, `units=metric`) y avisa a API_Central **solo cuando cambia** el estado de una WS:

| Situación | Petición a API_Central |
|---|---|
| Temperatura < 0 ºC (`helada`) o lluvia: `Rain`, `Drizzle`, `Thunderstorm` (`lluvia`) | `PUT /api/estaciones/<id_ws>/clima?motivo=<motivo>` |
| Vuelve el buen tiempo | `DELETE /api/estaciones/<id_ws>/clima` |
| OpenWeather no responde | `POST /api/alertas?origen=WM_W&texto=Imposible acceder al clima. Conexión con OpenWeather no disponible (<ciudad>)` (una vez, no cada 4 s). Se mantiene el último estado conocido |

- `clima.txt`: una línea `WS-01#Alicante,ES` por estación. Se relee en cada consulta: se puede editar a mano sin reiniciar.
- Una consulta por **ciudad distinta** aunque la compartan varias WS. El plan gratis da 60 llamadas/min: como mucho 4 ciudades distintas.
- Menú: `1)` cambiar la ciudad de una WS (escribe en `clima.txt`), `2)` simular mal tiempo en una WS, `3)` quitar la simulación, `4)` ver estado.

| Variable | Para qué |
|---|---|
| `API_CENTRAL` | API_Central (en el `.env`: `API_CENTRAL_CLIMA`; por defecto `http://api:8081`) |
| `OPENWEATHER_API_KEY` | API key de OpenWeather (solo en el `.env`) |
| `FICHERO_CLIMA` | Fichero de ciudades (en docker `WM_W/datos/clima.txt`, montado como volumen) |

Lanzar: `docker compose run --rm --no-deps clima`

### Monitor (WM_WS_M)
Menú (`./estacion.sh menu WS-05 monitor`): `1)` alta en WM_Registry (`POST /registro` por HTTPS con `X-API-Key`; devuelve el token), `2)` baja, `3)` autenticarse en la CENTRAL (tras revocar la clave), `4)` ver estado, `5)` salir del menú.

Al conectar con la CENTRAL usa la mejor credencial que tenga:
1. Clave guardada → `RECONECTAR#<id_ws>#<prueba>`.
2. Token → `AUTENTICAR#<id_ws>#<token>#<ubicacion>#<provincia>` → recibe la clave AES.
3. Nada → `REGISTRO` de la Release 1; si la CENTRAL contesta `USA_AUTENTICAR`, espera a que se use la opción 1.

- **TLS:** el socket con la CENTRAL y el HTTPS con el Registry solo confían en `certs/wm.crt`, la parte **pública** del certificado. La WS nunca tiene la clave privada.
- **Revocación:** si `VIDA` responde `CLAVE_REVOCADA`, avisa, borra la clave y el Engine deja de usarla. Con la opción 3 recibe una nueva.
- El token y la clave se guardan en el volumen `wm-credenciales`: sobreviven a un reinicio del Monitor.
- Si no llega a la CENTRAL muestra `Imposible conectar con WM_Central` y reintenta cada 5 s.

| Variable | Para qué |
|---|---|
| `REGISTRY_URL` | Dirección del Registry (local `https://registry:8443`) |
| `REGISTRY_CLAVE` | Clave de la cabecera `X-API-Key` (solo en el `.env`) |
| `CERT_FILE` | `/certs/wm.crt`. Si no existe, todo va sin TLS (Release 1) |

Mensajes nuevos Monitor → Engine:

| Mensaje | Respuesta | Cuándo |
|---|---|---|
| `ID#<id_ws>#<ubicacion>#<provincia>#<clave>` | — | Al conectar el Engine (clave vacía si no hay) |
| `CLAVE#<id_ws>#<clave>` | `OK#<id_ws>` | Cuando la clave cambia (vacía = revocada) |

### Engine (WM_WS_E)
- Con clave, **todos** sus mensajes a Kafka van cifrados con AES-256-GCM: `<id_ws>#<base64>` (la misma clase `Cifrado` que la CENTRAL).
- Descifra las órdenes de `wm.ordenes.<PROVINCIA>`. Si no puede, o le llega una orden en claro teniendo clave, muestra `Mensajes con WM_Central no comprensibles` y la descarta.
- Muestra `CLIMA#<id_ws>#ON#<motivo>` y `CLIMA#<id_ws>#OFF`.
- Engine y FO ponen en cada mensaje de Kafka la cabecera `ip` con la IP del ordenador (`IP_HOST`, la calculan `estacion.sh` y `operario.sh`) para la auditoría.

### Despliegue mixto (laboratorio)
Nube (Railway): CENTRAL, API_Central, BD, Kafka, Registry y Front. En el PC del laboratorio, solo estaciones, FO y WM_W:
1. `.env` con `CENTRAL`, `KAFKA` y `REGISTRY_URL` (proxies TCP de Railway), `REGISTRY_CLAVE`, `API_CENTRAL_CLIMA` (dominio del servicio `api`) y `OPENWEATHER_API_KEY`.
2. `certs/wm.crt` = la parte pública del certificado desplegado en Railway.
3. `docker compose --profile interactivo build`
4. `./estacion.sh WS-01` → `./estacion.sh menu WS-01 monitor` (opción 1) · `./operario.sh FO-01` · `docker compose run --rm --no-deps clima`
5. Si no conecta, comprobar que la red deja pasar los puertos de los proxies: `timeout 5 bash -c '</dev/tcp/<host>/<puerto>' && echo OK`