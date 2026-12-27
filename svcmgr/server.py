#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
NAS 服务管理网站后端
- 纯 Python 3 标准库实现，无第三方依赖
- 监听 0.0.0.0:8090（容器内 TLS）；HTTP 80 由 start.sh 同时拉起
- 登录鉴权（PBKDF2 密码校验 + 会话 Cookie）
- 服务注册表来自 data/services.json（可在页面里增删改 docker 类服务，改完即时生效，无需重启）
- 服务启停
    * type=docker  -> 通过 docker.sock 执行 docker start/stop/restart <container>
    * type=host    -> 通过常驻特权容器 svcmgr-hostexec（chroot 进宿主机）执行白名单命令
- 日志查看：docker 用 docker logs；host 用白名单 log_cmd
- 可用环境变量 SVCMGR_HOST / SVCMGR_PORT 覆盖监听地址
"""
import hashlib
import hmac
import json
import os
import re
import secrets
import shlex
import ssl
import subprocess
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE = os.path.dirname(os.path.abspath(__file__))
CONFIG_PATH = os.path.join(BASE, "config.json")
LOG_PATH = os.path.join(BASE, "actions.log")
HTML_PATH = os.path.join(BASE, "index.html")
DATA_DIR = os.path.join(BASE, "data")
SERVICES_PATH = os.path.join(DATA_DIR, "services.json")
BIND_HOST = os.environ.get("SVCMGR_HOST", "0.0.0.0")
BIND_PORT = int(os.environ.get("SVCMGR_PORT", "8090"))
CERT_PATH = os.path.join(BASE, "cert.pem")
KEY_PATH = os.path.join(BASE, "key.pem")
SESSION_TTL = 8 * 3600          # 会话有效期 8 小时
LOGIN_WINDOW = 60               # 登录失败计数窗口（秒）
LOGIN_MAX_FAIL = 5              # 窗口内最大失败次数

# 宿主执行容器（懒启动）：用于以白名单方式在宿主机执行命令
HOSTEXEC_NAME = "svcmgr-hostexec"
HOSTEXEC_IMAGE = "memovault-svcmgr:latest"

# ---------------- 服务注册表（默认值，首次启动会写入 data/services.json） ----------------
# type: docker -> 通过 docker.sock 管理容器；host -> 通过 hostexec 容器 chroot 管理宿主机服务
# group: 页面按此字段分组显示
SERVICES_DEFAULT = [
    {"name": "mysql", "title": "MySQL 数据库", "desc": "MemoVault 数据存储（Docker 容器）", "group": "数据",
     "type": "docker", "container": "memovault-mysql", "risk": "normal",
     "ports": [{"port": 3306, "note": "MySQL 端口（映射至 NAS 本机）"}],
     "actions": ["start", "stop", "restart"]},
    {"name": "memovault", "title": "MemoVault 备忘录密码本", "desc": "备忘录 + 密码本（HTTPS 登录，AES 加密导出备份）", "group": "网络",
     "type": "docker", "container": "memovault-web", "risk": "warn",
     "ports": [{"port": 8443, "note": "HTTPS 入口（自签证书，浏览器需放行）"}],
     "actions": ["start", "stop", "restart"]},
    {"name": "hermes", "title": "Hermes 智能体", "desc": "Hermes Agent（Docker 容器，LLM 智能体面板）", "group": "智能体",
     "type": "docker", "container": "hermes", "risk": "normal",
     "ports": [{"port": 9119, "note": "Web 面板"}, {"port": 8642, "note": "Agent API"}],
     "actions": ["start", "stop", "restart"]},
    {"name": "dsh", "title": "DeepSeek Harness", "desc": "DeepSeek Harness AI 工作台（自建镜像，Web UI 需 token 登录）", "group": "智能体",
     "type": "docker", "container": "deepseek-harness", "risk": "normal",
     "ports": [{"port": 56789, "note": "Web UI（token 鉴权，端口映射自容器 8080）"}],
     "actions": ["start", "stop", "restart"]},
    {"name": "nginx", "title": "Nginx 反向代理", "desc": "群晖 Web Station / 导航站反向代理（宿主机服务）", "group": "系统",
     "type": "host", "host_kind": "synoservice", "unit": "nginx", "risk": "warn",
     "ports": [{"port": 443, "note": "HTTPS"}, {"port": 80, "note": "HTTP"}],
     "actions": ["start", "stop", "restart", "reload"],
     "status_cmd": "/usr/syno/sbin/synoservice --status nginx >/dev/null 2>&1 && echo up || echo down",
     "start_cmd": "/usr/syno/sbin/synoservice --start nginx",
     "stop_cmd": "/usr/syno/sbin/synoservice --stop nginx",
     "restart_cmd": "/usr/syno/sbin/synoservice --restart nginx",
     "reload_cmd": "/usr/bin/nginx -s reload",
     "log_cmd": "echo '== error.log =='; tail -n __LINES__ /var/log/nginx/error.log 2>/dev/null; echo '== error_default.log =='; tail -n 50 /var/log/nginx/error_default.log 2>/dev/null"},
    {"name": "tailscale", "title": "Tailscale 组网", "desc": "异地组网 VPN（宿主机服务，虚拟 IP 100.x.y.z）", "group": "系统",
     "type": "host", "host_kind": "synoservice", "unit": "pkgctl-Tailscale", "risk": "warn",
     "ports": [{"port": 41641, "note": "Tailscale UDP 端口"}],
     "actions": ["start", "stop", "restart"],
     "status_cmd": "/usr/syno/sbin/synoservice --status pkgctl-Tailscale >/dev/null 2>&1 && echo up || echo down",
     "start_cmd": "/usr/syno/sbin/synoservice --start pkgctl-Tailscale",
     "stop_cmd": "/usr/syno/sbin/synoservice --stop pkgctl-Tailscale",
     "restart_cmd": "/usr/syno/sbin/synoservice --restart pkgctl-Tailscale",
     "log_cmd": "echo '== tailscale status =='; /usr/local/bin/tailscale status 2>&1; echo; echo '== recent messages =='; tail -n __LINES__ /var/log/messages 2>/dev/null | grep -i tailscale | tail -n 30"},
    {"name": "docker", "title": "Docker 引擎", "desc": "Docker 容器引擎（宿主机服务；停止会停止所有容器，含本服务页自身）", "group": "系统",
     "type": "host", "host_kind": "synoservice", "unit": "pkgctl-Docker", "risk": "danger",
     "ports": [],
     "actions": ["start", "stop", "restart"],
     "status_docker": True,
     "start_cmd": "/usr/syno/sbin/synoservice --start pkgctl-Docker",
     "stop_cmd": "/usr/syno/sbin/synoservice --stop pkgctl-Docker",
     "restart_cmd": "/usr/syno/sbin/synoservice --restart pkgctl-Docker",
     "log_cmd": "tail -n __LINES__ /var/log/messages 2>/dev/null | grep -iE 'docker|dockerd' | tail -n 40"},
]
ACTIONS = ("start", "stop", "restart", "reload")
NAME_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,39}$")
CNAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,62}$")
# 宿主机服务：只允许「托管方式 + 单元名」，命令由后端模板拼装，杜绝页面写入任意 root 命令
UNIT_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9@._-]{0,59}$")
HOST_KINDS = ("synoservice", "synosystemctl", "systemctl")

# ---------------- 状态 ----------------
_sessions = {}                 # token -> expiry
_login_fail = {}               # ip -> [fail_count, first_fail_ts]
_action_lock = threading.Lock()
_svc_lock = threading.RLock()
_svc_cache = {"mtime": None, "list": None}
_sysinfo_cache = {"ts": 0, "data": None}
_host_status_cache = {}        # name -> [ts, val]


def _now():
    return time.time()


# ---------------- 服务注册表读写 ----------------
def load_services():
    """读取 data/services.json；文件缺失或损坏时回退到内置默认表。带 mtime 缓存，改文件即时生效。"""
    try:
        st = os.stat(SERVICES_PATH)
        with _svc_lock:
            if _svc_cache["mtime"] == st.st_mtime and _svc_cache["list"] is not None:
                return _svc_cache["list"]
        with open(SERVICES_PATH, "r", encoding="utf-8") as f:
            data = json.load(f)
        items = data.get("services") if isinstance(data, dict) else data
        if not isinstance(items, list) or not items:
            raise ValueError("services.json 格式不正确")
        with _svc_lock:
            _svc_cache.update({"mtime": st.st_mtime, "list": items})
        return items
    except Exception:
        return SERVICES_DEFAULT


def save_services(items):
    """原子写入 data/services.json（容器内 /app/data，宿主映射到 svcmgr/data）。"""
    os.makedirs(DATA_DIR, exist_ok=True)
    payload = {"version": 1, "updated": time.strftime("%Y-%m-%d %H:%M:%S"), "services": items}
    tmp = SERVICES_PATH + ".tmp"
    with _svc_lock:
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False, indent=2)
        os.replace(tmp, SERVICES_PATH)
        _svc_cache["mtime"] = None
        _svc_cache["list"] = items


def seed_services_file():
    """首次启动：把默认表写盘，方便用户在宿主上直接看/改。"""
    try:
        if not os.path.exists(SERVICES_PATH):
            save_services(SERVICES_DEFAULT)
    except Exception:
        pass


def _common_fields(raw):
    """docker / host 两类共用的字段校验与归一化。"""
    if not isinstance(raw, dict):
        raise ValueError("参数错误")
    name = str(raw.get("name") or "").strip()
    if not NAME_RE.match(name):
        raise ValueError("服务名只能用小写字母/数字/下划线/连字符，1-40 位")
    title = str(raw.get("title") or "").strip()[:60] or name
    desc = str(raw.get("desc") or "").strip()[:200]
    group = str(raw.get("group") or "").strip()[:20] or "其他"
    risk = str(raw.get("risk") or "normal")
    if risk not in ("normal", "warn", "danger"):
        risk = "normal"
    actions = [a for a in (raw.get("actions") or []) if a in ACTIONS]
    if not actions:
        actions = ["start", "stop", "restart"]
    ports = []
    for p in (raw.get("ports") or [])[:8]:
        if not isinstance(p, dict):
            continue
        try:
            pn = int(p.get("port"))
        except Exception:
            continue
        if not (0 < pn < 65536):
            continue
        ports.append({"port": pn, "note": str(p.get("note") or "")[:60]})
    return {"name": name, "title": title, "desc": desc, "group": group,
            "risk": risk, "ports": ports, "actions": actions}


def validate_service(raw):
    """校验并归一化页面提交的 docker 类服务。"""
    item = _common_fields(raw)
    container = str((raw or {}).get("container") or "").strip()
    if not CNAME_RE.match(container):
        raise ValueError("容器名不合法")
    item.update({"type": "docker", "container": container})
    return item


def host_cmds(kind, unit):
    """由「托管方式 + 单元名」生成状态/启停/日志命令；单元名已过正则，页面无法注入命令。"""
    if kind == "synoservice":
        base = "/usr/syno/sbin/synoservice"
        mk = lambda a: "%s --%s %s" % (base, a, unit)
        status = "%s --status %s >/dev/null 2>&1 && echo up || echo down" % (base, unit)
    elif kind == "synosystemctl":
        base = "/usr/syno/sbin/synosystemctl"
        mk = lambda a: "%s %s %s" % (base, a, unit)
        status = "%s status %s >/dev/null 2>&1 && echo up || echo down" % (base, unit)
    elif kind == "systemctl":
        base = "/bin/systemctl"
        mk = lambda a: "%s %s %s" % (base, a, unit)
        status = "%s is-active %s >/dev/null 2>&1 && echo up || echo down" % (base, unit)
    else:
        raise ValueError("不支持的托管方式")
    return {
        "status_cmd": status,
        "start_cmd": mk("start"),
        "stop_cmd": mk("stop"),
        "restart_cmd": mk("restart"),
        "reload_cmd": mk("reload"),
        "log_cmd": ('{ echo "== status =="; %s; echo "== messages =="; '
                    'tail -n __LINES__ /var/log/messages 2>/dev/null | grep -i -- "%s" | tail -n 40; }'
                    % (status, unit)),
    }


def validate_host_service(raw, old=None):
    """校验并归一化页面提交的宿主机服务（只接受托管方式 + 单元名）。"""
    item = _common_fields(raw)
    kind = str((raw or {}).get("host_kind") or "synoservice").strip()
    if kind not in HOST_KINDS:
        raise ValueError("不支持的托管方式")
    unit = str((raw or {}).get("unit") or "").strip()
    if not UNIT_RE.match(unit):
        raise ValueError("单元名只能是字母/数字/@._-，例如 sshd、pkgctl-Docker")
    cmds = host_cmds(kind, unit)
    if old and old.get("type") == "host":
        same = old.get("unit") == unit and old.get("host_kind", "synoservice") == kind
        if same:  # 单元没换，保留原有自定义命令（nginx 的 nginx -s reload、docker 的 status_docker）
            for k in ("log_cmd", "reload_cmd", "status_docker"):
                if old.get(k):
                    cmds[k] = old[k]
    item.update({"type": "host", "host_kind": kind, "unit": unit})
    item.update(cmds)
    return item


# ---------------- 密码与会话 ----------------
def load_config():
    with open(CONFIG_PATH, "r", encoding="utf-8") as f:
        return json.load(f)


def verify_password(cfg, password):
    algo = cfg.get("algo", "pbkdf2")
    if algo != "pbkdf2":
        return False
    salt = bytes.fromhex(cfg["salt"])
    iterations = int(cfg.get("iterations", 100000))
    digest = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, iterations)
    return hmac.compare_digest(digest.hex(), cfg["hash"])


def new_session():
    token = secrets.token_urlsafe(32)
    _sessions[token] = _now() + SESSION_TTL
    return token


def check_session(token):
    exp = _sessions.get(token)
    if exp is None:
        return False
    if _now() > exp:
        _sessions.pop(token, None)
        return False
    return True


def rate_limit(ip):
    now = _now()
    rec = _login_fail.get(ip)
    if rec is None or now - rec[1] > LOGIN_WINDOW:
        return False
    return rec[0] >= LOGIN_MAX_FAIL


def note_fail(ip):
    now = _now()
    rec = _login_fail.get(ip)
    if rec is None or now - rec[1] > LOGIN_WINDOW:
        _login_fail[ip] = [1, now]
    else:
        rec[0] += 1


def clear_fail(ip):
    _login_fail.pop(ip, None)


# ---------------- 宿主执行通道 ----------------
def _ensure_hostexec():
    """确保常驻特权容器存在并运行（用于 chroot 进宿主机执行白名单命令）。"""
    try:
        r = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", HOSTEXEC_NAME],
                           capture_output=True, timeout=15, text=True)
        out = (r.stdout or "").strip()
        if out == "true":
            return True
        if out == "false":
            subprocess.run(["docker", "rm", "-f", HOSTEXEC_NAME], capture_output=True, timeout=15)
        cr = subprocess.run([
            "docker", "run", "-d", "--name", HOSTEXEC_NAME,
            "--privileged", "--net=host", "--pid=host",
            "-v", "/:/hostroot", HOSTEXEC_IMAGE, "sleep", "infinity"
        ], capture_output=True, timeout=90, text=True)
        if cr.returncode != 0:
            return False
        time.sleep(1)
        return True
    except Exception:
        return False


def host_exec(cmd, timeout=60):
    """在宿主机执行硬编码命令（cmd 为服务端白名单字符串，不接受用户输入）。"""
    if not _ensure_hostexec():
        return (-1, "无法启动宿主执行容器 svcmgr-hostexec")
    inner = "chroot /hostroot /bin/sh -c " + shlex.quote(cmd)
    try:
        r = subprocess.run(["docker", "exec", HOSTEXEC_NAME, "/bin/sh", "-c", inner],
                           capture_output=True, timeout=timeout, text=True)
        return (r.returncode, (r.stdout or "") + (r.stderr or ""))
    except subprocess.TimeoutExpired:
        return (-1, "执行超时")
    except Exception as e:
        return (-1, str(e))


# ---------------- 服务操作 ----------------
def docker_info_ok():
    try:
        r = subprocess.run(["docker", "info", "--format", "{{.ServerVersion}}"],
                           capture_output=True, timeout=10, text=True)
        return r.returncode == 0
    except Exception:
        return None


def host_status(entry):
    name = entry["name"]
    now = _now()
    c = _host_status_cache.get(name)
    if c and now - c[0] < 10:
        return c[1]
    rc, out = host_exec(entry["status_cmd"], timeout=15)
    val = None if rc != 0 else ("up" in out)
    _host_status_cache[name] = (now, val)
    return val


def service_running(entry):
    t = entry.get("type")
    if t == "host":
        if entry.get("status_docker"):
            return docker_info_ok()
        scmd = entry.get("status_cmd")
        if scmd:
            return host_status(entry)
        return None
    cname = entry.get("container")
    if not cname:
        return None
    try:
        r = subprocess.run(
            ["docker", "ps", "--filter", "name=^%s$" % cname, "--format", "{{.Names}}"],
            capture_output=True, timeout=15, text=True)
        return (r.stdout or "").strip() == cname
    except Exception:
        return None


def _find(name):
    return next((s for s in load_services() if s.get("name") == name), None)


def service_action(name, action):
    entry = _find(name)
    if entry is None or action not in entry.get("actions", []):
        return {"ok": False, "msg": "非法操作"}
    if entry.get("type") == "docker":
        cname = entry.get("container")
        if not cname:
            return {"ok": False, "msg": "未配置容器"}
        cmd = ["docker", action, cname]
        try:
            r = subprocess.run(cmd, capture_output=True, timeout=90, text=True)
            out = (r.stdout or "").strip()
            err = (r.stderr or "").strip()
            time.sleep(2)
            running = service_running(entry)
            line = "[%s] %s %s -> ok=%s running=%s\n%s\n%s\n" % (
                time.strftime("%Y-%m-%d %H:%M:%S"), name, action, r.returncode == 0,
                running, out, err)
            with _action_lock:
                try:
                    with open(LOG_PATH, "a", encoding="utf-8") as f:
                        f.write(line)
                except Exception:
                    pass
            return {"ok": r.returncode == 0, "running": running,
                    "stdout": out[:2000], "stderr": err[:2000]}
        except subprocess.TimeoutExpired:
            return {"ok": False, "running": service_running(entry), "msg": "操作超时"}
        except Exception as e:
            return {"ok": False, "msg": str(e)}
    elif entry.get("type") == "host":
        if action == "restart" and entry.get("restart_cmd"):
            cmd = entry["restart_cmd"]
        elif action == "reload" and entry.get("reload_cmd"):
            cmd = entry["reload_cmd"]
        elif action == "start" and entry.get("start_cmd"):
            cmd = entry["start_cmd"]
        elif action == "stop" and entry.get("stop_cmd"):
            cmd = entry["stop_cmd"]
        else:
            return {"ok": False, "msg": "该服务不支持此操作"}
        rc, out = host_exec(cmd, timeout=90)
        time.sleep(2)
        running = service_running(entry)
        line = "[%s] %s %s -> rc=%s running=%s\n%s\n" % (
            time.strftime("%Y-%m-%d %H:%M:%S"), name, action, rc, running, out[:2000])
        with _action_lock:
            try:
                with open(LOG_PATH, "a", encoding="utf-8") as f:
                    f.write(line)
            except Exception:
                pass
        return {"ok": rc == 0, "running": running, "stdout": out[:2000]}
    return {"ok": False, "msg": "未知服务类型"}


def service_logs(name, lines):
    entry = _find(name)
    if entry is None:
        return {"ok": False, "msg": "未知服务"}
    try:
        lines = max(20, min(2000, int(lines)))
    except Exception:
        lines = 200
    if entry.get("type") == "docker":
        cname = entry.get("container")
        if not cname:
            return {"ok": False, "msg": "未配置容器"}
        try:
            r = subprocess.run(["docker", "logs", "--tail", str(lines), "--timestamps", cname],
                               capture_output=True, timeout=30, text=True)
            out = (r.stdout or "") + (r.stderr or "")
            return {"ok": True, "logs": out[-20000:]}
        except Exception as e:
            return {"ok": False, "msg": str(e)}
    elif entry.get("type") == "host":
        lcmd = entry.get("log_cmd")
        if not lcmd:
            return {"ok": False, "msg": "该服务无日志接口"}
        rc, out = host_exec(lcmd.replace("__LINES__", str(lines)), timeout=30)
        return {"ok": rc == 0, "logs": out[-20000:]}
    return {"ok": False, "msg": "未知服务类型"}


def get_sysinfo():
    now = _now()
    if now - _sysinfo_cache["ts"] < 30 and _sysinfo_cache["data"]:
        return _sysinfo_cache["data"]
    try:
        def _sh(args):
            r = subprocess.run(args, capture_output=True, timeout=10, text=True)
            return (r.stdout or "").strip()
        data = {
            "hostname": _sh(["hostname"]),
            "kernel": _sh(["uname", "-r"]),
            "uptime": _sh(["uptime", "-p"]).replace("up ", ""),
            "load": _sh(["cat", "/proc/loadavg"]).split()[0:3],
        }
        _sysinfo_cache.update({"ts": now, "data": data})
        return data
    except Exception:
        return {}


# ---------------- HTTP 处理 ----------------
def _send_json(h, code, obj):
    body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
    h.send_response(code)
    h.send_header("Content-Type", "application/json; charset=utf-8")
    h.send_header("Content-Length", str(len(body)))
    h.send_header("Cache-Control", "no-store")
    h.send_header("X-Content-Type-Options", "nosniff")
    h.end_headers()
    h.wfile.write(body)


def _send_html(h, code, data):
    h.send_response(code)
    h.send_header("Content-Type", "text/html; charset=utf-8")
    h.send_header("Content-Length", str(len(data)))
    h.send_header("Cache-Control", "no-store")
    h.end_headers()
    h.wfile.write(data)


def _read_body(h, max_len=65536):
    length = int(h.headers.get("Content-Length") or 0)
    if length <= 0 or length > max_len:
        return None
    return h.rfile.read(length)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "svcmgr/1.2"

    def log_message(self, fmt, *args):
        pass

    # ---- 路由 ----
    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/":
            return self._serve_index()
        if path == "/favicon.ico":
            self.send_response(204)
            self.end_headers()
            return
        if path == "/api/services":
            return self._api_services()
        if path == "/api/status":
            return self._api_status()
        if path == "/api/admin/services":
            return self._api_admin_list()
        if path.startswith("/api/services/") and path.endswith("/logs"):
            return self._api_logs(path)
        self._send_error_json(404, "Not Found")

    def do_POST(self):
        path = urllib.parse.urlparse(self.path).path
        if path == "/api/login":
            return self._api_login()
        if path == "/api/logout":
            return self._api_logout()
        if path == "/api/admin/services":
            return self._api_admin_save()
        if path.startswith("/api/services/") and path.endswith("/action"):
            return self._api_action(path)
        self._send_error_json(404, "Not Found")

    # ---- 页面 ----
    def _serve_index(self):
        try:
            with open(HTML_PATH, "rb") as f:
                data = f.read()
        except Exception:
            data = b"<html><body>index.html missing</body></html>"
        _send_html(self, 200, data)

    # ---- API ----
    def _require_auth(self):
        cookie = self.headers.get("Cookie") or ""
        token = None
        for part in cookie.split(";"):
            part = part.strip()
            if part.startswith("svcmgr_session="):
                token = part[len("svcmgr_session="):]
        if token and check_session(token):
            return True
        _send_json(self, 401, {"ok": False, "msg": "未登录或会话已过期"})
        return False

    def _api_login(self):
        body = _read_body(self)
        try:
            data = json.loads(body or b"{}")
        except Exception:
            data = {}
        ip = self.client_address[0]
        if rate_limit(ip):
            _send_json(self, 429, {"ok": False, "msg": "尝试次数过多，请稍后再试"})
            return
        username = str(data.get("username") or "")
        password = str(data.get("password") or "")
        cfg = load_config()
        if username == cfg.get("username") and verify_password(cfg, password):
            clear_fail(ip)
            token = new_session()
            body = json.dumps({"ok": True}, ensure_ascii=False).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header(
                "Set-Cookie",
                "svcmgr_session=%s; Path=/; HttpOnly; SameSite=Lax; Max-Age=%d"
                % (token, int(SESSION_TTL)))
            self.end_headers()
            self.wfile.write(body)
        else:
            note_fail(ip)
            _send_json(self, 401, {"ok": False, "msg": "用户名或密码错误"})

    def _api_logout(self):
        cookie = self.headers.get("Cookie") or ""
        token = None
        for part in cookie.split(";"):
            part = part.strip()
            if part.startswith("svcmgr_session="):
                token = part[len("svcmgr_session="):]
        if token:
            _sessions.pop(token, None)
        _send_json(self, 200, {"ok": True})

    def _api_services(self):
        if not self._require_auth():
            return
        items = []
        for s in load_services():
            items.append({
                "name": s.get("name"),
                "title": s.get("title"),
                "desc": s.get("desc", ""),
                "group": s.get("group", "其他"),
                "risk": s.get("risk", "normal"),
                "type": s.get("type", "docker"),
                "container": s.get("container", ""),
                "actions": s.get("actions", ["start", "stop", "restart"]),
                "ports": s.get("ports", []),
                "editable": s.get("type", "docker") == "docker",
                "running": service_running(s),
            })
        _send_json(self, 200, {"ok": True, "services": items,
                               "sysinfo": get_sysinfo()})

    def _api_status(self):
        if not self._require_auth():
            return
        _send_json(self, 200, {"ok": True, "sysinfo": get_sysinfo()})

    def _api_admin_list(self):
        if not self._require_auth():
            return
        out = []
        for s in load_services():
            item = {k: s.get(k) for k in
                    ("name", "title", "desc", "group", "risk", "type", "container",
                     "host_kind", "unit", "ports", "actions")}
            item["editable"] = True
            out.append(item)
        groups = []
        for s in out:
            g = s.get("group") or "其他"
            if g not in groups:
                groups.append(g)
        _send_json(self, 200, {"ok": True, "services": out, "groups": groups})

    def _api_admin_save(self):
        """新增/修改/删除服务。docker 类填容器名；host 类只填「托管方式 + 单元名」，命令由后端拼装。"""
        if not self._require_auth():
            return
        body = _read_body(self)
        try:
            data = json.loads(body or b"{}")
        except Exception:
            data = {}
        action = str(data.get("action") or "save")
        items = [dict(s) for s in load_services()]

        if action == "delete":
            name = str(data.get("name") or "")
            entry = next((s for s in items if s.get("name") == name), None)
            if entry is None:
                return _send_json(self, 200, {"ok": False, "msg": "服务不存在"})
            items = [s for s in items if s.get("name") != name]
            before = load_services()
            save_services(items)
            _audit("delete", name, before, items)
            return _send_json(self, 200, {"ok": True})

        svc_raw = data.get("service") or {}
        want_host = str(svc_raw.get("type") or "docker") == "host"
        old = next((s for s in items if s.get("name") == str(svc_raw.get("name") or "").strip()), None)
        try:
            if want_host:
                entry = validate_host_service(svc_raw, old)
            else:
                entry = validate_service(svc_raw)
        except ValueError as e:
            return _send_json(self, 200, {"ok": False, "msg": str(e)})

        if old is not None and old.get("type") != entry["type"]:
            return _send_json(self, 200, {"ok": False,
                                          "msg": "同名服务已存在且类型不同，请换一个服务名"})
        if old is not None:
            merged = dict(old)
            merged.update(entry)
            items = [merged if s.get("name") == entry["name"] else s for s in items]
        else:
            items.append(entry)
        save_services(items)
        _audit("save", entry["name"], None, items)
        _send_json(self, 200, {"ok": True, "name": entry["name"]})

    def _api_logs(self, path):
        if not self._require_auth():
            return
        seg = [urllib.parse.unquote(x) for x in path.split("/") if x]
        if len(seg) != 4 or seg[0] != "api" or seg[1] != "services" or seg[3] != "logs":
            self._send_error_json(400, "Bad Request")
            return
        name = seg[2]
        qs = urllib.parse.urlparse(self.path).query
        lines = urllib.parse.parse_qs(qs).get("lines", ["200"])[0]
        result = service_logs(name, lines)
        _send_json(self, 200, result)

    def _api_action(self, path):
        if not self._require_auth():
            return
        seg = [urllib.parse.unquote(x) for x in path.split("/") if x]
        if len(seg) != 4 or seg[0] != "api" or seg[1] != "services" or seg[3] != "action":
            self._send_error_json(400, "Bad Request")
            return
        name = seg[2]
        body = _read_body(self)
        try:
            data = json.loads(body or b"{}")
        except Exception:
            data = {}
        action = str(data.get("action") or "")
        result = service_action(name, action)
        _send_json(self, 200, {"ok": result["ok"], "running": result.get("running"),
                               "msg": result.get("msg"), "stdout": result.get("stdout", ""),
                               "stderr": result.get("stderr", "")})

    def _send_error_json(self, code, msg):
        _send_json(self, code, {"ok": False, "msg": msg})


def _audit(op, name, before, after):
    try:
        with open(LOG_PATH, "a", encoding="utf-8") as f:
            f.write("[%s] config %s %s\n" % (time.strftime("%Y-%m-%d %H:%M:%S"), op, name))
    except Exception:
        pass


def main():
    seed_services_file()
    print("services loaded: %d" % len(load_services()), flush=True)
    srv = ThreadingHTTPServer((BIND_HOST, BIND_PORT), Handler)
    if os.environ.get("SVCMGR_HTTP") == "1":
        print("svcmgr listening on http://%s:%d" % (BIND_HOST, BIND_PORT), flush=True)
    elif os.path.exists(CERT_PATH) and os.path.exists(KEY_PATH):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(CERT_PATH, KEY_PATH)
        srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
        print("svcmgr listening on https://%s:%d" % (BIND_HOST, BIND_PORT), flush=True)
    else:
        print("svcmgr listening on http://%s:%d (无证书)" % (BIND_HOST, BIND_PORT), flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
