# syntax=docker/dockerfile:1
# ledger-api (plan Phase 9). Build from the repo root: docker build -f ledger-api/Dockerfile .

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# Tests run in ./gradlew check, not here.
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon -q :ledger-api:bootJar \
 && cp "$(ls ledger-api/build/libs/*.jar | grep -v -- '-plain.jar')" /app.jar

FROM eclipse-temurin:25-jre
ENV TZ=America/New_York
# curl is for the health check only.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10001 --create-home --shell /usr/sbin/nologin app
COPY --from=build /app.jar /app/app.jar
USER app
WORKDIR /home/app
EXPOSE 8081
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=30 \
  CMD curl -fsS http://localhost:8081/actuator/health/readiness || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
