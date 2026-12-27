# MemoVault

自建加密笔记服务：Flask + MySQL 8 + 自带服务控制台，容器化部署（docker compose 三容器：`mysql` / `memovault` / `svcmgr`）。

## 组成

| 目录 | 说明 |
| --- | --- |
| `memovault/` | 主应用（Flask，8443 HTTPS，自签证书由 `start.sh` 首次启动时生成并复用） |
| `memovault/templates/` | 页面模板 `login.html` / `app.html` / `admin.html` |
| `memovault/static/` | 前端资源 `app.js` / `admin.js` / `style.css` / `sw.js` / `manifest.json` |
| `svcmgr/` | 服务控制台（aiohttp，80 HTTP + 8090 HTTPS），通过 `/var/run/docker.sock` 管理容器 |
| `mysql/` | 首次启动建库建表脚本（`init.sql` 建库建用户，`memovault.sql` 纯结构） |
| `docker-compose.yml` | 三服务编排 + 三个命名卷 |

## 部署

```bash
cp .env.example .env          # 1. 填强口令与证书 CN
vi memovault/config.json      # 2. 填 db_password / secret_key / admin_password
vi mysql/init.sql             # 3. 把两处 CHANGE_ME 改成与 .env 一致
vi svcmgr/config.json         # 4. 填 PBKDF2 口令哈希（见下）
docker compose up -d --build
```

访问：`https://<host>:8443`（笔记）、`https://<host>:8090`（控制台）。

生成 `secret_key`：

```bash
python3 -c "import secrets;print(secrets.token_hex(32))"
```

生成 `svcmgr` 口令哈希（PBKDF2-SHA256 / 100000 轮）：

```bash
python3 - <<'PY'
import hashlib, secrets, json
pw = "你的控制台口令"
salt = secrets.token_bytes(8)
h = hashlib.pbkdf2_hmac("sha256", pw.encode(), salt, 100000)
print(json.dumps({"username":"admin","algo":"pbkdf2","iterations":100000,
                  "salt":salt.hex(),"hash":h.hex()}, ensure_ascii=False, indent=2))
PY
```

## 端口与卷

- `3306` MySQL、`8443` 主应用、`8090` 控制台
- 卷：`mysql-data`（数据）、`memovault-certs` / `svcmgr-certs`（自签证书，固定 CN 时复用不重签）

## 脱敏说明

本仓库为公开仓库，相对线上部署做了以下处理：

- `docker-compose.yml` 的口令改为 `${MYSQL_ROOT_PASSWORD}` / `${MYSQL_PASSWORD}`，证书 CN/SAN 改为环境变量；健康检查用 `$$MYSQL_ROOT_PASSWORD`
- `memovault/config.json`、`svcmgr/config.json`、`mysql/init.sql` 中的口令/密钥/哈希全部替换为 `CHANGE_ME_*` 占位
- `mysql/memovault.sql` 已剥离全部 `INSERT`，仅保留建表结构，不含任何笔记与凭据数据
- 未上传：`secret.key`（应用会话密钥）、`*.bak*` 备份、`certs/`、APK 静态包

## 目录约定

`svcmgr/data/services.json` 记录控制台托管的服务清单，按实际环境生成，未纳入仓库。
