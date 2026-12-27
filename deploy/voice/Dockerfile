# Голос OMNIX для колонки. Отдельно от сервера: упавший или тяжёлый синтез не мешает ответам.
FROM python:3.12-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2
WORKDIR /app
COPY requirements.txt voice.py ./
RUN pip install --no-cache-dir --only-binary :all: --require-hashes -r requirements.txt \
    && useradd --system --uid 10002 --create-home voice \
    && install -d -o voice /voice
USER 10002:10002
ENV PYTHONUNBUFFERED=1
VOLUME /voice
EXPOSE 8091
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=5 \
    CMD ["python", "-c", "import urllib.request as u; u.urlopen('http://127.0.0.1:8091/health', timeout=2)"]
CMD ["python", "voice.py"]
