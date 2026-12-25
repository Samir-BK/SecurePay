# The bundled Prometheus datasource binary carries fixable HIGH Go advisories. Rebuild the same
# plugin release with a patched toolchain. Remove this stage once an upstream image passes the gate.
FROM --platform=$BUILDPLATFORM golang:1.27.5-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS plugin
ARG TARGETOS
ARG TARGETARCH
RUN apk add --no-cache git
WORKDIR /src
RUN git init -q . \
    && git fetch -q --depth 1 https://github.com/grafana/grafana-prometheus-datasource.git 6448787d9fd564f5b8c7b257185d68b5a16bb846 \
    && git checkout -q FETCH_HEAD
RUN go get golang.org/x/net@v0.64.0
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH GOFIPS140=v1.26.0 go build -trimpath -ldflags "-s -w" -o /out/plugin ./pkg

FROM grafana/grafana:13.3.4@sha256:c6919b5b2ffb5faddc76c9080460a7048ae24b88978458248756841e510121b5
ARG TARGETARCH
USER root
# Only Prometheus is supported here; remove unused cloud/SQL/tracing backends, not scan evidence.
# The rebuilt binary no longer matches Grafana's signature, so the signature manifest is removed and
# compose allows exactly this one unsigned plugin ID.
RUN apk upgrade --no-cache \
    && find /usr/share/grafana/data/plugins-bundled -mindepth 1 -maxdepth 1 ! -name prometheus -exec rm -rf {} + \
    && rm /usr/share/grafana/data/plugins-bundled/prometheus/MANIFEST.txt \
          /usr/share/grafana/data/plugins-bundled/prometheus/go_plugin_build_manifest \
          /usr/share/grafana/data/plugins-bundled/prometheus/gpx_grafana-prometheus-datasource_linux_$TARGETARCH
COPY --from=plugin --chmod=0755 /out/plugin /usr/share/grafana/data/plugins-bundled/prometheus/gpx_grafana-prometheus-datasource_linux_${TARGETARCH}
USER 472:472
HEALTHCHECK --interval=15s --timeout=5s --retries=5 CMD wget -q -O /dev/null http://127.0.0.1:3000/api/health || exit 1
