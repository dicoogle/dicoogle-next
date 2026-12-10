FROM eclipse-temurin:21-jre

# Python + Tesseract for the OCR pixel de-identification plugin (dicoogle-next-deid-ocr).
# The Python packages live in their own virtual environment; the server scripts are bundled in
# the plugin jar and extracted to APP_DEID_OCR_WORK_DIR on start.
RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 python3-venv tesseract-ocr \
    && rm -rf /var/lib/apt/lists/*
COPY plugins/dicoogle-next-deid-ocr/src/main/python/requirements.txt /opt/deid-ocr/requirements.txt
RUN python3 -m venv /opt/deid-ocr/venv \
    && /opt/deid-ocr/venv/bin/pip install --no-cache-dir -r /opt/deid-ocr/requirements.txt
ENV APP_DEID_OCR_PYTHON=/opt/deid-ocr/venv/bin/python

WORKDIR /app
COPY dicoogle-next/target/dicoogle-next-*-exec.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
