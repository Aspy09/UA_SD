# --- Etapa 1: compilar con Maven ---
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
# descarga librerias (se reaprovecha si el pom no cambia)
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q package -DskipTests

# --- Etapa 2: imagen final, solo con Java para ejecutar ---
FROM eclipse-temurin:17-jre
# aqui se crea registro.db. En railway se monta un volumen en /data
WORKDIR /data
COPY --from=build /build/target/WM_Registry-1.0-SNAPSHOT.jar /app/app.jar

# configuracion por variables de entorno (en railway se ponen en Variables, nunca en el codigo):
#   PORT:          puerto https (si no hay, 8443)
#   KEYSTORE_B64:  el certificado (.p12) en base64, o KEYSTORE_FILE con la ruta del .p12
#   KEYSTORE_PASS: contraseña del certificado
#   REGISTRY_CLAVE: clave que hay que mandar en la cabecera X-API-Key
#   TOKEN_HORAS:   horas que dura un token (si no hay, 24)
EXPOSE 8443

# exec para que java reciba el ctrl+c y cierre bien
CMD ["sh", "-c", "exec java -jar /app/app.jar"]
