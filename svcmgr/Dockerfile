# bookworm: glibc 2.36，兼容不支持 x86-64-v2 的老 CPU
FROM docker:cli AS dcli
FROM python:3.9-slim-bookworm

# 从 docker CLI 镜像拷贝 docker 客户端，用于管理宿主机 Docker 容器
RUN apt-get update \
    && apt-get install -y --no-install-recommends openssl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=dcli /usr/local/bin/docker /usr/local/bin/docker

WORKDIR /app
COPY . /app
EXPOSE 80 8090
CMD ["bash", "/app/start.sh"]
