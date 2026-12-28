FROM python:3.11-slim
WORKDIR /app
RUN apt-get update && apt-get install -y curl && rm -rf /var/lib/apt/lists/*
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY . .
ENV PORT=5003
EXPOSE 5003
HEALTHCHECK --interval=30s --timeout=10s --start-period=30s --retries=3 \
    CMD curl -f http://localhost:5003/health || exit 1
# One worker: a single Kytte client and one event loop write all traces.
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "5003", "--workers", "1", "--log-level", "info"]
