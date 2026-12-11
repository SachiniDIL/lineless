FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /workspace
COPY .mvn ./.mvn
COPY mvnw pom.xml ./
COPY src ./src

RUN ./mvnw --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre-alpine

RUN addgroup -S lineless && adduser -S lineless -G lineless

WORKDIR /app
COPY --from=build --chown=lineless:lineless /workspace/target/queue-service-*.jar /app/app.jar

USER lineless

EXPOSE 8081

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
