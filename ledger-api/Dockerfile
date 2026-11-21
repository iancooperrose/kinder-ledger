# syntax=docker/dockerfile:1
# ledger-api runtime image. The jar is built on the host first: ops/build-images.sh (or the release workflow).
FROM eclipse-temurin:25-jre
ENV TZ=America/New_York
# curl is for the health check only.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 app \
 && useradd --system --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin app
COPY build/libs/ledger-api.jar /app/app.jar
USER 10001:10001
WORKDIR /home/app
EXPOSE 8081
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=30 \
  CMD curl -fsS http://localhost:8081/actuator/health/readiness || exit 1
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","/app/app.jar"]
