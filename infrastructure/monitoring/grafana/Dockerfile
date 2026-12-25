FROM grafana/grafana:13.3.4@sha256:c6919b5b2ffb5faddc76c9080460a7048ae24b88978458248756841e510121b5
USER root
# Only Prometheus is supported here; remove unused cloud/SQL/tracing backends, not scan evidence.
RUN apk upgrade --no-cache && find /usr/share/grafana/data/plugins-bundled -mindepth 1 -maxdepth 1 ! -name prometheus -exec rm -rf {} +
USER 472:472
HEALTHCHECK --interval=15s --timeout=5s --retries=5 CMD wget -q -O /dev/null http://127.0.0.1:3000/api/health || exit 1
