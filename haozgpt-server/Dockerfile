# syntax=docker/dockerfile:1

FROM maven:3.9.9-eclipse-temurin-21-alpine AS build

WORKDIR /workspace
COPY haozgpt-server ./haozgpt-server
COPY db ./db

WORKDIR /workspace/haozgpt-server
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw --batch-mode --settings .mvn/docker-settings.xml \
    -pl haozgpt-boot -am -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-alpine

RUN apk add --no-cache curl \
    && addgroup -S haozgpt \
    && adduser -S -G haozgpt haozgpt

WORKDIR /app
COPY --from=build \
    /workspace/haozgpt-server/haozgpt-boot/target/haozgpt-boot-*.jar \
    /app/haozgpt.jar

USER haozgpt
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/haozgpt.jar"]
