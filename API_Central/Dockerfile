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
COPY --from=build /build/target/API_Central-1.0-SNAPSHOT.jar /app/app.jar

# configuracion por variables de entorno (en railway se ponen en Variables):
#   CENTRAL_URL: direccion interna de la central (en railway: http://wmcentral.railway.internal:8080)
#   PORT:        puerto de la api (railway lo pone solo; si no hay, 8081)
EXPOSE 8081

# exec para que java reciba el ctrl+c y cierre bien
CMD ["sh", "-c", "exec java -jar /app/app.jar"]
