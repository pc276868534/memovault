# bookworm: glibc 2.36，兼容不支持 x86-64-v2 的老 CPU
FROM python:3.9-slim-bookworm

# mysqldump / mysql CLI（管理后台数据库导出导入需要）+ openssl（证书）
RUN apt-get update \
    && apt-get install -y --no-install-recommends default-mysql-client openssl \
    && rm -rf /var/lib/apt/lists/*

RUN pip install --no-cache-dir \
    flask pymysql cryptography pyzipper openpyxl

WORKDIR /app
COPY . /app
EXPOSE 8443
CMD ["bash", "/app/start.sh"]
