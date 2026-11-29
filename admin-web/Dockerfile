FROM python:3.13-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY . .
RUN ADMIN_TESTING=1 python manage.py collectstatic --noinput && chmod 0555 /app/entrypoint.sh
USER 65532:65532
EXPOSE 8791
ENTRYPOINT ["/app/entrypoint.sh"]
