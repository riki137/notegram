# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM node:24-alpine AS web
WORKDIR /web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY web ./
RUN npm run build

FROM rust:1-alpine AS server
RUN apk add --no-cache musl-dev
WORKDIR /src/server
COPY server ./
COPY --from=web /web/dist /src/web/dist
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/src/server/target \
    cargo build --release --locked && cp target/release/notessimo /notessimo && mkdir /empty

FROM scratch
LABEL org.opencontainers.image.source=https://github.com/riki137/notessimo
LABEL org.opencontainers.image.licenses=GPL-3.0-only
COPY --from=server /notessimo /notessimo
COPY --from=server --chown=1000:1000 /empty /data
USER 1000:1000
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=60s --timeout=5s --start-period=5s CMD ["/notessimo", "health"]
ENTRYPOINT ["/notessimo"]
