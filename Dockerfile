# Multi-stage Dockerfile for Sergeli TIM Analytics
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline
COPY src ./src
RUN mvn clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
VOLUME /app/data
VOLUME /app/uploads
COPY --from=build /app/target/sergeli-tim-analytics-1.0.0.jar app.jar
EXPOSE 8090
ENV PORT=8090
ENTRYPOINT ["java", "-jar", "app.jar"]
