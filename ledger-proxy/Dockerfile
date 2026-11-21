# syntax=docker/dockerfile:1
# HTTPS proxy: Caddy with the Cloudflare DNS plugin, running as non-root on 8443.
# Both stages are pinned to the same 2.x minor.
FROM --platform=$BUILDPLATFORM caddy:2.11-builder AS build
ARG TARGETOS TARGETARCH
RUN GOOS=$TARGETOS GOARCH=$TARGETARCH xcaddy build --with github.com/caddy-dns/cloudflare --output /out/caddy

FROM caddy:2.11
RUN apk add --no-cache openssl \
 && addgroup -S -g 10001 app && adduser -S -D -H -u 10001 -G app app \
 && mkdir -p /config/caddy /data/caddy && chown -R 10001:10001 /config /data
COPY --from=build /out/caddy /usr/bin/caddy
COPY Caddyfile tls-local.caddy tls-cloudflare.caddy /etc/caddy/
COPY --chmod=755 export-ca.sh /usr/local/bin/export-ca
ENV TLS_MODE=local
USER 10001:10001
EXPOSE 8443
