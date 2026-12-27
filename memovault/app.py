# -*- coding: utf-8 -*-
"""MemoVault —— 备忘录 & 密码本（Flask + MySQL + HTTPS）

- 登录后才能使用，会话 Cookie 仅 HTTPS 传输
- 双模式：文字备忘（标题+文件夹分类） / 账号密码记录（多账号换行展示）
- 管理后台：加密导出 Excel / 数据库（用户输入密码后 AES-256 加密打包）
- 密码字段在库内以 Fernet(AES) 加密存储
"""
import io
import json
import os
import re
import secrets
import subprocess
import time
from datetime import datetime, timedelta
from functools import wraps

import pymysql
from cryptography.fernet import Fernet
from flask import (Flask, jsonify, redirect, render_template, request,
                   send_file, session, url_for)
from werkzeug.security import check_password_hash, generate_password_hash
from werkzeug.middleware.proxy_fix import ProxyFix

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
with open(os.path.join(BASE_DIR, "config.json"), encoding="utf-8") as f:
    CONFIG = json.load(f)

app = Flask(__name__)
app.wsgi_app = ProxyFix(app.wsgi_app, x_prefix=1)  # MemoVault subpath behind NAS proxy
app.secret_key = CONFIG["secret_key"]
app.config.update(
    SESSION_COOKIE_HTTPONLY=True,
    SESSION_COOKIE_SECURE=True,        # 强制仅 HTTPS 携带会话
    SESSION_COOKIE_SAMESITE="Lax",
    PERMANENT_SESSION_LIFETIME=timedelta(days=30),   # 勾选"记住我"后会话最长 30 天
    MAX_CONTENT_LENGTH=64 * 1024 * 1024,
)

_KEY_FILE = os.path.join(BASE_DIR, "secret.key")
FERNET = Fernet(open(_KEY_FILE, "rb").read()) if os.path.exists(_KEY_FILE) else None


# ---------------- 数据库 ----------------
def db():
    return pymysql.connect(
        host=os.environ.get("MYSQL_HOST", "127.0.0.1"),
        port=int(os.environ.get("MYSQL_PORT", "3306")),
        user=CONFIG["db_user"], password=CONFIG["db_password"],
        database=CONFIG["db_name"], charset="utf8mb4",
        cursorclass=pymysql.cursors.DictCursor, autocommit=True,
    )


def q(sql, args=(), want_rows=True):
    conn = db()
    cur = conn.cursor()
    try:
        cur.execute(sql, args)
        if want_rows and sql.lstrip().upper().startswith(("SELECT", "SHOW")):
            return cur.fetchall()
        return cur.lastrowid
    finally:
        cur.close()
        conn.close()


# ---------------- 登录防爆破 ----------------
FAILS = {}
MAX_FAILS = 5
LOCK_SECONDS = 300


def client_ip():
    xff = request.headers.get("X-Forwarded-For", "")
    return (xff.split(",")[0].strip() or request.remote_addr or "")


def is_locked(ip):
    now = time.time()
    if ip in FAILS:
        c, until = FAILS[ip]
        if now < until:
            return True, int(until - now)
        if c >= MAX_FAILS:
            FAILS.pop(ip, None)
    return False, 0


def record_fail(ip):
    c, _ = FAILS.get(ip, (0, 0))
    c += 1
    FAILS[ip] = (c, time.time() + LOCK_SECONDS if c >= MAX_FAILS else 0)


def clear_fail(ip):
    FAILS.pop(ip, None)


# ---------------- CSRF & 会话超时 ----------------
IDLE_TIMEOUT_SECONDS = 1800          # 未勾选"记住我"：30 分钟无操作自动退出登录
REMEMBER_IDLE_SECONDS = 7 * 86400    # 勾选"记住我"：7 天无操作才退出（会话最长 30 天）


@app.before_request
def csrf_and_session():
    if "csrf" not in session:
        session["csrf"] = secrets.token_hex(16)
    now = time.time()
    if session.get("uid"):
        last = session.get("last_seen") or now
        limit = REMEMBER_IDLE_SECONDS if session.get("remember") else IDLE_TIMEOUT_SECONDS
        if now - last > limit:
            # 闲置超时：强制退出
            session.clear()
            session["csrf"] = secrets.token_hex(16)
            if request.path.startswith("/api/"):
                return jsonify(ok=False, msg="长时间未操作，已自动退出，请重新登录"), 401
            return redirect(url_for("login"))
        session["last_seen"] = now
    if request.method in ("POST", "PUT", "DELETE"):
        got = request.headers.get("X-CSRF-Token") or request.form.get("_csrf")
        if not got or got != session.get("csrf"):
            return jsonify(ok=False, msg="请求校验失败，请刷新页面后重试"), 403


# ---------------- 鉴权 ----------------
def get_user(uid):
    rows = q("SELECT * FROM users WHERE id=%s", (uid,))
    return rows[0] if rows else None


def login_required(f):
    @wraps(f)
    def wrapper(*a, **k):
        if "uid" not in session:
            if request.path.startswith("/api/"):
                return jsonify(ok=False, msg="未登录或会话已过期"), 401
            return redirect(url_for("login"))
        return f(*a, **k)
    return wrapper


def admin_required(f):
    @wraps(f)
    def wrapper(*a, **k):
        if "uid" not in session:
            return redirect(url_for("login"))
        u = get_user(session["uid"])
        if not u or not u["is_admin"]:
            return jsonify(ok=False, msg="需要管理员权限"), 403
        return f(*a, **k)
    return wrapper


def seed_admin():
    """首次启动时若没有任何用户，创建管理员账号（来自 config.json）"""
    rows = q("SELECT COUNT(*) AS c FROM users")
    if rows[0]["c"] == 0:
        q("INSERT INTO users (username, password_hash, is_admin) VALUES (%s,%s,1)",
          (CONFIG["admin_user"], generate_password_hash(CONFIG["admin_password"])), want_rows=False)


# ---------------- 加密 ----------------
def enc_accounts(accounts):
    raw = json.dumps(accounts, ensure_ascii=False)
    return FERNET.encrypt(raw.encode("utf-8")).decode("utf-8")


def dec_accounts(blob):
    if not blob:
        return []
    try:
        raw = FERNET.decrypt(blob.encode("utf-8")).decode("utf-8")
        data = json.loads(raw)
        if not isinstance(data, list):
            return []
        return [a for a in data if a.get("u") or a.get("p")]
    except Exception:
        return []


def enc_zip(files: dict, password: str):
    import pyzipper
    buf = io.BytesIO()
    with pyzipper.AESZipFile(buf, "w", compression=pyzipper.ZIP_DEFLATED,
                             encryption=pyzipper.WZ_AES) as zf:
        zf.setpassword(password.encode("utf-8"))
        for name, data in files.items():
            zf.writestr(name, data)
    buf.seek(0)
    return buf


# ---------------- 页面 ----------------
@app.route("/")
def index():
    if "uid" in session:
        return redirect(url_for("main"))
    return redirect(url_for("login"))


@app.route("/login", methods=["GET", "POST"])
def login():
    if request.method == "GET":
        if "uid" in session:
            return redirect(url_for("main"))
        return render_template("login.html", csrf=session.get("csrf"))
    username = (request.form.get("username") or "").strip()
    password = request.form.get("password") or ""
    ip = client_ip()
    locked, wait = is_locked(ip)
    if locked:
        return jsonify(ok=False, msg=f"尝试次数过多，请 {wait} 秒后再试"), 429
    if not username or not password:
        return jsonify(ok=False, msg="请输入用户名和密码"), 400
    users = q("SELECT * FROM users WHERE username=%s", (username,))
    if users and check_password_hash(users[0]["password_hash"], password):
        clear_fail(ip)
        remember = (request.form.get("remember") or "") in ("1", "true", "on")
        session.clear()
        session["uid"] = users[0]["id"]
        session["csrf"] = secrets.token_hex(16)
        session["last_seen"] = time.time()
        session["remember"] = 1 if remember else 0
        session.permanent = remember   # 勾选后按 30 天有效期写入 Cookie
        return jsonify(ok=True, msg="登录成功")
    record_fail(ip)
    return jsonify(ok=False, msg="用户名或密码错误"), 401


@app.route("/logout", methods=["POST"])
def logout():
    session.clear()
    return jsonify(ok=True, msg="已退出")


@app.route("/app")
@login_required
def main():
    u = get_user(session["uid"])
    return render_template("app.html", csrf=session.get("csrf"), user=u)


@app.route("/admin")
@admin_required
def admin_page():
    u = get_user(session["uid"])
    return render_template("admin.html", csrf=session.get("csrf"), user=u)


@app.route("/api/me")
@login_required
def api_me():
    u = get_user(session["uid"])
    return jsonify(ok=True, user={"id": u["id"], "username": u["username"],
                                  "is_admin": bool(u["is_admin"])})


# ---------------- 分类（文件夹） ----------------
@app.route("/api/folders", methods=["GET"])
@login_required
def api_folders():
    rows = q("SELECT id, name FROM folders WHERE user_id=%s ORDER BY id", (session["uid"],))
    return jsonify(ok=True, folders=rows)


@app.route("/api/folders", methods=["POST"])
@login_required
def api_folder_add():
    data = request.get_json(silent=True) or {}
    name = (data.get("name") or "").strip()[:100]
    if not name:
        return jsonify(ok=False, msg="分类名称不能为空"), 400
    try:
        q("INSERT INTO folders (user_id, name) VALUES (%s,%s)",
          (session["uid"], name), want_rows=False)
    except pymysql.err.IntegrityError:
        return jsonify(ok=False, msg="该分类已存在"), 400
    return jsonify(ok=True, msg="分类已创建")


@app.route("/api/folders/<int:fid>", methods=["DELETE"])
@login_required
def api_folder_del(fid):
    q("DELETE FROM folders WHERE id=%s AND user_id=%s", (fid, session["uid"]), want_rows=False)
    q("UPDATE memos SET folder_id=NULL WHERE folder_id=%s AND user_id=%s",
      (fid, session["uid"]), want_rows=False)
    return jsonify(ok=True, msg="分类已删除（其下备忘移入未分类）")


# ---------------- 备忘 ----------------
@app.route("/api/memos", methods=["GET"])
@login_required
def api_memos():
    fid = request.args.get("folder", type=int)
    kw = (request.args.get("q") or "").strip()
    sql = ("SELECT m.id, m.title, m.pass_hash, m.content, m.folder_id, m.created_at, m.updated_at, "
           "f.name AS folder_name FROM memos m LEFT JOIN folders f ON f.id=m.folder_id "
           "WHERE m.user_id=%s")
    args = [session["uid"]]
    if fid:
        sql += " AND m.folder_id=%s"
        args.append(fid)
    if kw:
        sql += " AND m.title LIKE %s"
        args.append("%" + kw + "%")
    sql += " ORDER BY m.updated_at DESC, m.id DESC"
    rows = q(sql, tuple(args))
    for r in rows:
        if r.get("pass_hash"):
            r["content"] = ""
            r["locked"] = 1
        else:
            r["locked"] = 0
    return jsonify(ok=True, memos=rows)


@app.route("/api/memos", methods=["POST"])
@login_required
def api_memo_add():
    data = request.get_json(silent=True) or {}
    title = (data.get("title") or "").strip()[:200]
    content = (data.get("content") or "").strip()
    folder_id = data.get("folder_id") or None
    if not title:
        return jsonify(ok=False, msg="标题不能为空"), 400
    if folder_id:
        if not q("SELECT id FROM folders WHERE id=%s AND user_id=%s", (folder_id, session["uid"])):
            return jsonify(ok=False, msg="分类不存在"), 400
    password = (data.get("password") or "").strip()
    ph = generate_password_hash(password) if password else None
    q("INSERT INTO memos (user_id, folder_id, title, content, pass_hash) VALUES (%s,%s,%s,%s,%s)",
      (session["uid"], folder_id, title, content, ph), want_rows=False)
    return jsonify(ok=True, msg="备忘已保存")


@app.route("/api/memos/<int:mid>", methods=["PUT"])
@login_required
def api_memo_update(mid):
    data = request.get_json(silent=True) or {}
    title = (data.get("title") or "").strip()[:200]
    content = (data.get("content") or "").strip()
    folder_id = data.get("folder_id") or None
    if not title:
        return jsonify(ok=False, msg="标题不能为空"), 400
    if folder_id:
        if not q("SELECT id FROM folders WHERE id=%s AND user_id=%s", (folder_id, session["uid"])):
            return jsonify(ok=False, msg="分类不存在"), 400
    cur = q("SELECT pass_hash FROM memos WHERE id=%s AND user_id=%s", (mid, session["uid"]))
    if not cur:
        return jsonify(ok=False, msg="备忘不存在"), 404
    password = (data.get("password") or "").strip()
    clear = bool(data.get("clear_password"))
    new_hash = cur[0]["pass_hash"]
    if password:
        new_hash = generate_password_hash(password)
    elif clear:
        new_hash = None
    q("UPDATE memos SET title=%s, content=%s, folder_id=%s, pass_hash=%s WHERE id=%s AND user_id=%s",
      (title, content, folder_id, new_hash, mid, session["uid"]), want_rows=False)
    return jsonify(ok=True, msg="已更新")


@app.route("/api/memos/<int:mid>", methods=["DELETE"])
@login_required
def api_memo_del(mid):
    q("DELETE FROM memos WHERE id=%s AND user_id=%s", (mid, session["uid"]), want_rows=False)
    return jsonify(ok=True, msg="已删除")


@app.route("/api/memos/<int:mid>/unlock", methods=["POST"])
@login_required
def api_memo_unlock(mid):
    """解锁单篇备忘：校验密码后返回正文"""
    data = request.get_json(silent=True) or {}
    pw = (data.get("password") or "").strip()
    rows = q("SELECT id, title, content, folder_id, pass_hash FROM memos WHERE id=%s AND user_id=%s",
             (mid, session["uid"]))
    if not rows:
        return jsonify(ok=False, msg="备忘不存在"), 404
    r = rows[0]
    if not r["pass_hash"]:
        return jsonify(ok=True, memo={"id": r["id"], "title": r["title"], "content": r["content"],
                                      "folder_id": r["folder_id"]})
    if not pw or not check_password_hash(r["pass_hash"], pw):
        return jsonify(ok=False, msg="密码错误，无法查看"), 403
    return jsonify(ok=True, memo={"id": r["id"], "title": r["title"], "content": r["content"],
                                  "folder_id": r["folder_id"]})


# ---------------- 密码本 ----------------
@app.route("/api/credentials", methods=["GET"])
@login_required
def api_credentials():
    kw = (request.args.get("q") or "").strip()
    sql = "SELECT id, name, website, category, is_public, accounts, note, created_at, updated_at FROM credentials WHERE (is_public=1 OR user_id=%s) ORDER BY (category=''), category, updated_at DESC, id DESC"
    rows = q(sql, (session["uid"],))
    uid = session["uid"]
    kw2 = kw.lower()
    res = []
    for r in rows:
        # 账号级过滤：仅返回公共账号 + 当前用户自己的账号
        accs = [a for a in dec_accounts(r.get("accounts"))
                if a.get("is_public") or a.get("user_id") == uid]
        if kw2:
            name = (r["name"] or "").lower()
            site = (r["website"] or "").lower()
            # 名称 / 网站 / 用户名 任一命中即保留
            if kw2 in name or kw2 in site or any(kw2 in (a.get("u") or "").lower() for a in accs):
                r["accounts"] = accs
                res.append(r)
        else:
            r["accounts"] = accs
            res.append(r)
    return jsonify(ok=True, credentials=res)


@app.route("/api/credentials/categories", methods=["GET"])
@login_required
def api_cred_categories():
    rows = q("SELECT DISTINCT category FROM credentials WHERE (is_public=1 OR user_id=%s) AND category<>'' ORDER BY category",
             (session["uid"],))
    return jsonify(ok=True, categories=[r["category"] for r in rows])


def _save_credentials(uid, cid, data):
    name = (data.get("name") or "").strip()[:200]
    website = (data.get("website") or "").strip()[:500]
    category = (data.get("category") or "").strip()[:64]
    note = (data.get("note") or "").strip()
    accounts = data.get("accounts") or []
    if not name:
        return None, "名称不能为空"
    cleaned = []
    for a in accounts:
        if not isinstance(a, dict):
            continue
        u = (a.get("u") or "").strip()
        p = (a.get("p") or "").strip()
        if u or p:
            cleaned.append({"u": u, "p": p,
                            "is_public": 1 if a.get("is_public") else 0,
                            "user_id": uid})
    if not cleaned:
        return None, "至少填写一组用户名和密码"
    rec_pub = 1 if any(a["is_public"] for a in cleaned) else 0
    return (name, website, category, cleaned, note, rec_pub), None


@app.route("/api/credentials", methods=["POST"])
@login_required
def api_cred_add():
    data = request.get_json(silent=True) or {}
    vals, err = _save_credentials(session["uid"], None, data)
    if err:
        return jsonify(ok=False, msg=err), 400
    q("INSERT INTO credentials (user_id, name, website, category, accounts, note, is_public) VALUES (%s,%s,%s,%s,%s,%s,%s)",
      (session["uid"], vals[0], vals[1], vals[2], enc_accounts(vals[3]), vals[4], vals[5]), want_rows=False)
    return jsonify(ok=True, msg="已保存")


@app.route("/api/credentials/<int:cid>", methods=["PUT"])
@login_required
def api_cred_update(cid):
    data = request.get_json(silent=True) or {}
    row = q("SELECT id, user_id, is_public, accounts FROM credentials WHERE id=%s", (cid,))
    if not row:
        return jsonify(ok=False, msg="记录不存在"), 404
    r0 = row[0]
    if not (r0["is_public"] or r0["user_id"] == session["uid"]):
        return jsonify(ok=False, msg="无权修改他人的私有记录"), 403
    vals, err = _save_credentials(session["uid"], cid, data)
    if err:
        return jsonify(ok=False, msg=err), 400
    # 合并：他人私有账号保留原样（当前用户看不到、改不了），公共账号与本人账号按提交更新
    old = dec_accounts(r0.get("accounts"))
    keep = [a for a in old if not a.get("is_public") and a.get("user_id") != session["uid"]]
    merged = keep + vals[3]
    rec_pub = 1 if any(a.get("is_public") for a in merged) else 0
    q("UPDATE credentials SET name=%s, website=%s, category=%s, accounts=%s, note=%s, is_public=%s WHERE id=%s",
      (vals[0], vals[1], vals[2], enc_accounts(merged), vals[4], rec_pub, cid), want_rows=False)
    return jsonify(ok=True, msg="已更新")


@app.route("/api/credentials/<int:cid>", methods=["DELETE"])
@login_required
def api_cred_del(cid):
    row = q("SELECT id, user_id, is_public, accounts FROM credentials WHERE id=%s", (cid,))
    if not row:
        return jsonify(ok=False, msg="记录不存在"), 404
    r0 = row[0]
    if not (r0["is_public"] or r0["user_id"] == session["uid"]):
        return jsonify(ok=False, msg="无权删除他人的私有记录"), 403
    old = dec_accounts(r0.get("accounts"))
    keep = [a for a in old if not a.get("is_public") and a.get("user_id") != session["uid"]]
    if keep:
        q("UPDATE credentials SET accounts=%s, is_public=0 WHERE id=%s",
          (enc_accounts(keep), cid), want_rows=False)
        return jsonify(ok=True, msg="已删除你可见的部分账号（他人私有账号保留）")
    q("DELETE FROM credentials WHERE id=%s", (cid,), want_rows=False)
    return jsonify(ok=True, msg="已删除")


# ---------------- 管理后台：用户管理 ----------------
@app.route("/api/users", methods=["GET"])
@admin_required
def api_users():
    return jsonify(ok=True, users=q("SELECT id, username, is_admin, created_at FROM users ORDER BY id"))


@app.route("/api/users", methods=["POST"])
@admin_required
def api_user_add():
    data = request.get_json(silent=True) or {}
    username = (data.get("username") or "").strip()[:64]
    password = data.get("password") or ""
    is_admin = 1 if data.get("is_admin") else 0
    if not re.fullmatch(r"[A-Za-z0-9_.\-@]{2,64}", username):
        return jsonify(ok=False, msg="用户名需为 2-64 位字母/数字/._-@"), 400
    if len(password) < 6:
        return jsonify(ok=False, msg="密码至少 6 位"), 400
    try:
        q("INSERT INTO users (username, password_hash, is_admin) VALUES (%s,%s,%s)",
          (username, generate_password_hash(password), is_admin), want_rows=False)
    except pymysql.err.IntegrityError:
        return jsonify(ok=False, msg="用户名已存在"), 400
    return jsonify(ok=True, msg="用户已创建")


@app.route("/api/users/<int:uid>", methods=["DELETE"])
@admin_required
def api_user_del(uid):
    if uid == session["uid"]:
        return jsonify(ok=False, msg="不能删除当前登录的账号"), 400
    q("DELETE FROM users WHERE id=%s", (uid,), want_rows=False)
    return jsonify(ok=True, msg="用户已删除")


@app.route("/api/users/<int:uid>/password", methods=["POST"])
@admin_required
def api_user_reset(uid):
    data = request.get_json(silent=True) or {}
    password = data.get("password") or ""
    if len(password) < 6:
        return jsonify(ok=False, msg="密码至少 6 位"), 400
    q("UPDATE users SET password_hash=%s WHERE id=%s",
      (generate_password_hash(password), uid), want_rows=False)
    return jsonify(ok=True, msg="密码已重置")


# ---------------- 管理后台：加密导出 ----------------
def build_excel_all():
    import openpyxl
    from openpyxl.styles import Font, PatternFill

    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "账号密码"
    ws.append(["序号", "名称", "分类", "网站", "用户名", "密码", "备注", "类型"])
    creds = q("SELECT * FROM credentials ORDER BY id")
    seq = 0
    for r in creds:
        accs = dec_accounts(r.get("accounts"))
        if not accs:
            seq += 1
            ws.append([seq, r["name"], r.get("category") or "", r["website"] or "",
                       "", "", r["note"] or "", "个人"])
        for a in accs:
            seq += 1
            typ = "公共" if a.get("is_public") else "个人"
            ws.append([seq, r["name"], r.get("category") or "", r["website"] or "",
                       a.get("u", ""), a.get("p", ""), r["note"] or "", typ])

    ws2 = wb.create_sheet("备忘录")
    ws2.append(["序号", "标题", "分类", "内容", "创建时间", "更新时间"])
    memos = q("SELECT m.*, f.name AS folder_name FROM memos m "
              "LEFT JOIN folders f ON f.id=m.folder_id ORDER BY m.id")
    seq2 = 0
    for m in memos:
        seq2 += 1
        ws2.append([
            seq2, m["title"], m.get("folder_name") or "", m["content"] or "",
            m["created_at"].strftime("%Y-%m-%d %H:%M") if m["created_at"] else "",
            m["updated_at"].strftime("%Y-%m-%d %H:%M") if m["updated_at"] else "",
        ])

    for sheet in (ws, ws2):
        for cell in sheet[1]:
            cell.font = Font(bold=True, color="FFFFFF")
            cell.fill = PatternFill("solid", fgColor="0F766E")
        for col in sheet.columns:
            w = max((len(str(c.value)) if c.value is not None else 0) for c in col)
            sheet.column_dimensions[col[0].column_letter].width = min(max(w * 1.7, 10), 48)
        sheet.freeze_panes = "A2"
    buf = io.BytesIO()
    wb.save(buf)
    buf.seek(0)
    return buf.getvalue()


def _export_password(data):
    password = (data.get("password") or "") if data else ""
    if len(password) < 4:
        return None, "请输入至少 4 位的导出加密密码"
    return password, None


@app.route("/api/admin/export/excel", methods=["POST"])
@admin_required
def api_export_excel():
    data = request.get_json(silent=True) or {}
    password, err = _export_password(data)
    if err:
        return jsonify(ok=False, msg=err), 400
    blob = build_excel_all()
    fname = "memovault_账号密码备忘_%s.xlsx" % datetime.now().strftime("%Y%m%d_%H%M")
    zipbuf = enc_zip({fname: blob}, password)
    return send_file(zipbuf, as_attachment=True,
                     download_name="memovault_export_%s.zip" % datetime.now().strftime("%Y%m%d_%H%M"),
                     mimetype="application/zip")


@app.route("/api/admin/export/db", methods=["POST"])
@admin_required
def api_export_db():
    data = request.get_json(silent=True) or {}
    password, err = _export_password(data)
    if err:
        return jsonify(ok=False, msg=err), 400
    env = dict(os.environ)
    env["MYSQL_PWD"] = CONFIG["db_password"]
    cmd = ["mysqldump", "--single-transaction", "--skip-lock-tables",
           "--default-character-set=utf8mb4",
           "-h", os.environ.get("MYSQL_HOST", "127.0.0.1"),
           "-P", os.environ.get("MYSQL_PORT", "3306"),
           "-u", CONFIG["db_user"], CONFIG["db_name"]]
    try:
        r = subprocess.run(cmd, capture_output=True, timeout=90, env=env)
    except Exception as ex:
        return jsonify(ok=False, msg="数据库导出失败: %s" % ex), 500
    if r.returncode != 0:
        return jsonify(ok=False, msg="数据库导出失败: %s" % r.stderr.decode("utf-8", "ignore")[:200]), 500
    fname = "memovault_db_%s.sql" % datetime.now().strftime("%Y%m%d_%H%M")
    zipbuf = enc_zip({fname: r.stdout}, password)
    return send_file(zipbuf, as_attachment=True,
                     download_name="memovault_db_%s.zip" % datetime.now().strftime("%Y%m%d_%H%M"),
                     mimetype="application/zip")


# ---------------- 管理后台：加密导入 ----------------
@app.route("/api/admin/import", methods=["POST"])
@admin_required
def api_admin_import():
    """上传导出的加密 ZIP（输入导出密码解密）后导入。
    支持两种备份：Excel（账号密码 + 备忘）与 SQL（完整数据库）。
    Excel 导入按「名称+网站+分类」合并同组多账号；类型列对应每个用户名的公共/个人；
    导入数据归当前管理员名下。
    """
    f = request.files.get("file")
    password = (request.form.get("password") or "").strip()
    if not f or not f.filename:
        return jsonify(ok=False, msg="请选择备份文件"), 400
    if len(password) < 4:
        return jsonify(ok=False, msg="解密密码至少 4 位"), 400
    try:
        import pyzipper
        with pyzipper.AESZipFile(io.BytesIO(f.read()), "r") as zf:
            zf.setpassword(password.encode("utf-8"))
            names = zf.namelist()
            files = {n: zf.read(n) for n in names}
    except Exception:
        return jsonify(ok=False, msg="解密失败：密码错误或文件不是有效备份"), 400

    xlsx = [n for n in files if n.lower().endswith(".xlsx")]
    sqls = [n for n in files if n.lower().endswith(".sql")]
    imported_creds = imported_memos = 0

    if xlsx:
        import openpyxl
        wb = openpyxl.load_workbook(io.BytesIO(files[xlsx[0]]))
        sn = next((s for s in ("账号密码", "账号") if s in wb.sheetnames), None)
        if sn:
            groups = {}
            for row in wb[sn].iter_rows(min_row=2, values_only=True):
                if not row or not row[0]:
                    continue
                name = str(row[1] or "").strip()
                if not name:
                    continue
                cat = str(row[2] or "").strip() if len(row) > 2 else ""
                site = str(row[3] or "").strip() if len(row) > 3 else ""
                u = str(row[4] or "").strip() if len(row) > 4 else ""
                p = str(row[5] or "") if len(row) > 5 else ""
                note = str(row[6] or "").strip() if len(row) > 6 else ""
                is_pub = 1 if (len(row) > 7 and str(row[7] or "").strip() == "公共") else 0
                key = (name, site, cat)
                g = groups.get(key)
                if not g:
                    g = {"name": name, "site": site, "cat": cat, "note": note, "accs": []}
                    groups[key] = g
                if u or p:
                    g["accs"].append({"u": u, "p": p, "is_public": is_pub})
            for g in groups.values():
                if not g["accs"]:
                    continue
                rec_pub = 1 if any(a["is_public"] for a in g["accs"]) else 0
                q("INSERT INTO credentials (user_id, name, website, category, accounts, note, is_public) "
                  "VALUES (%s,%s,%s,%s,%s,%s,%s)",
                  (session["uid"], g["name"], g["site"], g["cat"],
                   enc_accounts(g["accs"]), g["note"], rec_pub), want_rows=False)
                imported_creds += 1
        if "备忘录" in wb.sheetnames:
            for row in wb["备忘录"].iter_rows(min_row=2, values_only=True):
                if not row or not row[0]:
                    continue
                title = str(row[1] or "").strip()
                if not title:
                    continue
                folder_name = str(row[2] or "").strip() if len(row) > 2 else ""
                content = str(row[3] or "") if len(row) > 3 else ""
                fid = None
                if folder_name:
                    frow = q("SELECT id FROM folders WHERE user_id=%s AND name=%s",
                             (session["uid"], folder_name))
                    if frow:
                        fid = frow[0]["id"]
                    else:
                        q("INSERT INTO folders (user_id, name) VALUES (%s,%s)",
                          (session["uid"], folder_name), want_rows=False)
                        fid = q("SELECT id FROM folders WHERE user_id=%s AND name=%s",
                                (session["uid"], folder_name))[0]["id"]
                q("INSERT INTO memos (user_id, folder_id, title, content) VALUES (%s,%s,%s,%s)",
                  (session["uid"], fid, title, content), want_rows=False)
                imported_memos += 1
        return jsonify(ok=True,
                       msg="导入完成：账号密码 %d 条，备忘 %d 条" % (imported_creds, imported_memos))

    if sqls:
        env = dict(os.environ)
        env["MYSQL_PWD"] = CONFIG["db_password"]
        try:
            r = subprocess.run(
                ["mysql", "-h", os.environ.get("MYSQL_HOST", "127.0.0.1"),
                 "-P", os.environ.get("MYSQL_PORT", "3306"),
                 "-u", CONFIG["db_user"], CONFIG["db_name"]],
                input=files[sqls[0]], capture_output=True, timeout=180, env=env)
        except Exception as ex:
            return jsonify(ok=False, msg="SQL 导入失败: %s" % ex), 500
        if r.returncode != 0:
            return jsonify(ok=False, msg="SQL 导入失败: %s" % r.stderr.decode("utf-8", "ignore")[:200]), 400
        return jsonify(ok=True, msg="SQL 备份已导入，请刷新页面查看（可能覆盖同名表数据）")

    return jsonify(ok=False, msg="备份文件中未找到 .xlsx 或 .sql 文件"), 400


@app.errorhandler(404)
def e404(e):
    return jsonify(ok=False, msg="未找到"), 404


@app.errorhandler(500)
def e500(e):
    return jsonify(ok=False, msg="服务器内部错误"), 500


# ---------------- APP 版本检查（更新推送） ----------------
@app.route("/api/app/version")
def api_app_version():
    cfg = {}
    try:
        with open(os.path.join(BASE_DIR, "app_version.json"), encoding="utf-8") as f:
            cfg = json.load(f)
    except Exception:
        pass
    return jsonify(ok=True,
                   version_code=int(cfg.get("version_code", 1)),
                   version_name=cfg.get("version_name", "1.0.0"),
                   url=cfg.get("url", "/static/app-release.apk"),
                   msg=cfg.get("msg", ""))


if __name__ == "__main__":
    try:
        seed_admin()
    except Exception as ex:  # MySQL 未就绪时启动不崩溃，稍后重试
        print("seed_admin skipped:", ex)
    cert = os.path.join(BASE_DIR, "cert.pem")
    key = os.path.join(BASE_DIR, "key.pem")
    if os.path.exists(cert) and os.path.exists(key):
        app.run(host="0.0.0.0", port=8443, ssl_context=(cert, key), threaded=True)
    else:
        app.run(host="0.0.0.0", port=8443, threaded=True)
