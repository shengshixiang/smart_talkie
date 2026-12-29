FROM --platform=$BUILDPLATFORM golang:1.26.12-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN go mod download
COPY . .
ARG TARGETARCH
RUN CGO_ENABLED=0 GOOS=linux GOARCH=$TARGETARCH go build -trimpath -ldflags='-s -w' -o /out/talkie-server ./cmd/talkie

FROM alpine:3.23
RUN addgroup -S -g 10001 talkie && adduser -S -D -H -u 10001 -G talkie talkie \
    && mkdir /data && chown 10001:10001 /data && chmod 700 /data
COPY --from=build /out/talkie-server /usr/local/bin/talkie-server
USER 10001:10001
WORKDIR /data
ENV TALKIE_HTTP_ADDR=0.0.0.0:8080 TALKIE_DB_PATH=/data/talkie.db TALKIE_UDP_ADDR=0.0.0.0:7882 TALKIE_TCP_ADDR=0.0.0.0:7881
EXPOSE 8080/tcp 7882/udp 7881/tcp
ENTRYPOINT ["/usr/local/bin/talkie-server"]
CMD ["serve"]
