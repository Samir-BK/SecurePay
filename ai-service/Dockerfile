# Model artifacts and credentials are mounted at runtime, never baked into the image.
FROM python:3.12.16-slim-trixie@sha256:d348349087e79cfc52b4a3eda389c62ff9cee8f71f01cafb9e0f4e3e7eb70c14 AS dependencies
ENV PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_NO_CACHE_DIR=1
WORKDIR /build
COPY requirements.txt .
RUN python -m venv /opt/venv && /opt/venv/bin/pip install --only-binary=:all: -r requirements.txt && /opt/venv/bin/pip check

FROM python:3.12.16-slim-trixie@sha256:d348349087e79cfc52b4a3eda389c62ff9cee8f71f01cafb9e0f4e3e7eb70c14 AS runtime
ENV PATH=/opt/venv/bin:$PATH PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 \
    LANG=C.UTF-8 LC_ALL=C.UTF-8 \
    OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 MKL_NUM_THREADS=1
RUN apt-get update && apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/*
RUN groupadd --gid 10001 fraud && useradd --uid 10001 --gid fraud --no-create-home --shell /usr/sbin/nologin fraud
WORKDIR /srv/fraud
COPY --from=dependencies /opt/venv /opt/venv
# Installation belongs to the build stage; runtime only loads the pinned model and wheels.
RUN /opt/venv/bin/python -m pip uninstall --yes pip && /usr/local/bin/python -m pip uninstall --yes pip
COPY logging.json ./logging.json
COPY app ./app
COPY securepay_fraud ./securepay_fraud
USER 10001:10001
EXPOSE 8000
STOPSIGNAL SIGTERM
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=6 \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/ready', timeout=3).close()"]
ENTRYPOINT ["python", "-m", "app.container_entrypoint"]
CMD ["uvicorn", "securepay_fraud.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--log-config", "/srv/fraud/logging.json", "--no-access-log", "--timeout-graceful-shutdown", "40"]
