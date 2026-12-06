FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
RUN useradd --create-home tracker
COPY alembic.ini .
COPY migrations migrations
COPY tracker_api tracker_api
USER tracker
CMD ["uvicorn", "tracker_api.main:create_app", "--factory", "--host", "0.0.0.0", "--port", "8000"]
