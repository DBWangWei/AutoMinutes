FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 AUTOMINUTES_DATA_DIR=/data
WORKDIR /app
COPY server/ /app/
RUN pip install --no-cache-dir . && useradd --uid 10001 --create-home autominutes && mkdir /data && chown autominutes:autominutes /data
USER autominutes
VOLUME /data
EXPOSE 8765
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8765/health',timeout=3)"
ENTRYPOINT ["python", "-m", "autominutes"]
CMD ["--http", "--host", "0.0.0.0", "--receive-only", "--no-qr"]
