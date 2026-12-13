FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /workspace
COPY .mvn ./.mvn
COPY mvnw pom.xml ./
COPY src ./src

RUN ./mvnw --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache curl \
    && addgroup -S lineless && adduser -S lineless -G lineless

WORKDIR /app
COPY --from=build --chown=lineless:lineless /workspace/target/queue-service-*.jar /app/app.jar

USER lineless

EXPOSE 8081

HEALTHCHECK --interval=10s --timeout=5s --retries=10 --start-period=60s \
    CMD curl --fail --silent --show-error http://127.0.0.1:8081/actuator/health/readiness || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
