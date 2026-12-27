'use strict';
/* ===== MemoVault 管理后台逻辑 ===== */

let exportKind = null;   // 'excel' | 'db'
let resetUid = null;

async function loadUsers() {
  try {
    const d = await api('/MemoVault/api/users');
    const tbody = document.getElementById('userRows');
    tbody.innerHTML = d.users.map(u =>
      '<tr>' +
        '<td>' + u.id + '</td>' +
        '<td>' + esc(u.username) + '</td>' +
        '<td>' + (u.is_admin ? '<span class="admin-badge">管理员</span>' : '普通用户') + '</td>' +
        '<td>' + fmtTime(u.created_at) + '</td>' +
        '<td class="ops">' +
          '<button class="btn btn-ghost btn-sm" onclick="openReset(' + u.id + ')">重置密码</button>' +
          '<button class="btn btn-danger btn-sm" onclick="delUser(' + u.id + ', this)">删除</button>' +
        '</td>' +
      '</tr>'
    ).join('');
  } catch (e) { toast(e.message, false); }
}

async function addUser() {
  const username = document.getElementById('newUserName').value.trim();
  const password = document.getElementById('newUserPw').value;
  const is_admin = document.getElementById('newUserAdmin').checked;
  if (!username || !password) { toast('请填写用户名和密码', false); return; }
  try {
    const d = await api('/MemoVault/api/users', { method: 'POST', body: { username, password, is_admin } });
    toast(d.msg);
    document.getElementById('newUserName').value = '';
    document.getElementById('newUserPw').value = '';
    document.getElementById('newUserAdmin').checked = false;
    loadUsers();
  } catch (e) { toast(e.message, false); }
}

async function delUser(uid, btn) {
  if (!confirm('确定删除该用户？其备忘与账号记录将一并删除。')) return;
  btn.disabled = true;
  try {
    const d = await api('/MemoVault/api/users/' + uid, { method: 'DELETE' });
    toast(d.msg);
    loadUsers();
  } catch (e) { toast(e.message, false); btn.disabled = false; }
}

function openReset(uid) {
  resetUid = uid;
  document.getElementById('resetPw').value = '';
  openModal('modalReset');
}

async function doReset() {
  const password = document.getElementById('resetPw').value;
  if (!password) { toast('请输入新密码', false); return; }
  try {
    const d = await api('/MemoVault/api/users/' + resetUid + '/password', { method: 'POST', body: { password } });
    toast(d.msg);
    closeModal('modalReset');
  } catch (e) { toast(e.message, false); }
}

/* ---------- 加密导出 ---------- */
function exportExcel() {
  exportKind = 'excel';
  document.getElementById('exportModalTitle').textContent = '导出 Excel 备份';
  document.getElementById('exportPw').value = '';
  openModal('modalExport');
}

function exportDb() {
  exportKind = 'db';
  document.getElementById('exportModalTitle').textContent = '导出数据库（SQL）';
  document.getElementById('exportPw').value = '';
  openModal('modalExport');
}

async function doExport() {
  const password = document.getElementById('exportPw').value;
  if (password.length < 4) { toast('导出密码至少 4 位', false); return; }
  const btn = document.getElementById('exportOkBtn');
  btn.disabled = true;
  btn.textContent = '加密导出中…';
  try {
    const url = exportKind === 'excel' ? '/MemoVault/api/admin/export/excel' : '/MemoVault/api/admin/export/db';
    const res = await fetch(url, {
      method: 'POST', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': CSRF },
      body: JSON.stringify({ password })
    });
    if (!res.ok) {
      let msg = '导出失败 (' + res.status + ')';
      try { const d = await res.json(); if (d && d.msg) msg = d.msg; } catch (e) { /* ignore */ }
      throw new Error(msg);
    }
    const blob = await res.blob();
    const cd = res.headers.get('Content-Disposition') || '';
    const m = cd.match(/filename\*?=(?:UTF-8''|")?([^";]+)/i);
    const fname = m ? decodeURIComponent(m[1].replace(/"/g, '')) : 'memovault_export.zip';
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = fname;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
    toast('导出成功，文件已加密下载');
    closeModal('modalExport');
  } catch (e) { toast(e.message, false); }
  btn.disabled = false;
  btn.textContent = '加密并导出';
}

/* ---------- 加密导入 ---------- */
let importBusy = false;

function openImport() {
  document.getElementById('importFile').value = '';
  document.getElementById('importPw').value = '';
  openModal('modalImport');
}

async function doImport() {
  const file = document.getElementById('importFile').files[0];
  const password = document.getElementById('importPw').value;
  if (!file) { toast('请选择加密备份文件（.zip）', false); return; }
  if (password.length < 4) { toast('解密密码至少 4 位', false); return; }
  if (importBusy) return;
  importBusy = true;
  const btn = document.getElementById('importOkBtn');
  btn.disabled = true;
  btn.textContent = '解密导入中…';
  try {
    const fd = new FormData();
    fd.append('file', file);
    fd.append('password', password);
    const res = await fetch('/MemoVault/api/admin/import', {
      method: 'POST', credentials: 'same-origin',
      headers: { 'X-CSRF-Token': CSRF },
      body: fd
    });
    let d = null;
    try { d = await res.json(); } catch (e) { /* ignore */ }
    if (!res.ok) throw new Error((d && d.msg) || ('导入失败 (' + res.status + ')'));
    toast(d.msg);
    closeModal('modalImport');
  } catch (e) { toast(e.message, false); }
  btn.disabled = false;
  btn.textContent = '解密并导入';
  importBusy = false;
}

/* ---------- 初始化 ---------- */
document.addEventListener('DOMContentLoaded', loadUsers);
