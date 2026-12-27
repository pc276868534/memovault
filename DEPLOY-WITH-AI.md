> 把这个文件里的「完整话术」整段复制给任何一个能操作终端的 AI（Claude Code / Codex CLI / Cursor / 豆包 Work / ChatGPT + 本机终端），把尖括号占位符填上，它就会自己 clone 本仓库、生成口令、起容器、自检，最后把访问地址和口令存放路径交给你。

---

## 一、完整话术（直接复制下面整段）

```text
【任务】
你是资深 Linux 运维工程师。请把我自己的私人服务器上的 MemoVault 部署好并自检通过。
代码仓库：https://github.com/pc276868534/memovault （public，服务端 + 安卓客户端同仓库）
我的服务器：<IP 或域名>，SSH 端口 <22>，账号 <root 或 sudo 用户>，认证方式 <密钥路径 / 密码>

【第一步：开工前先问我，一次问完，缺项就停下来等我回答】
1. 服务器最终访问形式：只局域网 https://<IP>:8443，还是走域名 + 反向代理？
2. 是否还要部署 svcmgr（宿主机服务控制台，占 80 和 8090）？不要就只起 mysql + memovault 两个服务。
3. 8443 如果已被占用，改成哪个端口？
4. 备份目录放哪？默认 /opt/backup/memovault。
5. 服务器上有没有别的 Docker 容器/数据库占着 3306？有的话告诉我，不要擅自动它们。

【第二步：预检（结果先报给我）】
uname -a
cat /etc/os-release | head -3
docker -v && docker compose version
ss -lntp | grep -E ':(8443|8090|3306)\s' || echo "端口空闲"
df -h /opt | tail -1

【第三步：拉代码】
git clone https://github.com/pc276868534/memovault.git /opt/memovault
# 已存在则：cd /opt/memovault && git pull --ff-only

【第四步：生成配置（口令全部用随机生成，不要用示例值）】
cd /opt/memovault
cp .env.example .env
- MYSQL_ROOT_PASSWORD = openssl rand -base64 24
- MYSQL_PASSWORD      = openssl rand -base64 24
- CERT_CN   = <我的服务器IP或域名>
- CERT_SANS = IP:<IP>,DNS:localhost
- memovault/config.json 里：db_password 必须与 MYSQL_PASSWORD 完全一致；
  secret_key = openssl rand -hex 32；admin_password 用强口令；admin_user 保留 admin 或告诉我改什么
- 所有口令（mysql root / mysql 应用账号 / admin 登录 / secret_key）写入 /opt/memovault/.secrets.txt，chmod 600
  在对话里只告诉我这个文件的路径，不要把口令明文回显出来

【第五步：启动】
docker compose up -d --build
docker compose ps
# 必须看到 mysql、memovault 两个容器 Up（如部署了 svcmgr 则三个），mysql 状态 healthy

【第六步：自检（全部通过才算成功，任一项失败就停下来把原文报给我）】
docker compose logs --tail=80 memovault
  → 应出现 "== 启动 MemoVault (8443) =="，且无 Traceback
curl -k -o /dev/null -s -w '%{http_code}\n' https://127.0.0.1:8443/login
  → 200
curl -k -s https://127.0.0.1:8443/api/app/version
  → 返回 JSON，含 version_code
用 admin 账号真实跑一遍登录：GET /login 拿 _csrf → POST /login（带 _csrf、username、password）→
拿到 session cookie → GET /api/credentials
  → 必须 ok:true（空列表也算成功）；告诉我响应内容

【第七步：放行与外部可达性】
firewalld（RHEL/CentOS）：firewall-cmd --permanent --add-port=8443/tcp && firewall-cmd --reload
ufw（Debian/Ubuntu）    ：ufw allow 8443/tcp
云服务器还要提醒我去安全组放行。然后用 curl -k -I https://<IP>:8443/login 从外部验一次，把状态码告诉我。

【第八步：交付清单（就按这个格式给我）】
1) 网页访问地址：https://<IP>:8443
2) admin 账号：admin，口令存放：/opt/memovault/.secrets.txt（已 600 权限）
3) 服务目录：/opt/memovault
4) 日常命令：
   docker compose -f /opt/memovault/docker-compose.yml logs -f memovault
   docker compose -f /opt/memovault/docker-compose.yml restart memovault
   cd /opt/memovault && git pull --ff-only && docker compose up -d --build   # 升级
5) 备份命令（数据库卷）：
   docker run --rm -v memovault_mysql-data:/d -v /opt/backup/memovault:/b alpine \
     tar czf /b/mysql-$(date +%F).tgz -C /d .
   并提醒我一起备份 /opt/memovault/.env、memovault/config.json 和 memovault-certs 卷
6) 安卓客户端：仓库 android/README.md；把签名 APK 放到 memovault/static/app-release.apk，
   抬高 memovault/app_version.json 的 version_code，重启容器即可推送更新；APP 里服务器地址填 https://<IP>:8443

【硬约束（违反任何一条都算任务失败）】
- 不要修改仓库代码，不要 git commit / git push，不要把口令写进任何文件以外的位置
- 禁止 docker compose down -v、禁止 rm -rf、禁止动我服务器上其他容器、卷、数据库
- mysql-data、memovault-certs 两个卷绝对不能删；只有换 IP 需要重签证书时，才删 memovault-certs
- 遇到端口冲突、已有同名容器、已有 /opt/memovault 目录，先问我，不要自行覆盖
- 每个破坏性命令执行前先打印出来，等我回复「继续」再执行
- 不要用 --privileged 跑容器，不要在公网裸奔 8443（要公网就提醒我上域名 + 正式证书 + 反代）

【失败处理】
mysql 起不来：看 docker compose logs mysql，多为 .env 密码与 config.json 的 db_password 不一致
8443 打不开：docker compose ps / ss -lntp / 防火墙 / 云安全组，逐层排
登录后马上掉线：服务器时间漂移（cal 不对就校时）或 secret_key 被改过
彻底失败：docker compose down（不加 -v，保留数据卷），把报错原文给我，不要清卷重装
```

---

## 二、使用提示

- **尖括号要换掉**：`<IP 或域名>`、`<22>`、`<root 或 sudo 用户>`、`<密钥路径 / 密码>` 四处必填。
- **不要把服务器密码直接写话术里**：让 AI 用你已有的 SSH 密钥登录；必须给密码就一次给、用完自己改。
- **AI 跑完先验三件事**：`/opt/memovault/.secrets.txt` 存在且 600；`curl -k https://<IP>:8443/login` 回 200；登录页真的能登进去。
- **只想要最短版**：把上面话术的第一到第六步保留，其余删掉，一句「其他安全要求按你的最佳实践来」也能跑通。
- **不装 AI 也能手动部署**：见仓库根目录 `README.md` 的「三、服务端部署（Docker Compose）」。
