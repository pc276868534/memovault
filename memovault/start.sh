#!/bin/bash
set -e
cd /app

MYSQL_HOST="${MYSQL_HOST:-mysql}"
CERT_CN="${CERT_CN:-127.0.0.1}"
CERT_SANS="${CERT_SANS:-IP:127.0.0.1,DNS:localhost}"

# 等待 MySQL 就绪（最多 120 秒）
echo "== 等待 MySQL ($MYSQL_HOST:3306) 就绪 =="
for i in $(seq 1 60); do
  if mysqladmin ping -h "$MYSQL_HOST" -u"${MYSQL_USER:-memovault}" -p"${MYSQL_PASSWORD:-changeme}" --silent 2>/dev/null; then
    echo "== MySQL 已就绪 =="
    break
  fi
  sleep 2
done

# 证书：优先复用卷中已签发且 CN 匹配的证书（固定 IP 下不重复重签）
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

echo "== 启动 MemoVault (8443) =="
exec python app.py
