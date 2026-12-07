FROM ubuntu:24.04

ENV DEBIAN_FRONTEND=noninteractive
WORKDIR /opt/fasih

RUN apt-get update && apt-get install -y --no-install-recommends \
    bash \
    build-essential \
    cmake \
    git \
    python3 \
    python3-pip \
    python3-venv \
    libsndfile1 \
    libopus0 \
    && rm -rf /var/lib/apt/lists/*

COPY archive/server/requirements.txt /tmp/requirements.txt
RUN pip3 install --no-cache-dir --break-system-packages -r /tmp/requirements.txt

COPY native/fasih-engine /opt/fasih/native/fasih-engine
COPY archive/server /opt/fasih/archive/server

# Build RHVoice + Fasih engine once inside the image
RUN cd /opt/fasih/native/fasih-engine && bash unit/build_engine.sh

ENV PYTHONPATH=/opt/fasih/archive/server
ENV WORKERS=2
EXPOSE 8080

CMD ["python3", "-m", "fasih_pipeline.api_server", "--host", "0.0.0.0", "--port", "8080", "--workspace", "/data/jobs"]
