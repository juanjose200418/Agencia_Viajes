FROM docker.io/library/eclipse-temurin:21-jre-alpine

ENV SERVICE_PORT=8080

COPY build/libs/agencia-0.0.1-SNAPSHOT.jar /app.jar

EXPOSE $SERVICE_PORT

CMD java -Xmx2048m -Djava.security.egd=file:/dev/urandom -jar /app.jar
