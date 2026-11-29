# Lo usan estacion.sh, operario.sh y central.sh: lee las direcciones del fichero .env
# (si existe) para no tener que escribirlas a mano en cada export.
# Lo que ya venga puesto en la linea de comandos manda sobre el .env:
#   KAFKA=localhost:9092 ./operario.sh FO-01   -> usa ese Kafka aunque el .env diga otro
cargar_env() {
    [ -f .env ] || return 0
    local CLAVE VALOR
    while IFS='=' read -r CLAVE VALOR || [ -n "$CLAVE" ]; do
        case "$CLAVE" in ''|\#*) continue ;; esac   # lineas vacias y comentarios
        VALOR="${VALOR%$'\r'}"                       # por si el .env se edito en Windows
        [ -z "${!CLAVE}" ] && export "$CLAVE=$VALOR"
    done < .env
}
cargar_env