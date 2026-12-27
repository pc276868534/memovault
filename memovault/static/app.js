const APP_BASE = '/MemoVault';
'use strict';
/* ===== MemoVault 主逻辑（备忘 + 密码本） ===== */

const CSRF = document.querySelector('meta[name="csrf"]').content;

/* ---------- 基础工具 ---------- */
async function api(url, opts = {}) {
  const init = { method: opts.method || 'GET', credentials: 'same-origin', headers: {} };
  if (opts.method && opts.method !== 'GET') {
    init.headers['Content-Type'] = 'application/json';
    init.headers['X-CSRF-Token'] = CSRF;
  }
  if (opts.body !== undefined) init.body = JSON.stringify(opts.body);
  const res = await fetch((url.charAt(0) === '/' ? APP_BASE + url : url), init);
  let data = null;
  try { data = await res.json(); } catch (e) { /* 非 JSON */ }
  if (!res.ok) {
    if (res.status === 401) { window.location.href = '/MemoVault/login'; return null; }
    throw new Error((data && data.msg) || ('请求失败 (' + res.status + ')'));
  }
  return data;
}

let toastTimer;
function toast(msg, ok = true) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.className = 'toast show ' + (ok ? '' : 'err');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.className = 'toast'; }, 2600);
}

function openModal(id) { document.getElementById(id).classList.add('open'); }
function closeModal(id) { document.getElementById(id).classList.remove('open'); }

function esc(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
}

function fmtTime(t) {
  if (!t) return '';
  const s = String(t).replace('T', ' ').slice(0, 16);
  return s;
}

/* 密码掩码与小眼睛图标（hidden=true 显示开眼，false 显示闭眼） */
const PW_MASK = '••••••••';
function eyeSvg(hidden) {
  const eye = '<path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8S1 12 1 12z"/><circle cx="12" cy="12" r="3"/>';
  const slash = '<path d="M4 4l16 16"/><path d="M4 20L20 4"/>';
  const body = hidden ? eye : eye + slash;
  return '<svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">' + body + '</svg>';
}

async function logout() {
  try { await api('/logout', { method: 'POST' }); } catch (e) { /* 忽略 */ }
  window.location.href = '/MemoVault/login';
}

/* ---------- 模式切换（平滑） ---------- */
function switchTab(name) {
  document.querySelectorAll('.tab-btn').forEach(b => b.classList.toggle('active', b.dataset.tab === name));
  document.querySelectorAll('.panel').forEach(p => p.classList.toggle('active', p.id === 'panel-' + name));
  if (name === 'memos') loadMemos();
  else if (name === 'creds') loadCreds();
}

/* ================= 备忘录 ================= */
let curFolder = null;

async function loadFolders() {
  try {
    const d = await api('/api/folders');
    const ul = document.getElementById('folderList');
    ul.innerHTML = '<li class="' + (curFolder === null ? 'active' : '') + '" onclick="pickFolder(null)"><span>全部备忘</span></li>' +
      d.folders.map(f =>
        '<li class="' + (curFolder === f.id ? 'active' : '') + '" onclick="pickFolder(' + f.id + ')">' +
        '<span>' + esc(f.name) + '</span>' +
        '<button class="fdel" title="删除分类" onclick="event.stopPropagation();delFolder(' + f.id + ')">✕</button></li>'
      ).join('');
    // 同步备忘弹窗的分类下拉
    const sel = document.getElementById('memoFolder');
    sel.innerHTML = '<option value="">未分类</option>' +
      d.folders.map(f => '<option value="' + f.id + '"' + (curFolder === f.id ? ' selected' : '') + '>' + esc(f.name) + '</option>').join('');
  } catch (e) { toast(e.message, false); }
}

function pickFolder(id) {
  curFolder = id;
  loadFolders();
  loadMemos();
}

async function addFolder() {
  const name = prompt('请输入分类名称：');
  if (name === null) return;
  const v = name.trim();
  if (!v) return;
  try {
    const d = await api('/api/folders', { method: 'POST', body: { name: v } });
    toast(d.msg);
    loadFolders();
  } catch (e) { toast(e.message, false); }
}

async function delFolder(id) {
  if (!confirm('确定删除该分类？其下备忘将移入「未分类」。')) return;
  try {
    const d = await api('/api/folders/' + id, { method: 'DELETE' });
    toast(d.msg);
    if (curFolder === id) curFolder = null;
    loadFolders();
    loadMemos();
  } catch (e) { toast(e.message, false); }
}

async function loadMemos() {
  const grid = document.getElementById('memoGrid');
  const kw = document.getElementById('memoSearch').value.trim();
  try {
    let url = '/api/memos?' + (curFolder ? 'folder=' + curFolder : '') + (kw ? '&q=' + encodeURIComponent(kw) : '');
    const d = await api(url);
    if (!d.memos.length) {
      grid.innerHTML = '<div class="empty-hint">还没有备忘，点击「新建备忘」开始记录</div>';
      return;
    }
    grid.innerHTML = d.memos.map(m =>
      '<div class="card' + (m.locked ? ' card-locked' : '') + '" onclick="' + (m.locked ? 'openMemoLock(' + m.id + ')' : 'editMemo(' + m.id + ')') + '" style="cursor:pointer">' +
        '<div class="card-top"><span class="card-title">' + esc(m.title) + '</span>' +
        (m.locked ? '<span style="display:inline-block;background:#fef3c7;color:#b45309;border:1px solid #fcd34d;border-radius:10px;padding:1px 8px;font-size:11px;margin-left:6px">🔒 已加密</span>' : '') +
        (m.folder_name ? '<span class="folder-chip">' + esc(m.folder_name) + '</span>' : '') + '</div>' +
        (m.locked
          ? '<div class="card-content" style="color:#b45309;font-style:italic">🔒 内容已加密，点击输入密码查看</div>'
          : (m.content ? '<div class="card-content">' + esc(m.content) + '</div>' : '')) +
        '<div class="card-foot"><span class="card-time">更新于 ' + fmtTime(m.updated_at) + ' · 点击查看</span></div>' +
      '</div>'
    ).join('');
  } catch (e) { grid.innerHTML = '<div class="empty-hint">' + esc(e.message) + '</div>'; }
}

function openMemoModal(memo) {
  document.getElementById('memoModalTitle').textContent = memo ? '编辑备忘' : '新建备忘';
  document.getElementById('memoId').value = memo ? memo.id : '';
  document.getElementById('memoTitle').value = memo ? memo.title : '';
  document.getElementById('memoContent').value = memo ? (memo.content || '') : '';
  document.getElementById('memoFolder').value = memo ? (memo.folder_id || '') : (curFolder || '');
  document.getElementById('memoDelBtn').style.display = memo ? 'inline-block' : 'none';
  document.getElementById('memoPassword').value = '';
  document.getElementById('memoClearPwd').checked = false;
  document.getElementById('memoPwdHint').textContent = memo && memo.locked
    ? '该备忘已加密：输入新密码可修改，留空保持不变'
    : '可选：设置独立密码，查看时需输入';
  openModal('modalMemo');
  document.getElementById('memoTitle').focus();
}

let curUnlockId = null;
function openMemoLock(id) {
  curUnlockId = id;
  document.getElementById('unlockPw').value = '';
  document.getElementById('unlockErr').hidden = true;
  openModal('modalUnlock');
  document.getElementById('unlockPw').focus();
}

async function doUnlock() {
  const pw = document.getElementById('unlockPw').value;
  const errEl = document.getElementById('unlockErr');
  if (!pw) { errEl.textContent = '请输入密码'; errEl.hidden = false; return; }
  try {
    const d = await api('/api/memos/' + curUnlockId + '/unlock', { method: 'POST', body: { password: pw } });
    if (!d.ok || !d.memo) { errEl.textContent = d.msg || '密码错误'; errEl.hidden = false; return; }
    closeModal('modalUnlock');
    const m = d.memo;
    openMemoModal({ id: m.id, title: m.title, content: m.content, folder_id: m.folder_id, locked: 1 });
  } catch (e) { errEl.textContent = e.message; errEl.hidden = false; }
}

async function editMemo(id) {
  try {
    const d = await api('/api/memos?q=' + encodeURIComponent(''));
    const m = d.memos.find(x => x.id === id);
    if (m) openMemoModal(m);
  } catch (e) { toast(e.message, false); }
}

async function saveMemo() {
  const id = document.getElementById('memoId').value;
  const body = {
    title: document.getElementById('memoTitle').value.trim(),
    content: document.getElementById('memoContent').value,
    folder_id: document.getElementById('memoFolder').value ? Number(document.getElementById('memoFolder').value) : null
  };
  const mpw = document.getElementById('memoPassword').value;
  if (mpw) body.password = mpw;
  if (document.getElementById('memoClearPwd').checked) body.clear_password = true;
  try {
    const d = id
      ? await api('/api/memos/' + id, { method: 'PUT', body })
      : await api('/api/memos', { method: 'POST', body });
    toast(d.msg);
    closeModal('modalMemo');
    loadMemos();
  } catch (e) { toast(e.message, false); }
}

async function delMemo(id) {
  if (!confirm('确定删除这条备忘？')) return;
  try {
    const d = await api('/api/memos/' + id, { method: 'DELETE' });
    toast(d.msg);
    closeModal('modalMemo');
    loadMemos();
  } catch (e) { toast(e.message, false); }
}

/* ================= 密码本 ================= */
let editingAccRows = 0;
let curCat = null;

async function loadCategoryList() {
  try {
    const d = await api('/api/credentials/categories');
    const dl = document.getElementById('categoryList');
    dl.innerHTML = d.categories.map(c => '<option value="' + esc(c) + '">').join('');
  } catch (e) { /* 分类列表加载失败不阻塞 */ }
}

async function loadCreds() {
  const grid = document.getElementById('credGrid');
  const kw = document.getElementById('credSearch').value.trim();
  try {
    const url = '/api/credentials' + (kw ? '?q=' + encodeURIComponent(kw) : '');
    const d = await api(url);
    const creds = d.credentials || [];
    if (!creds.length) {
      grid.innerHTML = '<div class="empty-hint">还没有账号记录，点击「新建记录」添加</div>';
      return;
    }
    // 按分类分组渲染（后端已按分类排序，未分类在前）
    let html = '<table class="cred-table"><thead><tr>' +
      '<th class="col-name">名称</th><th class="col-site">网站</th>' +
      '<th class="col-acc">用户名 / 密码</th><th class="col-note">备注</th>' +
      '</tr></thead><tbody>';
    let lastCat = '\u0000';
    creds.forEach(c => {
      const cat = c.category || '';
      if (cat !== lastCat) {
        html += '<tr class="cat-row"><td colspan="4">' +
          '<span class="cat-badge">' + esc(cat || '未分类') + '</span>' +
          '<span class="cat-count">' + creds.filter(x => (x.category || '') === cat).length + ' 条</span></td></tr>';
        lastCat = cat;
      }
      html += '<tr class="cred-row" onclick="editCred(' + c.id + ')" style="cursor:pointer" title="点击编辑">' +
        '<td class="col-name"><div class="cred-name">' + esc(c.name) + '</div></td>' +
        '<td class="col-site">' + (c.website ? '<a href="' + esc(safeUrl(c.website)) + '" target="_blank" rel="noopener">' + esc(c.website) + '</a>' : '') + '</td>' +
        '<td class="col-acc">' + accRowsHtml(c.accounts) + '</td>' +
        '<td class="col-note">' + (c.note ? '<div class="cred-note">' + esc(c.note) + '</div>' : '') + '</td>' +
      '</tr>';
    });
    grid.innerHTML = html + '</tbody></table>';
    loadCategoryList();
  } catch (e) { grid.innerHTML = '<div class="empty-hint">' + esc(e.message) + '</div>'; }
}

function safeUrl(u) {
  const s = String(u || '').trim();
  if (!s) return '';
  return /^https?:\/\//i.test(s) ? s : 'https://' + s;
}

function accRowsHtml(accounts) {
  if (!accounts || !accounts.length) return '<div class="acc-list"><div class="acc-row acc-u">（无账号）</div></div>';
  return '<div class="acc-list">' + accounts.map(a =>
    '<div class="acc-row">' +
      '<span class="acc-u">' + esc(a.u) + '</span>' +
      (a.is_public
        ? '<span class="acc-tag pub-tag" title="所有登录用户可见可编辑">公共</span>'
        : '<span class="acc-tag pri-tag" title="仅录入者本人可见">个人</span>') +
      '<span class="pw-field">' +
        '<input class="acc-p" type="text" readonly value="' + PW_MASK + '" data-pw="' + esc(a.p) + '" aria-label="密码">' +
        '<button type="button" class="eye-btn" title="显示/隐藏密码" onclick="togglePwField(this)">' + eyeSvg(true) + '</button>' +
      '</span>' +
    '</div>'
  ).join('') + '</div>';
}

function togglePwField(btn) {
  const input = btn.closest('.pw-field').querySelector('.acc-p');
  const nowHidden = input.value === PW_MASK;
  input.value = nowHidden ? (input.dataset.pw || '') : PW_MASK;
  btn.innerHTML = eyeSvg(nowHidden ? false : true);
}

function openCredModal(cred) {
  document.getElementById('credModalTitle').textContent = cred ? '编辑记录' : '新建记录';
  document.getElementById('credId').value = cred ? cred.id : '';
  document.getElementById('credName').value = cred ? cred.name : '';
  document.getElementById('credCategory').value = cred ? (cred.category || '') : (curCat || '');
  document.getElementById('credWebsite').value = cred ? (cred.website || '') : '';
  document.getElementById('credNote').value = cred ? (cred.note || '') : '';
  const box = document.getElementById('accRows');
  box.innerHTML = '';
  const accounts = cred ? (cred.accounts || []) : [{}];
  accounts.forEach(a => addAccRow(a.u || '', a.p || '', a.is_public));
  if (!accounts.length) addAccRow();
  document.getElementById('credDelBtn').style.display = cred ? 'inline-block' : 'none';
  loadCategoryList();
  openModal('modalCred');
  document.getElementById('credName').focus();
}

function addAccRow(u = '', p = '', isPublic = false) {
  const box = document.getElementById('accRows');
  const row = document.createElement('div');
  row.className = 'acc-row-edit';
  row.innerHTML =
    '<input type="text" class="acc-u-in" placeholder="用户名" value="' + esc(u) + '" maxlength="200">' +
    '<span class="pw-edit-wrap">' +
      '<input type="password" class="acc-p-in" placeholder="密码" value="' + esc(p) + '" maxlength="300" autocomplete="new-password">' +
      '<button type="button" class="eye-btn" title="显示/隐藏密码" onclick="togglePwInput(this)">' + eyeSvg(true) + '</button>' +
    '</span>' +
    '<label class="chk acc-pub-chk" title="勾选后所有登录用户可见可编辑，否则仅自己可见"><input type="checkbox" class="acc-pub-in"' + (isPublic ? ' checked' : '') + '> 公共</label>' +
    '<button type="button" class="rm" title="删除该组" onclick="this.parentElement.remove()">✕</button>';
  box.appendChild(row);
}

function togglePwInput(btn) {
  const input = btn.closest('.pw-edit-wrap').querySelector('.acc-p-in');
  const show = input.type === 'password';
  input.type = show ? 'text' : 'password';
  btn.innerHTML = eyeSvg(show ? false : true);
  input.focus();
}

async function saveCred() {
  const id = document.getElementById('credId').value;
  const accounts = [];
  document.querySelectorAll('#accRows .acc-row-edit').forEach(row => {
    accounts.push({
      u: row.querySelector('.acc-u-in').value.trim(),
      p: row.querySelector('.acc-p-in').value,
      is_public: row.querySelector('.acc-pub-in').checked
    });
  });
  const body = {
    name: document.getElementById('credName').value.trim(),
    category: document.getElementById('credCategory').value.trim(),
    website: document.getElementById('credWebsite').value.trim(),
    note: document.getElementById('credNote').value,
    accounts
  };
  try {
    const d = id
      ? await api('/api/credentials/' + id, { method: 'PUT', body })
      : await api('/api/credentials', { method: 'POST', body });
    toast(d.msg);
    closeModal('modalCred');
    loadCreds();
  } catch (e) { toast(e.message, false); }
}

async function editCred(id) {
  try {
    const d = await api('/api/credentials');
    const c = d.credentials.find(x => x.id === id);
    if (c) openCredModal(c);
  } catch (e) { toast(e.message, false); }
}

async function delCred(id) {
  if (!confirm('确定删除这条账号记录？')) return;
  try {
    const d = await api('/api/credentials/' + id, { method: 'DELETE' });
    toast(d.msg);
    closeModal('modalCred');
    loadCreds();
  } catch (e) { toast(e.message, false); }
}

/* ---------- 初始化 ---------- */
document.addEventListener('DOMContentLoaded', function () {
  document.querySelectorAll('.tab-btn').forEach(btn => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });
  let memoTimer, credTimer;
  document.getElementById('memoSearch').addEventListener('input', () => {
    clearTimeout(memoTimer);
    memoTimer = setTimeout(loadMemos, 300);
  });
  document.getElementById('credSearch').addEventListener('input', () => {
    clearTimeout(credTimer);
    credTimer = setTimeout(loadCreds, 300);
  });
  loadFolders();
  loadCreds();
});
