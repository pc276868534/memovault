#!/bin/bash
set -e
cd /app

CERT_CN="${CERT_CN:-127.0.0.1}"
CERT_SANS="${CERT_SANS:-IP:127.0.0.1,DNS:localhost}"

# 证书：复用卷中 CN 匹配的证书，否则重签
mkdir -p /app/certs
CERT_NEED=1
if [ -f /app/certs/cert.pem ] && [ -f /app/certs/key.pem ]; then
  CN=$(openssl x509 -noout -subject -in /app/certs/cert.pem 2>/dev/null | sed -n 's/.*CN *= *//p')
  if [ "$CN" = "$CERT_CN" ]; then
    CERT_NEED=0
    echo "== 复用已有证书 CN=$CN =="
  fi
fi
if [ "$CERT_NEED" = "1" ]; then
  echo "== 生成自签证书 CN=$CERT_CN =="
  openssl req -x509 -newkey rsa:2048 -nodes \
    -keyout /app/certs/key.pem -out /app/certs/cert.pem -days 3650 \
    -subj "/CN=$CERT_CN" -addext "subjectAltName=$CERT_SANS" 2>/dev/null
fi
cp /app/certs/cert.pem /app/cert.pem
cp /app/certs/key.pem /app/key.pem

echo "== 启动 svcmgr：80 (HTTP) + 8090 (HTTPS) =="
SVCMGR_PORT=80 SVCMGR_HTTP=1 python server.py &
SVCMGR_PORT=8090 python server.py &
wait
