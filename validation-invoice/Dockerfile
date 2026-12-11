# ----- Build Stage -----
FROM maven:3.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace

COPY pom.xml .
COPY invoice-service/pom.xml invoice-service/
COPY validation-invoice/pom.xml validation-invoice/
COPY approval-service/pom.xml approval-service/
COPY payment-service/pom.xml payment-service/

RUN mvn -pl validation-invoice -am dependency:go-offline -B

COPY invoice-service invoice-service
COPY validation-invoice validation-invoice
COPY approval-service approval-service
COPY payment-service payment-service

RUN mvn -pl validation-invoice -am package -DskipTests -B

# ----- Runtime Stage (OpenShift & K8s Non-Root Ready) -----
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -g 1001 -S app && adduser -u 1001 -S app -G app
COPY --from=build --chown=1001:0 /workspace/validation-invoice/target/*.jar app.jar
RUN chmod -R g=u /app

USER 1001
EXPOSE 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]