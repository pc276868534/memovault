# MemoVault · 密码本 & 备忘录

自托管的密码本 + 备忘录系统，服务端与安卓客户端同仓库、同一套账号与数据。

- **服务端**：Python 3 / Flask + MySQL，HTTPS（8443），自带网页端与管理后台
- **客户端**：原生 Android（Kotlin），密码登录、离线缓存、加密备忘、自动更新

---

## 一、目录结构

```
.
├── docker-compose.yml      # 一键部署（mysql + web + svcmgr）
├── .env.example            # 口令模板，复制为 .env 后填写
├── memovault/              # 服务端主程序
│   ├── app.py              # Flask 应用（页面 + /api/* + 登录/CSRF/导出）
│   ├── config.json         # 数据库账号、secret_key、管理员初始账号
│   ├── app_version.json    # APP 版本推送（version_code / version_name / url）
│   ├── start.sh            # 等待 MySQL + 自签证书 + 启动 8443
│   ├── templates/          # login.html / app.html / admin.html
│   └── static/             # 前端 JS/CSS、PWA manifest、app-release.apk
├── mysql/                  # init.sql（建库建号）+ memovault.sql（建表）
├── svcmgr/                 # 可选：宿主机服务控制台（80/8090）
└── android/                # 安卓客户端源码
    ├── build.gradle.kts / settings.gradle.kts / gradle.properties
    └── app/src/main/
        ├── AndroidManifest.xml
        ├── java/com/memovault/app/
        │   ├── api/        ApiClient（登录/CSRF/Cookie）、MemoVaultApi（Retrofit）、Models
        │   ├── data/       Prefs（多服务器/登录态）、OfflineCache（离线）、BiometricHelper
        │   └── ui/         LoginActivity、HomeActivity、Creds/Memos/Admin + 各类 Dialog
        └── res/            布局、菜单、主题、图标（矢量图）
```

---

## 二、功能一览

| 模块 | 能力 |
|---|---|
| 密码本 | 名称/网站/分类/备注 + **多组账号**（每行一组），密码服务端 Fernet（AES）加密存储；列表按分类分组，🔒 默认隐码，点 👁 显示 |
| 备忘录 | 标题/正文/文件夹分类；单条备忘可设**单独密码**，查看需解锁 |
| 用户 | 多用户，管理员可新建/删用户、重置密码 |
| 导出 | 管理后台导出 Excel / SQL，**须输入密码**，服务端 AES-256 加密后再下载（ZIP） |
| 客户端离线 | 联网成功后缓存到本机（Android Keystore AES-GCM）；断网时**仍需正确密码**才能进离线模式 |
| 客户端多服务器 | 服务器地址可配多个（家里/公司），一键切换 |
| 自动更新 | 服务端 `app_version.json` 抬高 `version_code`，APP 启动即提示；下载后双通道安装（系统安装器 / PackageInstaller） |

---

## 三、服务端部署（Docker Compose，推荐）

前置：已装 Docker + Docker Compose，机器有固定局域网 IP（如 `192.168.0.10`）。

```bash
git clone https://github.com/pc276868534/memovault.git
cd memovault
cp .env.example .env          # 改两个口令
vi memovault/config.json      # 改 db_password / secret_key / admin_password
vi .env                       # CERT_CN、CERT_SANS 填本机 IP
docker compose up -d --build
docker compose ps
```

`.env` 关键项：

```
MYSQL_ROOT_PASSWORD=强口令
MYSQL_PASSWORD=强口令（与 config.json 的 db_password 一致）
CERT_CN=192.168.0.10
CERT_SANS=IP:192.168.0.10,DNS:localhost
```

访问：`https://192.168.0.10:8443` —— 自签证书，浏览器需点「高级 → 继续访问」。

首次启动会自动：等 MySQL 就绪 → 建库建表 → 生成自签证书（存 `memovault-certs` 卷，CN 不变则复用）→ 启动 Flask。

常用运维：

```bash
docker compose logs -f memovault     # 看日志
docker compose restart memovault     # 重启
docker compose down                  # 停止（数据在 mysql-data 卷里，不会丢）
```

> 可选：`svcmgr` 提供一个宿主机服务控制台（`http://IP` 与 `https://IP:8090`），可启停容器/系统服务；不需要可把 compose 里的 svcmgr 段删掉。

---

## 四、服务端部署（不用 Docker）

适合 AIDLUX、小主机、NAS 原生环境（Python ≥ 3.9，MySQL 8）：

```bash
mysql -uroot -p < mysql/init.sql      # 建库、建专用账号
mysql -uroot -p memovault < mysql/memovault.sql   # 建表
cd memovault
python3 -m pip install flask pymysql cryptography openpyxl
# 按需改 config.json 里的 db_user / db_password / db_name / secret_key
CERT_CN=192.168.0.10 CERT_SANS=IP:192.168.0.10 python3 app.py
```

开机自启（示例，AIDLUX/Linux）：

```bash
# /etc/init.d/memovault  里 exec 上面的启动命令，然后
chmod +x /etc/init.d/memovault
update-rc.d memovault defaults     # 或写入 rc.local
```

---

## 五、安卓客户端

### 5.1 构建

```bash
cd android
# 用 Android Studio 直接打开此目录；或命令行：
# 首次需要生成 wrapper（仓库未包含 gradle-wrapper.jar）
gradle wrapper --gradle-version 8.2
gradlew assembleDebug      # 产物 app/build/outputs/apk/debug/app-debug.apk
```

- 最低 Android 8.0（minSdk 26），编译 SDK 34，Kotlin 1.9.20 / AGP 8.4.2
- 包名 `com.memovault.app`，主入口 `ui.LoginActivity`
- 发布版请自行生成签名（`keytool -genkeypair ...` + `signingConfigs`），**不要**把 keystore 提交到仓库

### 5.2 改默认服务器

`app/src/main/java/com/memovault/app/data/Prefs.kt`：

```kotlin
sp.getString("base_url", "https://192.168.0.10:8443")
```

不改也行——首次启动在登录页直接填地址；登录成功后该地址自动加入「服务器设置」列表。

### 5.3 分发与自动更新

1. 把签名好的 APK 放到服务端 `memovault/static/app-release.apk`
2. 改 `memovault/app_version.json`：

```json
{ "version_code": 18, "version_name": "1.5.4", "url": "/static/app-release.apk", "msg": "本次更新说明" }
```

3. 重启 web 容器。APP 下次启动会调 `GET /api/app/version`，发现 `version_code` 大于本地就弹框；点「立即更新」会下载 → 校验大小 → 拉系统安装器（未授权「安装未知应用」时会先引导去开启）。

---

## 六、使用说明

### 登录页
- 填 **服务器地址 / 用户名 / 密码**；地址右侧下拉可切已保存的服务器
- 「记住用户名」只记账号，不记密码
- 安全策略：**每次启动都要重新登录**
- 服务器不可达且有缓存时，出现黄条提示——输入**正确的用户名和密码**仍可通过本地校验进入离线模式

### 密码本
- 右下 ➕ 新建：名称、分类、网站、备注，账号可「+ 添加账号」多行；勾「公共」= 公共账号（列表中显示 `[公共]`）
- 顶部下拉按分类过滤，搜索框匹配名称/网站/用户名，即时生效
- 点 👁 临时显示密码，点条目进编辑（编辑页含删除）

### 备忘录
- 右下 ➕ 新建；「文件夹」按钮切分类，长按「管理分类」可新建/删除分类
- 编辑时可设**单条密码**，之后打开需先输密码（内容在服务端加密）

### 右上角菜单
| 项 | 作用 |
|---|---|
| 管理后台 | 用户列表、新建用户、重置密码、删除；导出加密备份 |
| 检查更新 | 手动查 `app_version.json` |
| 服务器设置 | 增/改/删服务器；勾选切换默认（切换后需重登） |
| 关于 | 版本号、版权 |
| 退出登录 | 清会话 + 清离线缓存 |

### 导出加密备份
管理后台 → 导出加密备份 → 输入 ≥ 4 位密码 → 服务端生成 ZIP（内含加密 Excel/SQL）→ 选保存位置。
**忘记这个密码 = 备份打不开**，请与 `secret.key` 一同备份。

---

## 七、主要 API

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/credentials` | 密码本列表（`?q=` 搜索） |
| POST/PUT/DELETE | `/api/credentials[/{id}]` | 新增/修改/删除（需 `X-CSRF-Token`） |
| GET/POST/DELETE | `/api/memos[/{id}]` | 备忘录 CRUD（`?folder=&q=`） |
| POST | `/api/memos/{id}/unlock` | 解锁加密备忘（body: password） |
| GET/POST/DELETE | `/api/folders[/{id}]` | 文件夹 |
| GET/POST/DELETE | `/api/users[/{id}]` | 用户（管理员） |
| POST | `/api/users/{id}/password` | 重置密码 |
| POST | `/api/admin/export/excel` | 导出（body: password），返回加密 ZIP 流 |
| GET | `/api/app/version` | APP 版本推送 |

写操作都要带 `X-CSRF-Token`（网页 `app.html` 里的 `<meta name="csrf">`，APP 从 `/app` 页面取）。

---

## 八、安全说明

- 服务端：登录频率限制、CSRF 校验、全程参数化 SQL、密码字段 Fernet 加密后入库
- 传输：HTTPS 自签证书（十年有效期，CN/IP 变化需重签）
- 客户端：因自签证书，OkHttp 使用「信任全部证书 + 忽略域名」策略（见 `ApiClient.kt`）——**仅适用于自建内网，公网部署请换正式证书**
- 离线缓存：Android Keystore 的 AES-GCM 加密，密码只存 SHA-256 哈希，明文不落盘
- 仓库内不含任何口令/密钥：`config.json` 里为 `CHANGE_ME_*` 占位，部署时必须修改

---

## 九、常见问题

| 现象 | 处理 |
|---|---|
| 网页打不开 | 确认 `docker compose ps` 三个容器 Up；端口 8443 没被占；防火墙放行 |
| 客户端提示网络错误 | APP 里服务器地址必须带 `https://` 和端口，如 `https://192.168.0.10:8443` |
| 证书警告 | 自签属正常；浏览器「高级 → 继续」，APP 已内置信任 |
| 登录后立刻退回登录页 | Cookie 没能保存：检查服务器时间是否准确、`secret_key` 是否被改 |
| 更新弹框但装不上 | 系统设置里给 MemoVault 开「安装未知应用」；或到「下载」目录手动点 `MemoVault_更新包.apk` |
| 忘记管理员密码 | 改库里 `users` 表重置，或用另一个管理员账号在 APP 里重置 |
| 换服务器 IP | 改 `.env` 的 `CERT_CN/CERT_SANS` → 删 `memovault-certs` 卷 → 重启；APP 里改地址 |

---

## 十、版本

| version_code | version_name | 备注 |
|---|---|---|
| 17 | 1.5.3 | 当前仓库版本：公共账号恢复 `[公共]` 文字标注、底部导航高度修正 |
| 16 | 1.5.2 | 图标位置修正、搜索分类叠加过滤 |
| 15 | 1.5.1 | 管理入口移右上角、底栏压缩 |
| 14 | 1.5.0 | 导出改后台线程（修 ANR）、服务器设置下拉化 |
| 13 | 1.4.9 | 补 REQUEST_INSTALL_PACKAGES + 手动安装指引 |
| 10 | 1.4.6 | 离线登录强制密码校验 + 双通道安装 |
| 9 | 1.4.5 | 离线缓存（Keystore）+ 关于页 |
