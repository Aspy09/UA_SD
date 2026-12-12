#!/usr/bin/env bash
# Lanza estaciones de riego (Monitor + Engine de cada una) con docker.
# La ubicacion y la region de cada estacion se cogen de WM_WS/estaciones.txt
# (una por linea: ID#ubicacion#region), asi solo hace falta escribir el ID.
#
# Uso:
#   ./estacion.sh WS-05            -> una estacion, y se abre su menu en esta terminal
#   ./estacion.sh WS-40 "Parque Nuevo" MADRID -> una estacion nueva: se apunta en el fichero y se abre su menu
#   ./estacion.sh todas            -> todas las del fichero, en segundo plano
#   ./estacion.sh todas 10         -> solo las 10 primeras
#   ./estacion.sh menu WS-05       -> abrir el menu de una que esta en segundo plano
#                                     (opcion 5 del menu para salir, la estacion sigue funcionando)
#   ./estacion.sh menu WS-05 monitor -> menu del monitor: alta/baja en el registry y autenticarse
#   ./estacion.sh parar            -> apagar todas
#   ./estacion.sh estado           -> ver que monitores y engines estan en marcha
#
# Para probar la resiliencia (tumbar una pieza y volver a levantarla):
#   ./estacion.sh kill WS-05 engine   -> la mata en seco, como un crash (vale igual con monitor)
#   ./estacion.sh stop WS-05 engine   -> la para bien: el programa se despide antes de cerrar
#   ./estacion.sh levantar WS-05      -> vuelve a arrancar SOLO lo que le falte a esa estacion
#
# Por defecto usa la Central y el Kafka del docker compose local. Para usar otros (ej. Railway)
# ponlos en el fichero .env (mira .env.ejemplo) o en la linea de comandos:
#   CENTRAL=host:puerto KAFKA=host:puerto ./estacion.sh todas

cd "$(dirname "$0")" || exit 1          # docker compose se ejecuta en la raiz del repo
. ./cargar_env.sh                       # CENTRAL y KAFKA del .env, si hay
# ip de este ordenador: la central la apunta en la auditoria (la del contenedor no sirve)
export IP_HOST="${IP_HOST:-$(hostname -I 2>/dev/null | cut -d' ' -f1)}"

# si solo se ha puesto una de las dos direcciones, seguro que falta la otra: no lanzo nada
# (pasaba que los monitores iban a railway y los engines al kafka local y los riegos no llegaban)
if [ -n "$CENTRAL" ] && [ -z "$KAFKA" ]; then echo "Falta export KAFKA=... (has puesto CENTRAL pero no KAFKA)"; exit 1; fi
if [ -z "$CENTRAL" ] && [ -n "$KAFKA" ]; then echo "Falta export CENTRAL=... (has puesto KAFKA pero no CENTRAL)"; exit 1; fi
CENTRAL="${CENTRAL:-central:9000}"
KAFKA="${KAFKA:-kafka:19092}"
case "$1" in parar|kill|stop|estado) ;; *) echo "Usando CENTRAL=$CENTRAL  KAFKA=$KAFKA" ;; esac
FICHERO="WM_WS/estaciones.txt"

# nombre de los contenedores: WS-05 -> mon-ws-05 y eng-ws-05 (igual para todas)
nombre() { echo "$1" | tr 'A-Z' 'a-z'; }

# ubicacion y region de una estacion segun el fichero
ubicacion() { grep -m1 "^$1#" "$FICHERO" | cut -d'#' -f2; }
region() { grep -m1 "^$1#" "$FICHERO" | cut -d'#' -f3; }

# si la estacion ya esta en marcha (su monitor existe) y si su engine esta en marcha
en_marcha() { [ -n "$(docker ps -q --filter "name=^mon-$(nombre "$1")$")" ]; }
engine_en_marcha() { [ -n "$(docker ps -q --filter "name=^eng-$(nombre "$1")$")" ]; }

# con --rm docker borra el contenedor al pararse, pero tarda un poco: hasta que no lo borra
# no se puede crear otro con el mismo nombre. Espera hasta 10 s
esperar_borrado() {
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        [ -z "$(docker ps -aq --filter "name=^$1$")" ] && return 0
        sleep 1
    done
    docker rm -f "$1" > /dev/null 2>&1   # si sigue ahi, se quita a mano
}

# --progress quiet: que no salgan los mensajes de "Container ... Creating/Created"
dc() { docker compose --progress quiet "$@"; }

# arranca el monitor de una estacion en segundo plano (id, ubicacion, region)
lanzar_monitor() {
    dc run -d --rm --no-deps --name "mon-$(nombre "$1")" -e JAVA_TOOL_OPTIONS=-Xmx32m \
        monitor 8001 "$CENTRAL" "$1" "$2" "$3" < /dev/null > /dev/null
}

# arranca el engine de una estacion en segundo plano, conectado a su monitor
lanzar_engine() {
    # volumen wm-riegos: el engine apunta ahi el riego en marcha, si se cae lo recupera al volver
    dc run -d --rm --no-deps --name "eng-$(nombre "$1")" -e JAVA_TOOL_OPTIONS=-Xmx64m -v wm-riegos:/app/datos \
        engine "$KAFKA" "mon-$(nombre "$1"):8001" < /dev/null > /dev/null
}

# escribir una linea en el teclado del engine (o del monitor con $3=mon): se mete directamente en la entrada de java (proceso 1)
escribir() { printf '%s\n' "$2" | docker exec -i "${3:-eng}-$(nombre "$1")" sh -c 'cat > /proc/1/fd/0'; }

# usar el menu del engine de una estacion que ya esta en marcha
# (sin docker attach: al desconectarse docker le cierra la entrada al engine y la siguiente vez el menu ya no va)
abrir_menu() {
    P="${2:-eng}"   # eng = menu del engine, mon = menu del monitor
    echo "Menu de $1 (opcion 5 para salir, la estacion sigue funcionando)"
    FIN=""
    trap 'FIN=1' USR1

    # lo que escribe el engine sale por pantalla; cuando dice que se sale del menu, se avisa al script
    docker logs -f --tail 0 "$P-$(nombre "$1")" 2>&1 | tee /dev/tty | { grep -q "Has salido del menu" && kill -USR1 $$; } &
    sleep 1
    escribir "$1" "" "$P"   # Enter para que muestre el menu

    # lo que escribes tu le llega al engine
    while [ -z "$FIN" ] && [ -n "$(docker ps -q --filter "name=^$P-$(nombre "$1")$")" ]; do
        if IFS= read -r -t 1 LINEA; then escribir "$1" "$LINEA" "$P"; fi
    done
    # parar el docker logs de esta estacion
    pkill -f "docker logs -f --tail 0 $P-$(nombre "$1")" 2>/dev/null
    trap - USR1
    echo
}

case "$1" in

    # ---------- todas las del fichero en segundo plano ----------
    todas)
        head -n "${2:-1000}" "$FICHERO" | while IFS='#' read -r ID UBI REG; do
            [ -z "$ID" ] && continue
            if en_marcha "$ID"; then
                # el monitor sigue: si se ha caido su engine se vuelve a arrancar
                if engine_en_marcha "$ID"; then
                    echo "$ID ya estaba en marcha"
                else
                    lanzar_engine "$ID"
                    echo "$ID: engine arrancado otra vez"
                fi
                continue
            fi
            docker rm -f "eng-$(nombre "$ID")" > /dev/null 2>&1   # por si quedo un engine sin su monitor
            # si el monitor no arranca (por ejemplo docker aun esta borrando el anterior) lo intento otra vez
            if ! lanzar_monitor "$ID" "$UBI" "$REG"; then
                sleep 2
                lanzar_monitor "$ID" "$UBI" "$REG" || { echo "$ID: no se ha podido arrancar el monitor"; continue; }
            fi
            lanzar_engine "$ID"
            echo "$ID ($UBI, region $REG) en marcha"
        done
        echo "Listo. Menu de una: ./estacion.sh menu WS-05   Apagarlas: ./estacion.sh parar"
        ;;

    # ---------- engancharse al menu de una que ya esta en marcha ----------
    menu)
        [ -z "$2" ] && { echo "Uso: ./estacion.sh menu WS-05 [monitor]"; exit 1; }
        en_marcha "$2" || { echo "$2 no esta en marcha. Lanzala con: ./estacion.sh todas  (o ./estacion.sh $2)"; exit 1; }
        # menu del monitor: alta/baja en el registry y autenticarse en la central
        if [ "$3" = "monitor" ]; then
            abrir_menu "$2" mon
            exit 0
        fi
        # si su engine se ha caido, volver a arrancarlo antes de abrir el menu
        if ! engine_en_marcha "$2"; then
            lanzar_engine "$2"
            echo "El engine de $2 no estaba, lo arranco otra vez"
            sleep 3
        fi
        abrir_menu "$2"
        ;;

    # ---------- tumbar una pieza de una estacion (para probar la resiliencia) ----------
    # kill = docker kill: SIGKILL, el programa muere en seco sin despedirse (simula un crash)
    # stop = docker stop: SIGTERM, el programa se cierra bien (si en 10 s no lo hace, SIGKILL)
    kill|stop)
        [ -z "$2" ] || [ -z "$3" ] && { echo "Uso: ./estacion.sh $1 WS-05 monitor|engine"; exit 1; }
        case "$3" in
            monitor) C="mon-$(nombre "$2")" ;;
            engine)  C="eng-$(nombre "$2")" ;;
            *) echo "Pieza no valida: $3 (monitor o engine)"; exit 1 ;;
        esac
        [ -z "$(docker ps -q --filter "name=^$C$")" ] && { echo "$C no esta en marcha"; exit 1; }
        docker "$1" "$C" > /dev/null && echo "$C: docker $1 hecho. Para levantarlo: ./estacion.sh levantar $2"
        ;;

    # ---------- volver a levantar solo lo que le falte a una estacion ----------
    # Si solo cayo el engine no se toca el monitor, y al reves: el engine busca a su monitor
    # por nombre cada pocos segundos y se reconecta solo al nuevo (minimo de modulos reiniciados)
    levantar)
        [ -z "$2" ] && { echo "Uso: ./estacion.sh levantar WS-05"; exit 1; }
        UBI=$(ubicacion "$2")
        REG=$(region "$2")
        [ -z "$UBI" ] && { echo "$2 no esta en $FICHERO"; exit 1; }
        if en_marcha "$2" && engine_en_marcha "$2"; then
            echo "$2 ya tenia monitor y engine en marcha"
            exit 0
        fi
        if ! en_marcha "$2"; then
            esperar_borrado "mon-$(nombre "$2")"
            lanzar_monitor "$2" "$UBI" "$REG" || { echo "No se ha podido arrancar el monitor de $2"; exit 1; }
            echo "$2: monitor levantado"
        fi
        if ! engine_en_marcha "$2"; then
            esperar_borrado "eng-$(nombre "$2")"
            lanzar_engine "$2" || { echo "No se ha podido arrancar el engine de $2"; exit 1; }
            echo "$2: engine levantado"
        fi
        ;;

    # ---------- que piezas de cada estacion estan en marcha ----------
    estado)
        EN_MARCHA=$(docker ps --format '{{.Names}}')   # una sola consulta a docker para todas
        printf "%-7s %-8s %-8s\n" "WS" "MONITOR" "ENGINE"
        while IFS='#' read -r ID UBI REG; do
            [ -z "$ID" ] && continue
            M=caido
            E=caido
            echo "$EN_MARCHA" | grep -qx "mon-$(nombre "$ID")" && M=OK
            echo "$EN_MARCHA" | grep -qx "eng-$(nombre "$ID")" && E=OK
            [ "$M$E" = "caidocaido" ] && continue   # las que no se han lanzado no salen
            printf "%-7s %-8s %-8s\n" "$ID" "$M" "$E"
        done < "$FICHERO"
        ;;

    # ---------- apagar todas ----------
    parar)
        docker rm -f $(docker ps -aq --filter name=mon-ws --filter name=eng-ws) > /dev/null 2>&1
        # esperar a que docker termine de borrarlos, si no al volver a lanzarlas chocan los nombres
        while [ -n "$(docker ps -aq --filter name=mon-ws --filter name=eng-ws)" ]; do sleep 1; done
        echo "Estaciones apagadas"
        ;;

    # ---------- una estacion con su menu en esta terminal ----------
    "")
        echo "Uso: ./estacion.sh WS-05 | todas [n] | menu WS-05 [monitor] | parar | estado | kill|stop WS-05 monitor|engine | levantar WS-05"
        exit 1
        ;;
    *)
        ID="$1"
        UBI="${2:-$(ubicacion "$ID")}"   # la ubicacion del fichero (o la que se escriba despues del id)
        REG="${3:-$(region "$ID")}"      # la region del fichero (o la que se escriba despues)
        REG=$(echo "${REG:-ALICANTE}" | tr 'a-z' 'A-Z')   # si no se dice ninguna, ALICANTE como el monitor
        [ -z "$UBI" ] && { echo "$ID no esta en $FICHERO (escribe tambien su ubicacion: ./estacion.sh $ID \"Parque...\")"; exit 1; }

        case "$REG" in
            ALICANTE|VALENCIA|MADRID|BARCELONA|SEVILLA) ;;
            *) echo "Provincia no valida: $REG (ALICANTE, VALENCIA, MADRID, BARCELONA o SEVILLA)"; exit 1 ;;
        esac

        # si ya esta en marcha (por ejemplo con "todas") no se lanza otra vez, se abre su menu
        if en_marcha "$ID"; then
            echo "$ID ya esta en marcha. Para usar su menu: ./estacion.sh menu $ID"
            exit 1
        fi
        docker rm -f "eng-$(nombre "$ID")" > /dev/null 2>&1   # por si quedo un engine sin su monitor
        lanzar_monitor "$ID" "$UBI" "$REG" || { echo "No se ha podido arrancar el monitor de $ID"; exit 1; }
        # estacion nueva: apuntarla en el fichero para que tambien salga en "todas"
        if ! grep -q "^$ID#" "$FICHERO"; then
            echo "$ID#$UBI#$REG" >> "$FICHERO"
            echo "$ID apuntada en $FICHERO"
        fi
        lanzar_engine "$ID"
        echo "$ID ($UBI, region $REG) en marcha (para apagarla: ./estacion.sh parar)"
        sleep 3   # que el engine arranque antes de abrir su menu
        abrir_menu "$ID"
        ;;
esac