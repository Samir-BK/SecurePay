# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-alpine@sha256:22edbb1021420ae6e248519d1af07577742314d67d4c60fcbb2e285b7e47fa78 AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -DskipTests package

FROM eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89 AS runtime
RUN apk upgrade --no-cache && apk add --no-cache curl && addgroup -g 10001 securepay && adduser -D -H -u 10001 -G securepay securepay
WORKDIR /app
COPY --from=build /build/target/securepay-0.0.1-SNAPSHOT.jar /app/application.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
USER 10001:10001
EXPOSE 8080
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=10s --timeout=5s --start-period=90s --retries=6 \
    CMD curl --fail --silent --show-error --max-time 3 "${HEALTHCHECK_URL:-http://127.0.0.1:8080/actuator/health}" > /dev/null || exit 1
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
