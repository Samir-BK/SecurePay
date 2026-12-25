# Upstream 3.13.7 binaries carry fixable HIGH Go advisories. Rebuild the same release with a
# patched toolchain and modules. Remove this build once an upstream image passes the gate.
FROM --platform=$BUILDPLATFORM golang:1.27.5-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS build
ARG TARGETOS
ARG TARGETARCH
RUN apk add --no-cache git
WORKDIR /src
RUN git init -q . \
    && git fetch -q --depth 1 https://github.com/prometheus/prometheus.git 8d4afb1da02452495817b84b30206c3ef13415e2 \
    && git checkout -q FETCH_HEAD
RUN go get golang.org/x/net@v0.64.0 github.com/go-openapi/swag/yamlutils@v0.27.1
# The web UI is deliberately not embedded: Prometheus stays internal and only Grafana queries it.
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -buildvcs=false -trimpath -tags netgo \
    -ldflags "-s -w -X github.com/prometheus/common/version.Version=3.13.7 -X github.com/prometheus/common/version.Revision=8d4afb1da02452495817b84b30206c3ef13415e2" \
    -o /out/bin/ ./cmd/prometheus ./cmd/promtool
RUN mkdir /out/data

FROM gcr.io/distroless/static-debian13:nonroot@sha256:8ce6dd87e9823c5b48dcfb2c8604714ccb351ce59607327bcc4957448da279b5
COPY --from=build /out/bin/ /bin/
COPY --from=build --chown=65534:65534 /out/data /prometheus
USER 65534:65534
ENTRYPOINT ["/bin/prometheus"]
