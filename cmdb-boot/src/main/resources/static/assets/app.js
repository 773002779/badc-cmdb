/* CMDB console — dependency-free ES module SPA.
   Design goals: restrained business visual language, light/dark themes,
   server-enforced RBAC, and a "test before save" cloud onboarding flow. */

const API = '/api/v1';
const app = document.getElementById('app');
const toastRoot = document.getElementById('toast-root');
const modalRoot = document.getElementById('modal-root');

const state = {
  token: localStorage.getItem('cmdb.token'),
  user: null,
  types: null,
  providers: null,
  loggingIn: false,
};

/* ------------------------------------------------------------------ */
/* Utilities                                                           */
/* ------------------------------------------------------------------ */

const esc = (value) => String(value ?? '').replace(/[&<>"']/g, (c) => ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;',
}[c]));

const fmtInt = (n) => new Intl.NumberFormat('zh-CN').format(Number(n || 0));

const fmtTime = (iso, withSeconds = false) => {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', ...(withSeconds ? { second: '2-digit' } : {}),
  });
};

const relTime = (iso) => {
  if (!iso) return '—';
  const diff = Date.now() - new Date(iso).getTime();
  if (Number.isNaN(diff)) return '—';
  const abs = Math.abs(diff);
  const suffix = diff >= 0 ? '前' : '后';
  if (abs < 60e3) return `${Math.max(1, Math.round(abs / 1e3))} 秒${suffix}`;
  if (abs < 3600e3) return `${Math.round(abs / 60e3)} 分钟${suffix}`;
  if (abs < 864e5) return `${Math.round(abs / 3600e3)} 小时${suffix}`;
  return `${Math.round(abs / 864e5)} 天${suffix}`;
};

const shortHash = (hash) => (hash ? `${hash.slice(0, 8)}…${hash.slice(-4)}` : '—');

const fmtValue = (value) => {
  if (value === null || value === undefined) return '<span class="faint">—</span>';
  if (typeof value === 'object') return `<code class="mono">${esc(JSON.stringify(value))}</code>`;
  if (typeof value === 'boolean') return value ? '是' : '否';
  return esc(String(value));
};

const parseJsonSafe = (text) => {
  try { return JSON.parse(text); } catch { return text; }
};

const debounce = (fn, wait = 260) => {
  let t;
  return (...args) => { clearTimeout(t); t = setTimeout(() => fn(...args), wait); };
};

class ApiError extends Error {
  constructor(message, code, status, details) {
    super(message || '请求失败');
    this.code = code;
    this.status = status;
    this.details = details;
  }
}

async function api(path, { method = 'GET', body, query } = {}) {
  let url = API + path;
  if (query) {
    const params = new URLSearchParams();
    for (const [key, value] of Object.entries(query)) {
      if (value === undefined || value === null || value === '') continue;
      if (Array.isArray(value)) value.forEach((v) => params.append(key, v));
      else params.set(key, value);
    }
    const qs = params.toString();
    if (qs) url += (url.includes('?') ? '&' : '?') + qs;
  }
  const headers = { Accept: 'application/json' };
  if (state.token) headers.Authorization = `Bearer ${state.token}`;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(url, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  const data = text ? parseJsonSafe(text) : null;
  if (response.status === 401 && !path.startsWith('/auth/login')) {
    state.token = null;
    state.user = null;
    localStorage.removeItem('cmdb.token');
    showLogin('登录已过期，请重新登录');
    throw new ApiError('登录已过期', 'CMDB-4010', 401, data);
  }
  if (!response.ok) {
    throw new ApiError(data?.message || `请求失败 (HTTP ${response.status})`,
      data?.code, response.status, data);
  }
  return data;
}

async function downloadFile(path, filename) {
  const headers = { Accept: '*/*' };
  if (state.token) headers.Authorization = `Bearer ${state.token}`;
  const response = await fetch(API + path, { headers });
  if (!response.ok) {
    toast(`导出失败 (HTTP ${response.status})`, 'err');
    return;
  }
  const blob = await response.blob();
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 2000);
}

function toast(message, type = 'info', title) {
  const node = document.createElement('div');
  node.className = `toast ${type}`;
  const iconName = type === 'ok' ? 'check-circle' : type === 'err' ? 'alert-circle' : 'info';
  node.innerHTML = `${ic(iconName, 17)}<div class="toast-body">
      ${title ? `<strong>${esc(title)}</strong><br>` : ''}${esc(message)}</div>`;
  toastRoot.appendChild(node);
  setTimeout(() => {
    node.style.opacity = '0';
    node.style.transform = 'translateY(6px)';
    node.style.transition = 'all .2s';
    setTimeout(() => node.remove(), 220);
  }, type === 'err' ? 5200 : 3200);
}

function closeModal() {
  modalRoot.innerHTML = '';
  document.body.style.overflow = '';
}

function openModal(html, { wide = false, onClose } = {}) {
  modalRoot.innerHTML = `<div class="modal-backdrop">
      <div class="modal ${wide ? 'wide' : ''}" role="dialog" aria-modal="true">${html}</div>
    </div>`;
  document.body.style.overflow = 'hidden';
  const backdrop = modalRoot.firstElementChild;
  backdrop.addEventListener('mousedown', (event) => {
    if (event.target === backdrop) { closeModal(); onClose?.(); }
  });
  const onKey = (event) => {
    if (event.key === 'Escape') { closeModal(); document.removeEventListener('keydown', onKey); onClose?.(); }
  };
  document.addEventListener('keydown', onKey);
  modalRoot.querySelectorAll('[data-close]').forEach((btn) => btn.addEventListener('click', () => {
    closeModal(); onClose?.();
  }));
  return modalRoot.firstElementChild;
}

function confirmDialog({ title, message, confirmText = '确认', danger = false }) {
  return new Promise((resolve) => {
    const modal = openModal(`
      <div class="modal-head">
        <div>
          <h3>${esc(title)}</h3>
          <p>${esc(message)}</p>
        </div>
        <button class="icon-btn" data-close>${ic('x', 18)}</button>
      </div>
      <div class="modal-foot">
        <div class="spacer"></div>
        <button class="btn" data-no>取消</button>
        <button class="btn ${danger ? 'btn-danger' : 'btn-primary'}" data-yes>${esc(confirmText)}</button>
      </div>`);
    const done = (value) => { closeModal(); resolve(value); };
    modal.querySelector('[data-no]').addEventListener('click', () => done(false));
    modal.querySelector('[data-yes]').addEventListener('click', () => done(true));
  });
}

/* ------------------------------------------------------------------ */
/* Icons                                                               */
/* ------------------------------------------------------------------ */

const ICONS = {
  overview: '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>',
  server: '<rect x="3" y="4" width="18" height="7" rx="2"/><rect x="3" y="13" width="18" height="7" rx="2"/><path d="M7 7.5h.01M7 16.5h.01"/>',
  topology: '<circle cx="5" cy="6" r="2"/><circle cx="19" cy="6" r="2"/><circle cx="12" cy="18" r="2"/><path d="M7 6h10M6 8l5 8M18 8l-5 8"/>',
  layers: '<path d="m12 2 9 5-9 5-9-5 9-5Z"/><path d="m3 12 9 5 9-5"/><path d="m3 17 9 5 9-5"/>',
  cloud: '<path d="M17.5 19a4.5 4.5 0 0 0 .5-8.97A6 6 0 0 0 6.3 9.2 4 4 0 0 0 7 17.9"/><path d="M12 12v7"/>',
  shield: '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10Z"/><path d="m9 12 2 2 4-4"/>',
  terminal: '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="m7 9 3 3-3 3M13 15h4"/>',
  search: '<circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>',
  moon: '<path d="M21 12.8A8.5 8.5 0 1 1 11.2 3 6.6 6.6 0 0 0 21 12.8Z"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  refresh: '<path d="M21 12a9 9 0 1 1-2.6-6.4M21 3v6h-6"/>',
  logout: '<path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><path d="m16 17 5-5-5-5M21 12H9"/>',
  x: '<path d="M18 6 6 18M6 6l12 12"/>',
  check: '<path d="m20 6-11 11-5-5"/>',
  'check-circle': '<circle cx="12" cy="12" r="9"/><path d="m8.5 12.5 2.5 2.5 4.5-5"/>',
  'alert-circle': '<circle cx="12" cy="12" r="9"/><path d="M12 8v5M12 16.5h.01"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5M12 7.5h.01"/>',
  play: '<path d="m7 4 13 8-13 8V4Z"/>',
  trash: '<path d="M3 6h18M8 6V4h8v2M6 6l1 15h10l1-15"/><path d="M10 11v6M14 11v6"/>',
  edit: '<path d="M12 20h9"/><path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z"/>',
  copy: '<rect x="9" y="9" width="12" height="12" rx="2"/><path d="M5 15V5a2 2 0 0 1 2-2h10"/>',
  arrowRight: '<path d="M5 12h14M13 6l6 6-6 6"/>',
  arrowLeft: '<path d="M19 12H5M11 18l-6-6 6-6"/>',
  chevronDown: '<path d="m6 9 6 6 6-6"/>',
  menu: '<path d="M3 6h18M3 12h18M3 18h18"/>',
  lock: '<rect x="4" y="10" width="16" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3"/>',
  activity: '<path d="M3 12h4l3 8 4-16 3 8h4"/>',
  database: '<ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v6c0 1.7 3.6 3 8 3s8-1.3 8-3V5"/><path d="M4 11v6c0 1.7 3.6 3 8 3s8-1.3 8-3v-6"/>',
  link: '<path d="M10 13a5 5 0 0 0 7 0l2-2a5 5 0 0 0-7-7l-1 1"/><path d="M14 11a5 5 0 0 0-7 0l-2 2a5 5 0 0 0 7 7l1-1"/>',
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  download: '<path d="M12 3v12M7 10l5 5 5-5"/><path d="M4 21h16"/>',
  user: '<circle cx="12" cy="8" r="4"/><path d="M4 21c1.5-4 4.5-6 8-6s6.5 2 8 6"/>',
  globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18 14 14 0 0 1 0-18Z"/>',
  box: '<path d="m21 8-9-5-9 5 9 5 9-5Z"/><path d="M3 8v8l9 5 9-5V8"/><path d="M12 13v8"/>',
};

function ic(name, size = 18) {
  return `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none"
    stroke="currentColor" stroke-width="1.7" stroke-linecap="round"
    stroke-linejoin="round" aria-hidden="true">${ICONS[name] || ICONS.info}</svg>`;
}

/* ------------------------------------------------------------------ */
/* Theme                                                               */
/* ------------------------------------------------------------------ */

const THEME_KEY = 'cmdb.theme';

function applyTheme() {
  const stored = localStorage.getItem(THEME_KEY);
  const preferDark = window.matchMedia?.('(prefers-color-scheme: dark)').matches;
  const theme = stored || (preferDark ? 'dark' : 'light');
  document.documentElement.dataset.theme = theme;
  return theme;
}

function toggleTheme() {
  const next = document.documentElement.dataset.theme === 'dark' ? 'light' : 'dark';
  document.documentElement.dataset.theme = next;
  localStorage.setItem(THEME_KEY, next);
  const btn = document.getElementById('theme-toggle');
  if (btn) btn.innerHTML = ic(next === 'dark' ? 'sun' : 'moon', 18);
}

/* ------------------------------------------------------------------ */
/* Authentication                                                      */
/* ------------------------------------------------------------------ */

function can(permission) {
  if (!state.user) return false;
  const perms = state.user.permissions || [];
  return perms.includes('*') || perms.includes(permission);
}

function showLogin(message) {
  app.innerHTML = `
    <div class="login-wrap">
      <section class="login-art">
        <div class="login-brand">
          <span class="brand-mark">${ic('box', 20)}</span>
          <span>CMDB · 配置管理平台</span>
        </div>
        <div class="login-copy">
          <h1>让每一份配置<br>都有据可查</h1>
          <p>统一纳管云上云下资源，自动发现、关系拓扑、变更审计与动态 Inventory，
             为稳定性治理提供可信的配置底座。</p>
          <div class="login-points">
            <div class="login-point"><strong>100k+</strong>CI 容量验证</div>
            <div class="login-point"><strong>&lt;200ms</strong>点查 P95</div>
            <div class="login-point"><strong>可追溯</strong>哈希链审计</div>
          </div>
        </div>
        <div class="login-art-foot">CMDB Platform · M1 Foundation</div>
      </section>
      <section class="login-panel">
        <div class="login-card">
          <h2>登录控制台</h2>
          <p>使用平台账号访问配置数据与治理能力。</p>
          <form id="login-form">
            <div class="field">
              <label for="username">用户名</label>
              <input id="username" name="username" autocomplete="username" placeholder="请输入用户名" required>
            </div>
            <div class="field">
              <label for="password">密码</label>
              <input id="password" name="password" type="password" autocomplete="current-password" placeholder="请输入密码" required>
            </div>
            <div class="login-error" id="login-error">${esc(message || '')}</div>
            <button class="btn btn-primary" type="submit" id="login-submit">${ic('arrowRight', 17)} 登录</button>
          </form>
          <div class="login-hint">
            演示账号：<code>admin / admin123</code>（管理员）·
            <code>operator / operator123</code>（运维）·
            <code>viewer / viewer123</code>（只读）
          </div>
        </div>
      </section>
    </div>`;

  const form = document.getElementById('login-form');
  form.addEventListener('keydown', (event) => {
    // IAB/Chromium does not always perform implicit submission from a text
    // input; make Enter deterministic for the login form.
    if (event.key === 'Enter' && event.target instanceof HTMLInputElement) {
      event.preventDefault();
      form.requestSubmit();
    }
  });
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    const button = document.getElementById('login-submit');
    const error = document.getElementById('login-error');
    error.classList.remove('show');
    button.disabled = true;
    button.innerHTML = `<span class="spinner"></span> 登录中`;
    try {
      const result = await api('/auth/login', {
        method: 'POST',
        body: {
          username: form.username.value.trim(),
          password: form.password.value,
        },
      });
      state.token = result.token;
      state.user = result.user;
      localStorage.setItem('cmdb.token', result.token);
      await loadTypes();
      shell();
      route();
    } catch (e) {
      error.textContent = e.message || '登录失败';
      error.classList.add('show');
    } finally {
      button.disabled = false;
      button.innerHTML = `${ic('arrowRight', 17)} 登录`;
    }
  });
}

async function loadTypes() {
  try {
    state.types = await api('/models/types');
  } catch {
    state.types = [];
  }
}

async function boot() {
  applyTheme();
  try {
    if (state.token) {
      state.user = await api('/auth/me');
    } else {
      // Security-disabled deployments answer /auth/me with a local principal.
      state.user = await api('/auth/me');
    }
    await loadTypes();
    shell();
    route();
  } catch {
    state.token = null;
    localStorage.removeItem('cmdb.token');
    showLogin();
  }
}

/* ------------------------------------------------------------------ */
/* Shell and routing                                                   */
/* ------------------------------------------------------------------ */

const NAV = [
  { group: '工作台', items: [
    { key: 'overview', label: '总览', icon: 'overview', perm: 'dashboard:read' },
    { key: 'cis', label: '配置项', icon: 'server', perm: 'ci:read' },
    { key: 'services', label: '服务目录', icon: 'layers', perm: 'svc:read' },
  ] },
  { group: '关系视图', items: [
    { key: 'topology', label: '拓扑', icon: 'topology', perm: 'ci:read' },
  ] },
  { group: '治理', items: [
    { key: 'quality', label: '质量看板', icon: 'check-circle', perm: 'quality:read' },
    { key: 'governance', label: '治理任务', icon: 'check', perm: 'quality:read' },
    { key: 'models', label: '模型管理', icon: 'layers', perm: 'model:read' },
    { key: 'discovery', label: '云采集', icon: 'cloud', perm: 'discovery:read' },
  ] },
  { group: '系统', items: [
    { key: 'audit', label: '审计日志', icon: 'shield', perm: 'audit:read' },
    { key: 'inventory', label: 'Inventory', icon: 'terminal', perm: 'inventory:read' },
  ] },
];

const TITLES = {
  overview: ['总览', '配置数据的整体健康度与最近变更'],
  cis: ['配置项', '检索、查看与维护 CI 资产'],
  services: ['服务目录', '业务线、系统、应用与服务的分层视图'],
  quality: ['质量看板', '规则命中、质量评分与闭环情况'],
  governance: ['治理任务', '问题闭环、SLA 跟踪与来源冲突仲裁'],
  topology: ['关系拓扑', '从任意 CI 出发探索依赖与影响范围'],
  models: ['模型管理', 'CI 类型、属性与关系类型的元模型'],
  discovery: ['云采集', '云账号、采集任务与运行记录'],
  audit: ['审计日志', '哈希链校验的不可抵赖变更记录'],
  inventory: ['Inventory', 'Ansible 动态主机清单'],
};

function shell() {
  const initials = (state.user?.display_name || state.user?.username || 'U').slice(0, 2).toUpperCase();
  const theme = document.documentElement.dataset.theme;
  app.innerHTML = `
    <div class="layout">
      <aside class="sidebar" id="sidebar">
        <div class="brand">
          <span class="brand-mark">${ic('box', 20)}</span>
          <div>
            <div class="brand-name">CMDB</div>
            <div class="brand-sub">Configuration Data</div>
          </div>
        </div>
        <nav class="nav">
          ${NAV.map((section) => {
            const items = section.items.filter((item) => can(item.perm));
            if (!items.length) return '';
            return `<div class="nav-group">
              <div class="nav-title">${section.group}</div>
              ${items.map((item) => `
                <div class="nav-item" data-nav="${item.key}">
                  ${ic(item.icon, 17)}<span>${item.label}</span>
                </div>`).join('')}
            </div>`;
          }).join('')}
        </nav>
        <div class="sidebar-foot">
          <div class="user-card">
            <span class="avatar">${esc(initials)}</span>
            <div style="min-width:0">
              <div class="user-name">${esc(state.user?.display_name || state.user?.username)}</div>
              <div class="user-role">${esc((state.user?.roles || []).join(' / ') || '本地开发')}</div>
            </div>
            <button class="icon-btn" id="logout" title="退出登录">${ic('logout', 17)}</button>
          </div>
        </div>
      </aside>
      <div class="mobile-backdrop" id="mobile-backdrop"></div>
      <div class="main">
        <header class="topbar">
          <button class="icon-btn sidebar-toggle" id="sidebar-toggle">${ic('menu', 19)}</button>
          <div class="topbar-title">
            <h1 id="page-title">总览</h1>
            <p id="page-subtitle">配置数据的整体健康度与最近变更</p>
          </div>
          <div class="topbar-actions">
            <div class="global-search">
              ${ic('search', 16)}
              <input id="global-search" placeholder="搜索 CI 名称 / IP…" aria-label="全局搜索">
            </div>
            <button class="icon-btn" id="theme-toggle" title="切换明暗主题">
              ${ic(theme === 'dark' ? 'sun' : 'moon', 18)}
            </button>
          </div>
        </header>
        <main class="page" id="page"></main>
      </div>
    </div>`;

  document.querySelectorAll('[data-nav]').forEach((node) => node.addEventListener('click', () => {
    location.hash = `#/${node.dataset.nav}`;
    closeSidebar();
  }));
  document.getElementById('theme-toggle').addEventListener('click', toggleTheme);
  document.getElementById('logout').addEventListener('click', logout);
  document.getElementById('sidebar-toggle').addEventListener('click', () => {
    const sidebar = document.getElementById('sidebar');
    if (sidebar?.classList.contains('open')) closeSidebar();
    else openSidebar();
  });
  document.getElementById('mobile-backdrop').addEventListener('click', closeSidebar);
  const search = document.getElementById('global-search');
  search.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && search.value.trim()) {
      location.hash = `#/cis?q=${encodeURIComponent(search.value.trim())}`;
      search.value = '';
    }
  });
  window.addEventListener('hashchange', route);
}

function openSidebar() {
  document.getElementById('sidebar')?.classList.add('open');
  document.getElementById('mobile-backdrop')?.classList.add('show');
}

function closeSidebar() {
  document.getElementById('sidebar')?.classList.remove('open');
  document.getElementById('mobile-backdrop')?.classList.remove('show');
}

async function logout() {
  try { await api('/auth/logout', { method: 'POST' }); } catch { /* stateless */ }
  state.token = null;
  state.user = null;
  localStorage.removeItem('cmdb.token');
  location.hash = '';
  location.reload();
}

function setHeading(key, extra) {
  const [title, subtitle] = TITLES[key] || ['CMDB', ''];
  const titleNode = document.getElementById('page-title');
  const subtitleNode = document.getElementById('page-subtitle');
  if (titleNode) titleNode.textContent = extra?.title || title;
  if (subtitleNode) subtitleNode.textContent = extra?.subtitle || subtitle;
  document.title = `${extra?.title || title} · CMDB`;
  document.querySelectorAll('[data-nav]').forEach((node) => {
    node.classList.toggle('active', node.dataset.nav === key);
  });
}

function parseHash() {
  const raw = location.hash.replace(/^#/, '') || '/overview';
  const [path, qs] = raw.split('?');
  const parts = path.split('/').filter(Boolean);
  return { parts, query: new URLSearchParams(qs || '') };
}

function pageNode() {
  return document.getElementById('page');
}

async function route() {
  if (!state.user) return;
  const { parts, query } = parseHash();
  const key = parts[0] || 'overview';
  const page = pageNode();
  if (!page) return;
  page.classList.remove('page-enter');
  void page.offsetWidth;
  page.classList.add('page-enter');
  closeSidebar();
  try {
    switch (key) {
      case 'overview': setHeading('overview'); await viewOverview(page); break;
      case 'cis':
        if (parts[1]) { setHeading('cis', { title: 'CI 详情', subtitle: '属性、关系与变更历史' }); await viewCiDetail(page, parts[1]); }
        else { setHeading('cis'); await viewCis(page, query); }
        break;
      case 'topology': setHeading('topology'); await viewTopology(page, query); break;
      case 'services':
        if (parts[1]) { setHeading('services', { title: '服务蓝图', subtitle: '分层归属、运行资源与完整度缺口' }); await viewServiceDetail(page, parts[1]); }
        else { setHeading('services'); await viewServices(page, query); }
        break;
      case 'quality': setHeading('quality'); await viewQuality(page, query); break;
      case 'governance': setHeading('governance'); await viewGovernance(page, query); break;
      case 'models': setHeading('models'); await viewModels(page); break;
      case 'discovery': setHeading('discovery'); await viewDiscovery(page); break;
      case 'audit': setHeading('audit'); await viewAudit(page); break;
      case 'inventory': setHeading('inventory'); await viewInventory(page); break;
      default: setHeading('overview'); await viewOverview(page);
    }
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) return;
    page.innerHTML = `<div class="card card-pad">
      <div class="empty">${ic('alert-circle', 30)}
        <h4>页面加载失败</h4>
        <p>${esc(e.message || '未知错误')}</p>
      </div>
    </div>`;
  }
}

/* ------------------------------------------------------------------ */
/* Shared fragments                                                    */
/* ------------------------------------------------------------------ */

const STATUS_LABELS = {
  in_use: '在用', offline: '离线', maintenance: '维护中', retired: '已退役',
  running: '运行中', stopped: '已停止', error: '异常', ready: 'Ready',
  success: '成功', partial: '部分成功', failed: '失败', active: '启用',
  missing: '缺失', pending: '待处理', unknown: '未知',
};

const STATUS_TONE = {
  in_use: 'green', running: 'green', ready: 'green', success: 'green', active: 'green',
  offline: 'muted', stopped: 'muted', retired: 'muted',
  maintenance: 'amber', partial: 'amber', pending: 'amber',
  error: 'red', failed: 'red', missing: 'red',
};

function statusBadge(status) {
  const tone = STATUS_TONE[status] || 'muted';
  const label = STATUS_LABELS[status] || status || '—';
  return `<span class="badge ${tone}"><i class="dot"></i>${esc(label)}</span>`;
}

const TYPE_TONES = ['blue', 'green', 'amber', 'muted'];

function typeBadge(type) {
  const index = Array.from(String(type || '')).reduce((sum, ch) => sum + ch.charCodeAt(0), 0)
    % TYPE_TONES.length;
  return `<span class="badge ${TYPE_TONES[index]}">${esc(type || '—')}</span>`;
}

function typeLabel(code) {
  return state.types?.find((t) => t.code === code)?.name || code || '—';
}

function typeDetail(code) {
  return api(`/models/types/${encodeURIComponent(code)}`);
}

function emptyState(title, description, iconName = 'box') {
  return `<div class="empty">${ic(iconName, 30)}<h4>${esc(title)}</h4><p>${esc(description || '')}</p></div>`;
}

function loadingState(text = '加载中') {
  return `<div class="card"><div class="loading-card"><span class="spinner"></span>${esc(text)}</div></div>`;
}

function tagsHtml(tags) {
  const entries = Object.entries(tags || {});
  if (!entries.length) return '<span class="faint">无标签</span>';
  return `<div class="tag-list">${entries.map(([k, v]) =>
    `<span class="chip key">${esc(k)}<span class="muted">:${esc(v)}</span></span>`).join('')}</div>`;
}

/* ------------------------------------------------------------------ */
/* Overview                                                            */
/* ------------------------------------------------------------------ */

async function viewOverview(page) {
  page.innerHTML = loadingState('正在汇总配置数据');
  const data = await api('/dashboard/overview');
  const counts = data.counts || {};
  const statusColors = {
    in_use: '#2f6fed', offline: '#94a3b8', maintenance: '#d99a2b',
    retired: '#ef7d7d', unknown: '#cbd5e1',
  };
  const statuses = data.by_status || [];
  const total = statuses.reduce((sum, row) => sum + Number(row.count), 0) || 1;
  let offset = 0;
  const radius = 62;
  const circumference = 2 * Math.PI * radius;
  const segments = statuses.map((row) => {
    const length = (Number(row.count) / total) * circumference;
    const seg = `<circle cx="74" cy="74" r="${radius}" fill="none"
      stroke="${statusColors[row.status] || '#cbd5e1'}" stroke-width="16"
      stroke-dasharray="${Math.max(length - 2, 0)} ${circumference}"
      stroke-dashoffset="${-offset}" stroke-linecap="round"></circle>`;
    offset += length;
    return seg;
  }).join('');

  const types = data.by_type || [];
  const maxType = Math.max(...types.map((row) => Number(row.count)), 1);
  const recent = data.recent || [];
  const runs = data.collect_runs || [];

  page.innerHTML = `
    <div class="kpi-grid">
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">CI 总量</span>
          <span class="kpi-icon">${ic('server', 17)}</span></div>
        <div class="kpi-value">${fmtInt(counts.total_cis)}</div>
        <div class="kpi-foot"><span class="up">${fmtInt(counts.updated_24h)}</span> 条在 24 小时内变更</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">活跃关系</span>
          <span class="kpi-icon">${ic('link', 17)}</span></div>
        <div class="kpi-value">${fmtInt(counts.relations)}</div>
        <div class="kpi-foot">拓扑与影响分析的数据基础</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">云账号</span>
          <span class="kpi-icon">${ic('cloud', 17)}</span></div>
        <div class="kpi-value">${fmtInt(counts.cloud_accounts)}</div>
        <div class="kpi-foot"><a href="#/discovery" class="muted">管理采集接入 →</a></div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">平均质量分</span>
          <span class="kpi-icon">${ic('activity', 17)}</span></div>
        <div class="kpi-value">${fmtInt(counts.avg_quality)}</div>
        <div class="kpi-foot">基于完整度与权威源置信度</div>
      </div>
    </div>

    <div class="grid grid-2" style="margin-top:18px">
      <section class="card">
        <div class="card-head"><div><h3>状态分布</h3><p>按 CI 生命周期状态</p></div></div>
        <div class="card-body">
          <div class="donut-wrap">
            <div class="donut">
              <svg width="148" height="148" viewBox="0 0 148 148">
                <circle cx="74" cy="74" r="${radius}" fill="none" stroke="var(--surface-3)" stroke-width="16"></circle>
                ${segments}
              </svg>
              <div class="donut-center"><strong>${fmtInt(counts.total_cis)}</strong><span>CI</span></div>
            </div>
            <div class="legend">
              ${statuses.length ? statuses.map((row) => `
                <div class="legend-row">
                  <span class="swatch" style="background:${statusColors[row.status] || '#cbd5e1'}"></span>
                  <span>${esc(STATUS_LABELS[row.status] || row.status)}</span>
                  <span class="count">${fmtInt(row.count)}</span>
                </div>`).join('') : '<span class="faint">暂无数据</span>'}
            </div>
          </div>
        </div>
      </section>

      <section class="card">
        <div class="card-head"><div><h3>类型 Top ${types.length}</h3><p>配置项数量最多的类型</p></div></div>
        <div class="card-body">
          <div class="bars">
            ${types.length ? types.map((row) => `
              <div class="bar-row">
                <span class="name" title="${esc(row.name || row.type)}">${esc(row.name || row.type)}</span>
                <span class="bar-track"><span class="bar-fill" style="width:${Math.max(3, Number(row.count) / maxType * 100)}%"></span></span>
                <span class="value">${fmtInt(row.count)}</span>
              </div>`).join('') : '<span class="faint">暂无数据</span>'}
          </div>
        </div>
      </section>
    </div>

    <div class="grid grid-2" style="margin-top:18px">
      <section class="card">
        <div class="card-head"><div><h3>最近变更</h3><p>按更新时间倒序</p></div>
          <div class="spacer"></div><a class="btn btn-sm" href="#/cis">全部配置项</a></div>
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>名称</th><th>类型</th><th>状态</th><th>更新时间</th></tr></thead>
            <tbody>
              ${recent.length ? recent.map((ci) => `
                <tr class="clickable" data-ci="${esc(ci.id)}">
                  <td class="primary-cell">${esc(ci.name)}</td>
                  <td>${typeBadge(ci.type)}</td>
                  <td>${statusBadge(ci.status)}</td>
                  <td class="muted nowrap">${relTime(ci.updated_at)}</td>
                </tr>`).join('') : `<tr><td colspan="4">${emptyState('暂无配置项', '通过云采集或手工创建 CI', 'server')}</td></tr>`}
            </tbody>
          </table>
        </div>
      </section>

      <section class="card">
        <div class="card-head"><div><h3>采集运行动态</h3><p>最近的采集任务执行结果</p></div>
          <div class="spacer"></div><a class="btn btn-sm" href="#/discovery">采集管理</a></div>
        <div class="card-body">
          <div class="list">
            ${runs.length ? runs.map((run) => `
              <div class="list-row">
                <span class="list-icon ${run.status === 'success' ? 'ok' : run.status === 'failed' ? 'err' : 'run'}">
                  ${ic(run.status === 'running' ? 'refresh' : 'activity', 15)}
                </span>
                <div class="list-main">
                  <div class="list-title">${esc(run.provider || '—')} · ${esc(run.resource_type || '')}</div>
                  <div class="list-sub">${esc(run.account_code || '')} · ${esc(run.trigger_type)}</div>
                  <div class="stat-pills">
                    <span class="chip">新增 ${run.stats?.created ?? 0}</span>
                    <span class="chip">更新 ${run.stats?.updated ?? 0}</span>
                    ${(run.stats?.failed ?? 0) > 0 ? `<span class="badge red">失败 ${run.stats.failed}</span>` : ''}
                  </div>
                </div>
                <div class="list-meta">${statusBadge(run.status)}<div>${relTime(run.started_at)}</div></div>
              </div>`).join('') : emptyState('暂无采集记录', '添加云账号并运行采集任务', 'cloud')}
          </div>
        </div>
      </section>
    </div>`;

  page.querySelectorAll('[data-ci]').forEach((row) => row.addEventListener('click', () => {
    location.hash = `#/cis/${row.dataset.ci}`;
  }));
}

/* ------------------------------------------------------------------ */
/* CI list                                                             */
/* ------------------------------------------------------------------ */

async function viewCis(page, query) {
  const local = {
    type: query.get('type') || '',
    status: '',
    env: '',
    q: query.get('q') || '',
    cursor: null,
    items: [],
    hasMore: false,
    loading: false,
  };

  page.innerHTML = `
    <div class="page-head">
      <div><h2>配置项</h2><p>共加载 <strong id="ci-count">0</strong> 条 · 游标分页</p></div>
      <div class="actions">
        ${can('ci:write') ? `<button class="btn btn-primary" id="ci-create">${ic('plus', 16)} 新建 CI</button>` : ''}
      </div>
    </div>
    <div class="toolbar">
      <div class="search-field">${ic('search', 16)}
        <input id="ci-search" placeholder="名称 / 唯一键 / IP" value="${esc(local.q)}">
      </div>
      <select id="ci-type">
        <option value="">全部类型</option>
        ${(state.types || []).map((t) => `<option value="${esc(t.code)}" ${local.type === t.code ? 'selected' : ''}>${esc(t.name)} (${esc(t.code)})</option>`).join('')}
      </select>
      <select id="ci-status">
        <option value="">全部状态</option>
        ${['in_use', 'offline', 'maintenance', 'retired'].map((s) => `<option value="${s}">${esc(STATUS_LABELS[s])}</option>`).join('')}
      </select>
      <select id="ci-env">
        <option value="">全部环境</option>
        ${['prod', 'staging', 'test', 'dev'].map((s) => `<option value="${s}">${esc(s)}</option>`).join('')}
      </select>
      <div class="spacer"></div>
      <button class="btn btn-sm" id="ci-refresh">${ic('refresh', 15)} 刷新</button>
    </div>
    <div class="card">
      <div class="table-wrap">
        <table class="table">
          <thead><tr>
            <th>名称</th><th>类型</th><th>状态</th><th>环境</th>
            <th>来源</th><th>版本</th><th>更新时间</th>
          </tr></thead>
          <tbody id="ci-body"></tbody>
        </table>
      </div>
      <div class="card-body" id="ci-more-wrap" style="display:none;padding-top:4px">
        <button class="btn" id="ci-more" style="width:100%">加载更多</button>
      </div>
    </div>`;

  const body = page.querySelector('#ci-body');
  const countNode = page.querySelector('#ci-count');
  const moreWrap = page.querySelector('#ci-more-wrap');
  const moreBtn = page.querySelector('#ci-more');

  const renderRows = () => {
    if (!local.items.length) {
      body.innerHTML = `<tr><td colspan="7">${emptyState('没有匹配的配置项', '调整筛选条件，或等待采集任务写入数据', 'search')}</td></tr>`;
      return;
    }
    body.innerHTML = local.items.map((ci) => `
      <tr class="clickable" data-ci="${esc(ci.id)}">
        <td>
          <div class="primary-cell">${esc(ci.name)}</div>
          <div class="sub mono">${esc(ci.id)}</div>
        </td>
        <td>${typeBadge(ci.type)}</td>
        <td>${statusBadge(ci.status)}</td>
        <td class="muted">${esc(ci.env || '—')}</td>
        <td><span class="chip">${esc(ci.source)}</span></td>
        <td class="muted">v${fmtInt(ci.version)}</td>
        <td class="muted nowrap" title="${esc(fmtTime(ci.updated_at, true))}">${relTime(ci.updated_at)}</td>
      </tr>`).join('');
    body.querySelectorAll('[data-ci]').forEach((row) => row.addEventListener('click', () => {
      location.hash = `#/cis/${row.dataset.ci}`;
    }));
    countNode.textContent = fmtInt(local.items.length);
    moreWrap.style.display = local.hasMore ? '' : 'none';
  };

  const load = async (reset) => {
    if (local.loading) return;
    local.loading = true;
    if (reset) { local.items = []; local.cursor = null; body.innerHTML = `<tr><td colspan="7"><div class="loading-card"><span class="spinner"></span>加载中</div></td></tr>`; }
    moreBtn.disabled = true;
    moreBtn.innerHTML = `<span class="spinner"></span> 加载中`;
    try {
      let data;
      if (local.q) {
        data = await api('/cis/search', { query: { q: local.q, cursor: local.cursor, page_size: 20 } });
      } else {
        data = await api('/cis', { query: {
          type: local.type, status: local.status, env: local.env,
          cursor: local.cursor, page_size: 20,
        } });
      }
      local.items = reset ? data.items : local.items.concat(data.items);
      local.cursor = data.next_cursor;
      local.hasMore = data.has_more;
      renderRows();
    } catch (e) {
      body.innerHTML = `<tr><td colspan="7">${emptyState('加载失败', e.message, 'alert-circle')}</td></tr>`;
    } finally {
      local.loading = false;
      moreBtn.disabled = false;
      moreBtn.textContent = '加载更多';
    }
  };

  const refresh = () => load(true);
  page.querySelector('#ci-refresh').addEventListener('click', refresh);
  page.querySelector('#ci-type').addEventListener('change', (e) => { local.type = e.target.value; refresh(); });
  page.querySelector('#ci-status').addEventListener('change', (e) => { local.status = e.target.value; refresh(); });
  page.querySelector('#ci-env').addEventListener('change', (e) => { local.env = e.target.value; refresh(); });
  page.querySelector('#ci-search').addEventListener('input', debounce((e) => {
    local.q = e.target.value.trim(); refresh();
  }, 320));
  moreBtn.addEventListener('click', () => load(false));
  page.querySelector('#ci-create')?.addEventListener('click', () => openCiEditor(null, () => load(true)));

  await load(true);
}

/* ------------------------------------------------------------------ */
/* CI editor                                                           */
/* ------------------------------------------------------------------ */

function controlFor(attr, value) {
  const required = attr.required ? 'required' : '';
  const initial = value === undefined || value === null ? ''
    : (typeof value === 'object' ? JSON.stringify(value) : String(value));
  const common = `data-attr="${esc(attr.code)}" data-type="${esc(attr.dataType)}"
    data-initial="${esc(initial)}" ${required}`;
  if (attr.dataType === 'enum') {
    const options = (attr.enumValues || []).map((option) =>
      `<option value="${esc(option)}" ${String(value ?? '') === String(option) ? 'selected' : ''}>${esc(option)}</option>`).join('');
    return `<select ${common}><option value="">请选择</option>${options}</select>`;
  }
  if (attr.dataType === 'json') {
    return `<textarea ${common} placeholder='{"key":"value"}'>${esc(value === undefined || value === null ? '' : JSON.stringify(value, null, 2))}</textarea>`;
  }
  if (attr.dataType === 'bool' || attr.dataType === 'boolean') {
    return `<select ${common}><option value="">未设置</option>
      <option value="true" ${value === true ? 'selected' : ''}>true</option>
      <option value="false" ${value === false ? 'selected' : ''}>false</option></select>`;
  }
  const inputType = attr.dataType === 'int' ? 'number' : 'text';
  const placeholder = attr.dataType === 'datetime' ? 'ISO 8601，如 2026-10-19T13:20:00Z'
    : (attr.validator ? '需满足校验规则' : '');
  return `<input ${common} type="${inputType}" value="${esc(value ?? '')}" placeholder="${esc(placeholder)}">`;
}

function attrFormHtml(type, values = {}, { hideSensitive = true } = {}) {
  const attrs = [...(type.attrs || [])].sort((a, b) => (a.sortNo || 0) - (b.sortNo || 0));
  return attrs.map((attr) => {
    const masked = hideSensitive && attr.sensitive;
    return `<div class="field">
      <label>${esc(attr.name || attr.code)}
        ${attr.required ? '<span class="req">*</span>' : ''}
        ${attr.inherited ? '<span class="faint" style="font-weight:400">· 继承</span>' : ''}
        ${attr.sensitive ? `<span class="badge amber" style="margin-left:6px">${ic('lock', 10)}敏感</span>` : ''}
      </label>
      ${masked
        ? `<input value="" placeholder="已脱敏，留空保持不变" disabled>`
        : controlFor(attr, values[attr.code])}
      ${attr.description ? `<span class="hint">${esc(attr.description)}</span>` : ''}
    </div>`;
  }).join('');
}

function collectAttrs(container) {
  const attrs = {};
  container.querySelectorAll('[data-attr]').forEach((node) => {
    const code = node.dataset.attr;
    const type = node.dataset.type;
    if (node.disabled) return;
    const raw = node.value;
    if (node.required && (raw === '' || raw === null)) {
      throw new Error(`属性 ${code} 为必填`);
    }
    if ((raw === '' || raw === null) && node.dataset.initial) {
      attrs[code] = null; // explicit clear of a previously stored value
      return;
    }
    if (raw === '' || raw === null) return;
    if (type === 'int') {
      const number = Number(raw);
      if (Number.isNaN(number)) throw new Error(`属性 ${code} 需要整数`);
      attrs[code] = number;
    } else if (type === 'json') {
      try { attrs[code] = JSON.parse(raw); } catch { throw new Error(`属性 ${code} 不是合法 JSON`); }
    } else if (type === 'bool' || type === 'boolean') {
      attrs[code] = raw === 'true';
    } else {
      attrs[code] = raw;
    }
  });
  return attrs;
}

function tagsEditorHtml(tags = {}) {
  const rows = Object.entries(tags).map(([k, v]) => tagRow(k, v)).join('');
  return `<div id="tag-rows">${rows}</div>
    <button type="button" class="btn btn-sm" id="tag-add" style="margin-top:8px">${ic('plus', 14)} 添加标签</button>`;
}

function tagRow(key = '', value = '') {
  return `<div class="tag-row" style="display:flex;gap:8px;margin-bottom:8px">
    <input data-tag-key placeholder="键" value="${esc(key)}" style="flex:0 0 38%">
    <input data-tag-value placeholder="值" value="${esc(value)}" style="flex:1">
    <button type="button" class="icon-btn" data-tag-del>${ic('x', 16)}</button>
  </div>`;
}

function bindTagEditor(root) {
  root.querySelector('#tag-add')?.addEventListener('click', () => {
    root.querySelector('#tag-rows').insertAdjacentHTML('beforeend', tagRow());
    bindTagDeletes(root);
  });
  bindTagDeletes(root);
}

function bindTagDeletes(root) {
  root.querySelectorAll('[data-tag-del]').forEach((btn) => {
    btn.onclick = () => btn.closest('.tag-row').remove();
  });
}

function collectTags(root) {
  const tags = {};
  root.querySelectorAll('.tag-row').forEach((row) => {
    const key = row.querySelector('[data-tag-key]').value.trim();
    const value = row.querySelector('[data-tag-value]').value;
    if (key) tags[key] = value;
  });
  return tags;
}

async function openCiEditor(existing, onSaved) {
  const selectedType = existing?.type || '';
  const modal = openModal(`
    <div class="modal-head">
      <div><h3>${existing ? '编辑配置项' : '新建配置项'}</h3>
        <p>${existing ? `修改会写入历史与审计，版本号自动递增` : '属性由元模型校验；留空的属性不会写入'}</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      <div class="form-grid">
        <div class="field">
          <label>CI 类型 <span class="req">*</span></label>
          <select id="ci-editor-type" ${existing ? 'disabled' : ''}>
            ${(state.types || []).map((t) => `<option value="${esc(t.code)}" ${t.code === selectedType ? 'selected' : ''}>${esc(t.name)} (${esc(t.code)})</option>`).join('')}
          </select>
        </div>
        <div class="field">
          <label>名称 <span class="req">*</span></label>
          <input id="ci-editor-name" value="${esc(existing?.name || '')}" placeholder="例如 prod-order-api-01">
        </div>
        ${existing ? '' : `<div class="field">
          <label>唯一键</label>
          <input id="ci-editor-unique" placeholder="留空自动生成 manual:UUID">
          <span class="hint">相同类型 + 唯一键为同一 CI</span>
        </div>`}
        <div class="field">
          <label>环境</label>
          <select id="ci-editor-env">
            <option value="">未设置</option>
            ${['prod', 'staging', 'test', 'dev'].map((v) => `<option value="${v}" ${existing?.env === v ? 'selected' : ''}>${v}</option>`).join('')}
          </select>
        </div>
        <div class="field">
          <label>状态</label>
          <select id="ci-editor-status">
            <option value="">未设置</option>
            ${['in_use', 'offline', 'maintenance', 'retired'].map((v) => `<option value="${v}" ${existing?.status === v ? 'selected' : ''}>${STATUS_LABELS[v]}</option>`).join('')}
          </select>
        </div>
        <div class="field">
          <label>负责人 ID</label>
          <input id="ci-editor-owner" type="number" value="${esc(existing?.owner_id ?? '')}" placeholder="用户 ID">
        </div>
      </div>
      <hr class="hr">
      <div class="drawer-section"><h4>属性</h4><div class="form-grid" id="ci-editor-attrs">
        <div class="loading-card" style="grid-column:1/-1"><span class="spinner"></span>加载属性定义</div>
      </div></div>
      <div class="drawer-section"><h4>标签</h4>${tagsEditorHtml(existing?.tags || {})}</div>
      <div class="login-error" id="ci-editor-error"></div>
    </div>
    <div class="modal-foot">
      <span class="muted" style="font-size:12px">${existing ? `当前版本 v${existing.version}` : '写入来源 manual'}</span>
      <div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn btn-primary" id="ci-editor-save">${ic('check', 16)} 保存</button>
    </div>`, { wide: true });

  const attrHost = modal.querySelector('#ci-editor-attrs');
  const typeSelect = modal.querySelector('#ci-editor-type');

  const loadAttrs = async () => {
    const code = typeSelect.value;
    if (!code) { attrHost.innerHTML = '<span class="faint">请选择类型</span>'; return; }
    try {
      const detail = await typeDetail(code);
      attrHost.innerHTML = attrFormHtml(detail, existing?.attrs || {});
    } catch (e) {
      attrHost.innerHTML = `<span class="faint">属性定义加载失败：${esc(e.message)}</span>`;
    }
  };
  typeSelect.addEventListener('change', loadAttrs);
  bindTagEditor(modal);
  await loadAttrs();

  modal.querySelector('#ci-editor-save').addEventListener('click', async (event) => {
    const button = event.currentTarget;
    const error = modal.querySelector('#ci-editor-error');
    error.classList.remove('show');
    const name = modal.querySelector('#ci-editor-name').value.trim();
    if (!name) { error.textContent = '名称不能为空'; error.classList.add('show'); return; }
    let attrs;
    try { attrs = collectAttrs(attrHost); } catch (e) { error.textContent = e.message; error.classList.add('show'); return; }
    const payload = {
      type: typeSelect.value,
      name,
      env: modal.querySelector('#ci-editor-env').value || null,
      status: modal.querySelector('#ci-editor-status').value || null,
      owner_id: modal.querySelector('#ci-editor-owner').value
        ? Number(modal.querySelector('#ci-editor-owner').value) : null,
      attrs,
      tags: collectTags(modal),
    };
    if (!existing) {
      const uniqueKey = modal.querySelector('#ci-editor-unique').value.trim();
      if (uniqueKey) payload.unique_key = uniqueKey;
    } else {
      payload.expected_version = existing.version;
    }
    button.disabled = true;
    button.innerHTML = `<span class="spinner"></span> 保存中`;
    try {
      if (existing) await api(`/cis/${existing.id}`, { method: 'PUT', body: payload });
      else await api('/cis', { method: 'POST', body: payload });
      closeModal();
      toast(existing ? '配置项已更新' : '配置项已创建', 'ok');
      onSaved?.();
    } catch (e) {
      error.textContent = e.message;
      error.classList.add('show');
      button.disabled = false;
      button.innerHTML = `${ic('check', 16)} 保存`;
    }
  });
}

/* ------------------------------------------------------------------ */
/* CI detail                                                           */
/* ------------------------------------------------------------------ */

async function viewCiDetail(page, id) {
  page.innerHTML = loadingState('正在加载配置项');
  const ci = await api(`/cis/${id}`);
  const [type, history] = await Promise.all([
    typeDetail(ci.type).catch(() => ({ attrs: [] })),
    api(`/cis/${id}/history`).catch(() => []),
  ]);
  const attrDefs = [...(type.attrs || [])].sort((a, b) => (a.sortNo || 0) - (b.sortNo || 0));
  const masked = new Set(ci.masked || []);

  page.innerHTML = `
    <div class="page-head">
      <a class="btn btn-sm" href="#/cis">${ic('arrowLeft', 15)} 返回列表</a>
      <div style="min-width:0">
        <h2 style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">${esc(ci.name)} ${statusBadge(ci.status)}</h2>
        <p>${typeBadge(ci.type)} <span class="muted">· ${esc(ci.unique_key)}</span></p>
      </div>
      <div class="actions">
        <button class="btn" id="ci-topo">${ic('topology', 16)} 查看拓扑</button>
        ${can('ci:write') ? `<button class="btn btn-primary" id="ci-edit">${ic('edit', 16)} 编辑</button>` : ''}
      </div>
    </div>
    <div id="degraded-slot"></div>
    <div class="split">
      <main>
        <section class="card card-pad">
          <div class="drawer-section"><h4>属性</h4>
            <table class="attr-table">
              ${attrDefs.length ? attrDefs.map((attr) => {
                const value = ci.attrs?.[attr.code];
                const hidden = masked.has(attr.code);
                return `<tr>
                  <td>${esc(attr.name || attr.code)}<div class="sub mono">${esc(attr.code)} · ${esc(attr.dataType)}</div></td>
                  <td>${hidden
                    ? `<span class="badge amber">${ic('lock', 10)} 已脱敏</span>`
                    : fmtValue(value)}</td>
                </tr>`;
              }).join('') : '<tr><td colspan="2"><span class="faint">该类型没有属性定义</span></td></tr>'}
            </table>
          </div>
          <div class="drawer-section"><h4>标签</h4>${tagsHtml(ci.tags)}</div>
        </section>

        <section class="card" style="margin-top:18px">
          <div class="card-head"><div><h3>一跳关系</h3><p>来自图投影的直接邻居</p></div>
            <div class="spacer"></div><span class="badge muted" id="rel-count">加载中</span></div>
          <div class="table-wrap">
            <table class="table">
              <thead><tr><th>关系</th><th>邻居</th><th>类型</th><th>来源</th></tr></thead>
              <tbody id="rel-body">
                <tr><td colspan="4"><div class="loading-card"><span class="spinner"></span>加载关系</div></td></tr>
              </tbody>
            </table>
          </div>
        </section>

        <section class="card" style="margin-top:18px">
          <div class="card-head"><div><h3>变更历史</h3><p>与审计哈希链同一写路径</p></div>
            <div class="spacer"></div><span class="badge muted">${history.length} 次</span></div>
          <div class="card-body">
            <div class="list">
              ${history.length ? history.slice().reverse().slice(0, 20).map((row) => `
                <div class="list-row">
                  <span class="list-icon">${ic('clock', 15)}</span>
                  <div class="list-main">
                    <div class="list-title">${esc(row.change_type)}${row.after?.version ? ` · v${esc(row.after.version)}` : ''}</div>
                    <div class="list-sub">${esc(row.operator || '—')} · ${esc(row.source || '—')} · ${fmtTime(row.created_at)}</div>
                    <details style="margin-top:6px"><summary class="faint" style="cursor:pointer;font-size:11.5px">查看快照</summary>
                      <pre class="code-block">${esc(JSON.stringify({ before: row.before, after: row.after }, null, 2))}</pre>
                    </details>
                  </div>
                </div>`).join('') : emptyState('暂无历史', '', 'clock')}
            </div>
          </div>
        </section>
      </main>
      <aside>
        <section class="card card-pad">
          <div class="drawer-section"><h4>元信息</h4>
            <div class="meta-grid">
              <div class="meta-item"><div class="k">CI ID</div><div class="v mono" style="font-size:11px">${esc(ci.id)}</div></div>
              <div class="meta-item"><div class="k">版本</div><div class="v">v${fmtInt(ci.version)}</div></div>
              <div class="meta-item"><div class="k">来源</div><div class="v">${esc(ci.source)}</div></div>
              <div class="meta-item"><div class="k">环境</div><div class="v">${esc(ci.env || '—')}</div></div>
              <div class="meta-item"><div class="k">质量分</div><div class="v">${ci.quality_score ?? '—'}</div></div>
              <div class="meta-item"><div class="k">置信度</div><div class="v">${ci.confidence ?? '—'}</div></div>
              <div class="meta-item"><div class="k">负责人</div><div class="v">${ci.owner_id ? `#${ci.owner_id}` : '—'}</div></div>
              <div class="meta-item"><div class="k">组织单元</div><div class="v">${ci.org_unit_id ? `#${ci.org_unit_id}` : '—'}</div></div>
              <div class="meta-item"><div class="k">创建时间</div><div class="v">${fmtTime(ci.created_at)}</div></div>
              <div class="meta-item"><div class="k">更新时间</div><div class="v">${fmtTime(ci.updated_at)}</div></div>
            </div>
          </div>
          <button class="btn" id="ci-copy" style="width:100%">${ic('copy', 15)} 复制 CI ID</button>
        </section>
      </aside>
    </div>`;

  const relBody = page.querySelector('#rel-body');
  relBody.addEventListener('click', (event) => {
    const row = event.target.closest('[data-peer]');
    if (row?.dataset.peer) location.hash = `#/cis/${row.dataset.peer}`;
  });
  const loadRelations = async () => {
    try {
      const topo = await api('/topology', {
        query: { root_id: ci.id, depth: 1, direction: 'both', limit: 200 },
      });
      if (topo.degraded) {
        page.querySelector('#degraded-slot').innerHTML =
          `<div class="degraded-banner">${ic('alert-circle', 17)} 图库不可用，关系视图已降级显示。</div>`;
      }
      const nodeById = new Map((topo.nodes || []).map((node) => [node.id, node]));
      const relations = (topo.edges || []).map((edge) => {
        const outgoing = edge.src_id === ci.id;
        const peerId = outgoing ? edge.dst_id : edge.src_id;
        return { edge, outgoing, peer: nodeById.get(peerId) };
      });
      page.querySelector('#rel-count').textContent = `${relations.length} 条`;
      relBody.innerHTML = relations.length ? relations.map(({ edge, outgoing, peer }) => `
        <tr class="clickable" data-peer="${esc(peer?.id || '')}">
          <td><span class="badge ${outgoing ? 'blue' : 'green'}">${outgoing ? '→' : '←'} ${esc(edge.type)}</span></td>
          <td class="primary-cell">${esc(peer?.name || (outgoing ? edge.dst_id : edge.src_id))}</td>
          <td>${typeBadge(peer?.type)}</td>
          <td class="muted">${esc(edge.source || '—')}</td>
        </tr>`).join('')
        : `<tr><td colspan="4">${emptyState('暂无关系', '关系由采集连接器或手工写入', 'link')}</td></tr>`;
    } catch (e) {
      page.querySelector('#rel-count').textContent = '不可用';
      relBody.innerHTML = `<tr><td colspan="4">${emptyState('关系加载失败', e.message, 'alert-circle')}</td></tr>`;
    }
  };
  loadRelations();
  page.querySelector('#ci-topo').addEventListener('click', () => {
    location.hash = `#/topology?root=${encodeURIComponent(ci.id)}`;
  });
  page.querySelector('#ci-copy').addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(ci.id); toast('CI ID 已复制', 'ok'); }
    catch { toast('复制失败', 'err'); }
  });
  page.querySelector('#ci-edit')?.addEventListener('click', () => openCiEditor(ci, () => route()));
}

/* ------------------------------------------------------------------ */
/* Topology                                                            */
/* ------------------------------------------------------------------ */

const TOPO_COLORS = ['#2f6fed', '#0f9d8a', '#b8812b', '#8b5cf6', '#d9603b', '#3f83b8', '#7a8ca3'];

function topoColor(type) {
  const index = Array.from(String(type || '')).reduce((sum, ch) => sum + ch.charCodeAt(0), 0)
    % TOPO_COLORS.length;
  return TOPO_COLORS[index];
}

async function viewTopology(page, query) {
  const initialRoot = query.get('root') || '';
  page.innerHTML = `
    <div class="toolbar">
      <div class="search-field" style="max-width:320px">${ic('search', 16)}
        <input id="topo-root" list="topo-suggest" value="${esc(initialRoot)}"
          placeholder="输入 CI 名称或 ID 后回车">
        <datalist id="topo-suggest"></datalist>
      </div>
      <div class="field-inline"><label class="inline">深度</label>
        <select id="topo-depth"><option value="1">1 跳</option><option value="2" selected>2 跳</option><option value="3">3 跳</option></select>
      </div>
      <div class="field-inline"><label class="inline">方向</label>
        <select id="topo-direction"><option value="both" selected>双向</option><option value="out">出向</option><option value="in">入向</option></select>
      </div>
      <div class="field-inline"><label class="inline">上限</label>
        <select id="topo-limit"><option value="200">200 节点</option><option value="500" selected>500 节点</option></select>
      </div>
      <button class="btn btn-primary" id="topo-run">${ic('topology', 16)} 查询</button>
    </div>
    <div class="topo-layout">
      <section class="card topo-canvas" id="topo-canvas">
        <div class="topo-empty">${ic('topology', 34)}<div style="margin-top:10px">输入一个配置项，查看它的依赖拓扑</div></div>
      </section>
      <aside class="topo-side" id="topo-side">
        <div class="card card-pad">${emptyState('未选择节点', '点击画布中的节点查看详情', 'cursor')}</div>
      </aside>
    </div>`;

  const rootInput = page.querySelector('#topo-root');
  const suggest = page.querySelector('#topo-suggest');
  const canvas = page.querySelector('#topo-canvas');
  const side = page.querySelector('#topo-side');

  rootInput.addEventListener('input', debounce(async () => {
    const q = rootInput.value.trim();
    if (q.length < 2 || /^[0-9a-f-]{36}$/i.test(q)) { suggest.innerHTML = ''; return; }
    try {
      const data = await api('/cis/search', { query: { q, page_size: 8 } });
      suggest.innerHTML = (data.items || []).map((ci) =>
        `<option value="${esc(ci.id)}">${esc(ci.name)} · ${esc(ci.type)}</option>`).join('');
    } catch { /* suggestions are best effort */ }
  }, 300));

  const showSide = async (node) => {
    side.innerHTML = `<div class="card card-pad">
      <div class="drawer-section"><h4>选中节点</h4>
        <div style="font-size:16px;font-weight:650">${esc(node.name || node.id)}</div>
        <div style="margin-top:6px">${typeBadge(node.type)} ${statusBadge(node.status)}</div>
        <div class="muted" style="font-size:12px;margin-top:10px">环境：${esc(node.env || '—')} · 版本 v${fmtInt(node.version)}</div>
        <div class="mono faint" style="font-size:10.5px;margin-top:6px;word-break:break-all">${esc(node.id)}</div>
      </div>
      <a class="btn btn-primary" href="#/cis/${esc(node.id)}" style="width:100%">${ic('arrowRight', 15)} 打开详情</a>
    </div>`;
  };

  const run = async () => {
    let root = rootInput.value.trim();
    if (!root) { toast('请输入或选择根节点', 'err'); return; }
    if (!/^[0-9a-f-]{36}$/i.test(root)) {
      try {
        const data = await api('/cis/search', { query: { q: root, page_size: 1 } });
        if (!data.items?.length) { toast('没有找到匹配的 CI', 'err'); return; }
        root = data.items[0].id;
      } catch (e) { toast(e.message, 'err'); return; }
    }
    canvas.innerHTML = `<div class="loading-card"><span class="spinner"></span>正在展开拓扑</div>`;
    try {
      const view = await api('/topology', { query: {
        root_id: root, depth: page.querySelector('#topo-depth').value,
        direction: page.querySelector('#topo-direction').value,
        limit: page.querySelector('#topo-limit').value,
      } });
      if (view.degraded) {
        canvas.innerHTML = `<div class="empty" style="min-height:520px">${ic('alert-circle', 32)}
          <h4>图库暂不可用</h4><p>拓扑查询已降级；请稍后重试，或在 CI 详情查看一跳关系。</p></div>`;
        return;
      }
      drawTopology(canvas, side, view, root, showSide);
      history.replaceState(null, '', `#/topology?root=${encodeURIComponent(root)}`);
    } catch (e) {
      canvas.innerHTML = emptyState('拓扑查询失败', e.message, 'alert-circle');
    }
  };

  page.querySelector('#topo-run').addEventListener('click', run);
  rootInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') run(); });
  if (initialRoot) await run();
}

function drawTopology(canvas, side, view, root, onNode) {
  const nodes = view.nodes || [];
  const edges = view.edges || [];
  if (!nodes.length) {
    canvas.innerHTML = emptyState('没有拓扑数据', '该节点尚未投影到图库，或图投影任务未运行', 'topology');
    return;
  }
  const nodeById = new Map(nodes.map((n) => [n.id, n]));
  // BFS levels from the requested root.
  const level = new Map([[root, 0]]);
  const queue = [root];
  const adjacency = new Map();
  for (const edge of edges) {
    if (!adjacency.has(edge.src_id)) adjacency.set(edge.src_id, []);
    if (!adjacency.has(edge.dst_id)) adjacency.set(edge.dst_id, []);
    adjacency.get(edge.src_id).push(edge.dst_id);
    adjacency.get(edge.dst_id).push(edge.src_id);
  }
  while (queue.length) {
    const current = queue.shift();
    for (const next of adjacency.get(current) || []) {
      if (!level.has(next)) { level.set(next, level.get(current) + 1); queue.push(next); }
    }
  }
  const groups = new Map();
  for (const node of nodes) {
    const lvl = level.get(node.id) ?? 4;
    if (!groups.has(lvl)) groups.set(lvl, []);
    groups.get(lvl).push(node);
  }
  const W = 940;
  const H = 640;
  const cx = W / 2;
  const cy = H / 2;
  const pos = new Map();
  pos.set(root, { x: cx, y: cy });
  for (const [lvl, group] of [...groups.entries()].sort((a, b) => a[0] - b[0])) {
    if (lvl === 0) continue;
    const radius = 74 + lvl * 118;
    const offset = -Math.PI / 2 + (lvl * 0.35);
    group.forEach((node, index) => {
      const angle = offset + (index / Math.max(group.length, 1)) * Math.PI * 2;
      pos.set(node.id, { x: cx + Math.cos(angle) * radius, y: cy + Math.sin(angle) * radius });
    });
  }

  const edgeSvg = edges.map((edge) => {
    const a = pos.get(edge.src_id);
    const b = pos.get(edge.dst_id);
    if (!a || !b) return '';
    const mx = (a.x + b.x) / 2;
    const my = (a.y + b.y) / 2;
    return `<g>
      <line class="topo-edge" x1="${a.x}" y1="${a.y}" x2="${b.x}" y2="${b.y}"></line>
      <text class="topo-edge-label" x="${mx}" y="${my - 3}" text-anchor="middle">${esc(edge.type)}</text>
      <title>${esc(edge.type)} · ${esc(edge.source || '')}</title>
    </g>`;
  }).join('');

  const nodeSvg = nodes.map((node) => {
    const p = pos.get(node.id);
    if (!p) return '';
    const isRoot = node.id === root;
    const radius = isRoot ? 17 : 10;
    const color = topoColor(node.type);
    const label = String(node.name || node.id);
    const shortLabel = label.length > 16 ? `${label.slice(0, 15)}…` : label;
    return `<g class="topo-node" data-node="${esc(node.id)}" transform="translate(${p.x},${p.y})">
      ${isRoot ? `<circle r="${radius + 9}" fill="${color}" opacity=".12"></circle>` : ''}
      <circle r="${radius}" fill="${color}" stroke="var(--surface)" stroke-width="2.5"></circle>
      <text class="topo-label" y="${radius + 15}" text-anchor="middle">${esc(shortLabel)}</text>
      <title>${esc(node.name)} · ${esc(node.type)} · ${esc(node.status || '')}</title>
    </g>`;
  }).join('');

  canvas.innerHTML = `
    ${view.truncated ? `<div class="degraded-banner" style="margin:12px 14px 0">${ic('info', 16)} 节点数达到上限，已截断显示；可减小深度或提高上限。</div>` : ''}
    <svg viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet">
      <g>${edgeSvg}</g>
      <g>${nodeSvg}</g>
    </svg>`;
  canvas.querySelectorAll('[data-node]').forEach((node) => node.addEventListener('click', () => {
    const selected = nodeById.get(node.dataset.node);
    if (selected) onNode(selected);
  }));
  const rootNode = nodeById.get(root);
  if (rootNode) onNode(rootNode);
  side.classList.add('topo-side');
}

/* ------------------------------------------------------------------ */
/* Models                                                              */
/* ------------------------------------------------------------------ */

async function viewModels(page) {
  page.innerHTML = loadingState('加载元模型');
  const [types, relTypes] = await Promise.all([
    api('/models/types'),
    api('/models/rel-types').catch(() => []),
  ]);
  state.types = types;
  page.innerHTML = `
    <div class="page-head"><div><h2>模型管理</h2>
      <p>${types.length} 个 CI 类型 · ${relTypes.length} 种关系类型 · 只读视图</p></div></div>
    <div class="grid grid-3" id="model-grid">
      ${types.map((type) => `
        <section class="card card-pad" style="cursor:pointer" data-type="${esc(type.code)}">
          <div style="display:flex;align-items:flex-start;gap:12px">
            <span class="kpi-icon">${ic('layers', 17)}</span>
            <div style="min-width:0;flex:1">
              <div style="font-weight:650">${esc(type.name)}</div>
              <div class="mono faint" style="font-size:11px">${esc(type.code)}${type.parentCode ? ` · 继承 ${esc(type.parentCode)}` : ''}</div>
            </div>
            <span class="badge muted">L${type.level}</span>
          </div>
          <p class="muted" style="font-size:12px;margin:10px 0 0;min-height:34px">${esc(type.description || '暂无描述')}</p>
          <div style="display:flex;gap:6px;margin-top:10px">
            <span class="chip">${type.enabled ? '已启用' : '已停用'}</span>
            <span class="chip">schema v${type.schemaVersion}</span>
          </div>
        </section>`).join('')}
    </div>
    <section class="card" style="margin-top:22px">
      <div class="card-head"><div><h3>关系类型</h3><p>拓扑边与影响分析的语义</p></div></div>
      <div class="table-wrap">
        <table class="table">
          <thead><tr><th>编码</th><th>名称</th><th>源类型</th><th>目标类型</th><th>方向</th><th>基数</th><th>影响边</th></tr></thead>
          <tbody>
            ${relTypes.length ? relTypes.map((rel) => `
              <tr>
                <td class="mono">${esc(rel.code)}</td>
                <td>${esc(rel.name)}</td>
                <td class="muted">${esc(rel.srcTypeCode || '*')}</td>
                <td class="muted">${esc(rel.dstTypeCode || '*')}</td>
                <td><span class="chip">${esc(rel.direction)}</span></td>
                <td class="muted">${esc(rel.cardinality)}</td>
                <td>${rel.impactEdge ? '<span class="badge blue">是</span>' : '<span class="badge muted">否</span>'}</td>
              </tr>`).join('') : '<tr><td colspan="7"><span class="faint">暂无关系类型</span></td></tr>'}
          </tbody>
        </table>
      </div>
    </section>`;

  page.querySelectorAll('[data-type]').forEach((card) => card.addEventListener('click', async () => {
    try {
      const detail = await typeDetail(card.dataset.type);
      openModal(`
        <div class="modal-head">
          <div><h3>${esc(detail.name)}</h3>
            <p class="mono">${esc(detail.code)} · L${detail.level}${detail.parentCode ? ` · 继承 ${esc(detail.parentCode)}` : ''}</p></div>
          <button class="icon-btn" data-close>${ic('x', 18)}</button>
        </div>
        <div class="modal-body">
          <p class="muted" style="margin-top:0">${esc(detail.description || '暂无描述')}</p>
          <div class="table-wrap"><table class="table">
            <thead><tr><th>属性</th><th>类型</th><th>必填</th><th>来源</th><th>说明</th></tr></thead>
            <tbody>${(detail.attrs || []).map((attr) => `
              <tr>
                <td><div class="primary-cell">${esc(attr.name)}</div><div class="sub mono">${esc(attr.code)}</div></td>
                <td><span class="chip">${esc(attr.dataType)}</span></td>
                <td>${attr.required ? '<span class="badge blue">必填</span>' : '<span class="muted">—</span>'}</td>
                <td class="muted">${attr.inherited ? `继承自 ${esc(attr.declaredByTypeCode)}` : '本类型'}</td>
                <td class="muted">${esc(attr.description || (attr.sensitive ? '敏感字段' : ''))}</td>
              </tr>`).join('') || '<tr><td colspan="5"><span class="faint">没有属性</span></td></tr>'}
            </tbody>
          </table></div>
        </div>
        <div class="modal-foot"><div class="spacer"></div><button class="btn" data-close>关闭</button></div>`,
        { wide: true });
    } catch (e) { toast(e.message, 'err'); }
  }));
}

/* ------------------------------------------------------------------ */
/* Service catalogue (M2-4)                                            */
/* ------------------------------------------------------------------ */

async function viewServices(page, query) {
  const q = query?.get('q') || '';
  const env = query?.get('env') || '';
  const incomplete = query?.get('incomplete') === '1';
  page.innerHTML = loadingState('加载服务目录');
  let data;
  try {
    data = await api('/services', {
      query: { q, env, incomplete_only: incomplete, page_size: 50 },
    });
  } catch (e) {
    page.innerHTML = `<div class="card card-pad">${emptyState('服务目录加载失败', e.message, 'alert-circle')}</div>`;
    return;
  }
  const services = data.items || [];

  page.innerHTML = `
    <div class="page-head">
      <div><h2>服务目录</h2><p>业务线 / 系统 / 应用 / 服务，按完整度暴露资料缺口</p></div>
      <div class="actions">
        <button class="btn" id="svc-refresh">${ic('refresh', 16)} 刷新</button>
      </div>
    </div>
    <div class="toolbar">
      <div class="search-field">${ic('search', 16)}
        <input id="svc-q" placeholder="服务名称 / 编码" value="${esc(q)}">
      </div>
      <select id="svc-env">
        <option value="">全部环境</option>
        ${['prod', 'staging', 'test', 'dev'].map((value) =>
          `<option value="${value}" ${env === value ? 'selected' : ''}>${value}</option>`).join('')}
      </select>
      <label class="inline" style="display:flex;align-items:center;gap:6px;font-size:12px;color:var(--muted)">
        <input type="checkbox" id="svc-incomplete" ${incomplete ? 'checked' : ''}> 仅看有缺口
      </label>
      <div class="spacer"></div>
      <span class="muted">共 ${services.length} 个服务</span>
    </div>
    ${services.length
      ? `<div class="service-grid">${services.map(serviceCardHtml).join('')}</div>`
      : `<div class="card card-pad">${emptyState('没有匹配的服务', incomplete ? '当前筛选下所有服务资料完整。' : '创建 service 类型 CI 后即可在这里查看蓝图。', 'layers')}</div>`}
  `;

  const apply = () => {
    const params = new URLSearchParams();
    const keyword = page.querySelector('#svc-q').value.trim();
    const selectedEnv = page.querySelector('#svc-env').value;
    if (keyword) params.set('q', keyword);
    if (selectedEnv) params.set('env', selectedEnv);
    if (page.querySelector('#svc-incomplete').checked) params.set('incomplete', '1');
    location.hash = `#/services${params.toString() ? '?' + params.toString() : ''}`;
  };
  page.querySelector('#svc-refresh').addEventListener('click', () => route());
  page.querySelector('#svc-q').addEventListener('keydown', (event) => {
    if (event.key === 'Enter') apply();
  });
  page.querySelector('#svc-env').addEventListener('change', apply);
  page.querySelector('#svc-incomplete').addEventListener('change', apply);
  page.querySelectorAll('[data-service]').forEach((card) => {
    const open = () => { location.hash = `#/services/${card.dataset.service}`; };
    card.addEventListener('click', open);
    card.addEventListener('keydown', (event) => { if (event.key === 'Enter') open(); });
  });
}

function serviceCardHtml(service) {
  const gaps = service.gaps || [];
  const warn = service.completeness < 80;
  return `<section class="card service-card" tabindex="0" data-service="${esc(service.id)}">
    <div class="service-head">
      <div style="min-width:0">
        <div class="service-name">${esc(service.name)}</div>
        <div class="service-code">${esc(service.code || '—')}</div>
      </div>
      ${statusBadge(service.status)}
    </div>
    <div class="account-meta">
      ${service.env ? `<span class="chip">${esc(service.env)}</span>` : ''}
      ${service.system_name
        ? `<span class="chip">${ic('layers', 11)} ${esc(service.system_name)}</span>`
        : '<span class="badge amber">未归属系统</span>'}
      ${service.owner ? `<span class="chip">${ic('user', 11)} ${esc(service.owner)}</span>` : ''}
      ${service.sla_level ? `<span class="chip">SLA ${esc(service.sla_level)}</span>` : ''}
    </div>
    <div class="service-score">
      <span class="score-num ${warn ? 'warn' : ''}">${fmtInt(service.completeness)}</span>
      <span class="score-track"><i class="score-fill ${warn ? 'warn' : ''}" style="width:${Math.max(3, service.completeness)}%"></i></span>
      <span class="faint" style="font-size:11px">完整度</span>
    </div>
    ${gaps.length
      ? `<div class="gap-list">${gaps.slice(0, 3).map((gap) => `<span class="badge amber">${esc(gap.label)}</span>`).join('')}${gaps.length > 3 ? `<span class="badge muted">+${gaps.length - 3}</span>` : ''}</div>`
      : '<div class="gap-list"><span class="badge green">资料完整</span></div>'}
    <div class="service-foot">
      <span>${ic('server', 13)} ${fmtInt(service.resource_count)} 个资源</span>
      <span>${ic('link', 13)} ${fmtInt(service.dependency_count)} 个依赖服务</span>
      <span style="flex:1"></span>
      <span class="faint">查看蓝图 ${ic('arrowRight', 13)}</span>
    </div>
  </section>`;
}

async function viewServiceDetail(page, id) {
  page.innerHTML = loadingState('加载服务蓝图');
  let detail;
  let blueprint;
  try {
    [detail, blueprint] = await Promise.all([
      api(`/services/${id}`),
      api(`/services/${id}/blueprint`),
    ]);
  } catch (e) {
    page.innerHTML = `<div class="card card-pad">${emptyState('无法加载服务', e.message, 'alert-circle')}</div>`;
    return;
  }
  const card = detail.card || {};
  const layer = (label, nodes) => `<div class="bp-layer"><h4>${esc(label)}</h4>
    ${(nodes || []).length
      ? nodes.map((node) => `<div class="bp-node">
          <div class="n"><a href="#/cis/${esc(node.id)}">${esc(node.name)}</a></div>
          <div class="t">${esc(node.type)} · ${esc(node.relation_type)}</div>
        </div>`).join('')
      : '<div class="bp-empty">无</div>'}
  </div>`;

  page.innerHTML = `
    <div class="page-head">
      <div>
        <div class="faint" style="font-size:12px;margin-bottom:4px">
          <a href="#/services">服务目录</a> / ${esc(card.name || '')}
        </div>
        <h2>${esc(card.name || '服务')} <span class="faint" style="font-size:13px">${esc(card.code || '')}</span></h2>
        <p>${esc(card.system_name || '未归属系统')} · ${esc(card.env || '—')} · 负责人 ${esc(card.owner || '未填写')}</p>
      </div>
      <div class="actions">
        ${can('svc:write') ? `<button class="btn btn-primary" id="svc-edit">${ic('edit', 16)} 编辑元数据</button>` : ''}
        <button class="btn" id="svc-back">${ic('arrowLeft', 16)} 返回</button>
      </div>
    </div>
    <div class="grid-2">
      <div class="card card-pad">
        <div class="card-head"><h3>资料完整度</h3></div>
        <div class="service-score" style="margin-top:14px">
          <span class="score-num ${blueprint.completeness < 80 ? 'warn' : ''}">${fmtInt(blueprint.completeness)}</span>
          <span class="score-track"><i class="score-fill ${blueprint.completeness < 80 ? 'warn' : ''}" style="width:${Math.max(3, blueprint.completeness)}%"></i></span>
        </div>
        <div class="gap-list">
          ${(blueprint.gaps || []).length
            ? blueprint.gaps.map((gap) => `<span class="badge amber">${esc(gap.label)} −${gap.weight}</span>`).join('')
            : '<span class="badge green">资料完整</span>'}
        </div>
      </div>
      <div class="card card-pad">
        <div class="card-head"><h3>关键信息</h3></div>
        <div class="table-wrap"><table class="table">
          <tbody>
            <tr><td class="muted">服务编码</td><td class="mono">${esc(card.code || '—')}</td></tr>
            <tr><td class="muted">状态</td><td>${statusBadge(card.status)}</td></tr>
            <tr><td class="muted">环境</td><td>${esc(card.env || '—')}</td></tr>
            <tr><td class="muted">负责人</td><td>${esc(card.owner || '未填写')}</td></tr>
            <tr><td class="muted">SLA</td><td>${esc(card.sla_level || '未填写')}</td></tr>
            <tr><td class="muted">运行资源</td><td>${fmtInt(card.resource_count)}</td></tr>
          </tbody>
        </table></div>
      </div>
    </div>
    <div class="card card-pad" style="margin-top:16px">
      <div class="card-head"><h3>服务蓝图</h3>
        <p class="muted" style="font-size:12px">黄色是缺失项；节点可跳转到 CI 详情</p>
      </div>
      <div class="bp-grid">
        ${layer('业务线', blueprint.lines)}
        ${layer('系统', blueprint.systems)}
        ${layer('模块', blueprint.modules)}
        ${layer('应用', blueprint.applications)}
        ${layer('运行资源', blueprint.resources)}
        ${layer('依赖服务', blueprint.dependencies)}
        ${layer('调用方', blueprint.callers)}
      </div>
    </div>
  `;

  page.querySelector('#svc-back').addEventListener('click', () => { location.hash = '#/services'; });
  const editButton = page.querySelector('#svc-edit');
  if (editButton) {
    editButton.addEventListener('click', () => openServiceEditor(detail));
  }
}

function openServiceEditor(detail) {
  const card = detail.card;
  const attrs = detail.attrs || {};
  const modal = openModal(`
    <div class="modal-head">
      <div><h3>编辑服务元数据</h3><p>走统一写入通道，保留历史与审计。</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      <div class="field"><label>服务名称<span class="req">*</span></label>
        <input id="svc-edit-name" value="${esc(card.name || '')}"></div>
      <div class="form-grid">
        <div class="field"><label>服务编码<span class="req">*</span></label>
          <input id="svc-edit-code" value="${esc(attrs.service_code || card.code || '')}"></div>
        <div class="field"><label>负责人<span class="req">*</span></label>
          <input id="svc-edit-owner" value="${esc(attrs.owner || card.owner || '')}"></div>
        <div class="field"><label>SLA 等级</label>
          <select id="svc-edit-sla">
            <option value="">未填写</option>
            ${['99.9', '99.95', '99.99'].map((value) =>
              `<option value="${value}" ${card.sla_level === value ? 'selected' : ''}>${value}</option>`).join('')}
          </select></div>
        <div class="field"><label>环境</label>
          <select id="svc-edit-env">
            ${['', 'prod', 'staging', 'test', 'dev'].map((value) =>
              `<option value="${value}" ${(card.env || '') === value ? 'selected' : ''}>${value || '未指定'}</option>`).join('')}
          </select></div>
      </div>
      <p class="faint" style="font-size:11.5px">版本 ${esc(detail.version)} · 服务编码需以字母开头</p>
    </div>
    <div class="modal-foot">
      <div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn btn-primary" id="svc-edit-save">保存</button>
    </div>`);

  const save = modal.querySelector('#svc-edit-save');
  save.addEventListener('click', async () => {
    const name = modal.querySelector('#svc-edit-name').value.trim();
    const code = modal.querySelector('#svc-edit-code').value.trim();
    const owner = modal.querySelector('#svc-edit-owner').value.trim();
    const sla = modal.querySelector('#svc-edit-sla').value;
    const env = modal.querySelector('#svc-edit-env').value;
    if (!name || !code || !owner) {
      toast('名称、服务编码和负责人为必填项', 'err');
      return;
    }
    save.disabled = true;
    save.innerHTML = '<span class="spinner"></span> 保存中';
    try {
      await api(`/services/${card.id}`, {
        method: 'PUT',
        body: {
          name,
          attrs: { service_code: code, owner, sla_level: sla || null },
          env: env || null,
          expected_version: detail.version,
        },
      });
      closeModal();
      toast('服务元数据已更新', 'ok');
      await route();
    } catch (e) {
      toast(e.message, 'err');
      save.disabled = false;
      save.textContent = '保存';
    }
  });
}

/* ------------------------------------------------------------------ */
/* Quality board (M2-2)                                                */
/* ------------------------------------------------------------------ */

const QUALITY_LEVELS = {
  blocker: ['阻断', 'red'], major: ['严重', 'amber'], warn: ['警告', 'blue'],
  info: ['提示', 'muted'],
};
const QUALITY_DIMENSIONS = {
  completeness: '完整性', accuracy: '准确性', consistency: '一致性',
  uniqueness: '唯一性', timeliness: '时效性', validity: '有效性',
};

function qualityLevelBadge(level) {
  const [label, tone] = QUALITY_LEVELS[level] || [level || '—', 'muted'];
  return `<span class="badge ${tone}">${label}</span>`;
}

async function viewQuality(page, query) {
  const status = query?.get('status') || 'open';
  const level = query?.get('level') || '';
  const dimension = query?.get('dimension') || '';
  page.innerHTML = loadingState('加载质量看板');
  let dashboard;
  let issues;
  let accuracy;
  let samples;
  let reports;
  let subscriptions;
  try {
    [dashboard, issues, accuracy, samples, reports, subscriptions] = await Promise.all([
      api('/quality/dashboard'),
      api('/quality/issues', { query: { status, level, dimension, limit: 50 } }),
      api('/quality/accuracy'),
      api('/quality/samples', { query: { status: 'pending', limit: 20 } }),
      api('/quality/reports', { query: { limit: 6 } }),
      api('/quality/report-subscriptions'),
    ]);
  } catch (e) {
    page.innerHTML = `<div class="card card-pad">${emptyState('质量看板加载失败', e.message, 'alert-circle')}</div>`;
    return;
  }
  const byLevel = dashboard.open_by_level || {};
  const byDimension = dashboard.open_by_dimension || {};
  const trend = dashboard.trend || [];
  const lastRun = (dashboard.recent_runs || [])[0];

  const levelChips = ['blocker', 'major', 'warn', 'info']
    .filter((key) => byLevel[key])
    .map((key) => `${qualityLevelBadge(key)}<span class="chip">${fmtInt(byLevel[key])}</span>`)
    .join(' ') || '<span class="faint">暂无未关闭问题</span>';
  const dimensionChips = Object.entries(byDimension)
    .map(([key, count]) =>
      `<span class="chip">${esc(QUALITY_DIMENSIONS[key] || key)} ${fmtInt(count)}</span>`).join(' ')
    || '<span class="faint">—</span>';
  const trendBars = trend.length
    ? trend.map((point) => `<div class="trend-col" title="${esc(point.day)} · ${point.score} 分">
        <i style="height:${Math.max(6, Math.round(point.score * 0.64))}px"></i>
        <span>${esc(String(point.day).slice(5))}</span></div>`).join('')
    : '<div class="faint" style="font-size:12px">还没有快照，先运行一次检查。</div>';
  const topRules = (dashboard.top_rules || []).map((rule) => `<tr>
      <td><div class="primary-cell">${esc(rule.name)}</div>
        <div class="sub mono">${esc(rule.code)}</div></td>
      <td class="muted">${esc(QUALITY_DIMENSIONS[rule.dimension] || rule.dimension)}</td>
      <td>${qualityLevelBadge(rule.level)}</td>
      <td><strong>${fmtInt(rule.open)}</strong></td>
    </tr>`).join('');

  const sampleRows = (samples.items || []).map((sample) => `<tr>
      <td>${sample.ci_id
        ? `<a href="#/cis/${esc(sample.ci_id)}">${esc(sample.ci_name || sample.ci_id.slice(0, 8))}</a>
           <div class="sub mono">${esc(sample.ci_type)}</div>`
        : '<span class="faint">—</span>'}</td>
      <td class="mono">${esc(sample.attr_code)}</td>
      <td>${fmtValue(sample.system_value)}</td>
      <td><span class="badge amber">待核验</span></td>
      <td>${can('quality:write')
        ? `<button class="btn btn-sm" data-sample="${sample.id}">核验</button>` : ''}</td>
    </tr>`).join('');
  const reportRows = (reports || []).map((report) => `<tr>
      <td>${report.period_type === 'weekly'
        ? '<span class="badge blue">周报</span>' : '<span class="badge muted">日报</span>'}</td>
      <td class="nowrap">${esc(report.period_start)}${report.period_type === 'weekly'
        ? ` ~ ${esc(report.period_end)}` : ''}</td>
      <td class="muted nowrap">${relTime(report.generated_at)}</td>
      <td class="nowrap"><button class="btn btn-sm" data-report="${report.id}"
        data-report-name="quality-${esc(report.period_type)}-${esc(report.period_start)}.csv">导出</button></td>
    </tr>`).join('');

  page.innerHTML = `
    <div class="page-head">
      <div><h2>质量看板</h2>
        <p>${lastRun
          ? `最近一次检查 ${relTime(lastRun.finished_at || lastRun.started_at)} · 评估 ${fmtInt(lastRun.evaluated)} 个 CI`
          : '还没有运行过质量检查'}</p>
      </div>
      <div class="actions">
        ${can('quality:write') ? `<button class="btn btn-primary" id="q-run">${ic('play', 15)} 立即检查</button>` : ''}
        <button class="btn" id="q-refresh">${ic('refresh', 15)} 刷新</button>
      </div>
    </div>
    <div class="kpi-grid">
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">平均质量分</span>
          <span class="kpi-icon">${ic('check-circle', 17)}</span></div>
        <div class="kpi-value">${fmtInt(dashboard.average_score)}</div>
        <div class="kpi-foot">${fmtInt(dashboard.scored_cis)} / ${fmtInt(dashboard.total_cis)} 个 CI 已评分</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">未关闭问题</span>
          <span class="kpi-icon">${ic('alert-circle', 17)}</span></div>
        <div class="kpi-value">${fmtInt(dashboard.open_issues)}</div>
        <div class="kpi-foot">${fmtInt(byLevel.blocker || 0)} 阻断 · ${fmtInt(byLevel.major || 0)} 严重</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">评分覆盖率</span>
          <span class="kpi-icon">${ic('activity', 17)}</span></div>
        <div class="kpi-value">${dashboard.coverage}%</div>
        <div class="kpi-foot">时效性 ${dashboard.timeliness}% · 7 天内更新</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">闭环率（30 天）</span>
          <span class="kpi-icon">${ic('link', 17)}</span></div>
        <div class="kpi-value">${dashboard.closure_rate}%</div>
        <div class="kpi-foot">已解决 / 全部命中</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">抽检准确率</span>
          <span class="kpi-icon">${ic('search', 17)}</span></div>
        <div class="kpi-value">${accuracy.samples ? accuracy.rate + '%' : '—'}</div>
        <div class="kpi-foot">已核验 ${fmtInt(accuracy.checked)} / ${fmtInt(accuracy.samples)}
          · 完成度 ${accuracy.completion}%</div>
      </div>
    </div>
    <div class="grid-2" style="margin-top:16px">
      <div class="card card-pad">
        <div class="card-head"><h3>问题分布</h3></div>
        <div class="account-meta" style="margin-top:12px">${levelChips}</div>
        <div class="account-meta" style="margin-top:8px">${dimensionChips}</div>
      </div>
      <div class="card card-pad">
        <div class="card-head"><h3>质量趋势（14 天）</h3></div>
        <div class="trend">${trendBars}</div>
      </div>
    </div>
    <div class="card" style="margin-top:16px">
      <div class="card-pad" style="padding-bottom:0"><div class="card-head"><h3>高频问题规则</h3></div></div>
      <div class="table-wrap"><table class="table">
        <thead><tr><th>规则</th><th>维度</th><th>级别</th><th>未关闭</th></tr></thead>
        <tbody>${topRules || '<tr><td colspan="4" class="faint">暂无命中规则</td></tr>'}</tbody>
      </table></div>
    </div>
    <div class="card" style="margin-top:16px">
      <div class="toolbar" style="margin:0;border-bottom:1px solid var(--border)">
        <select id="q-status">
          ${[['open', '未关闭'], ['resolved', '已解决'], ['ignored', '已忽略']].map(([value, label]) =>
            `<option value="${value}" ${status === value ? 'selected' : ''}>${label}</option>`).join('')}
        </select>
        <select id="q-level">
          <option value="">全部级别</option>
          ${Object.entries(QUALITY_LEVELS).map(([value, meta]) =>
            `<option value="${value}" ${level === value ? 'selected' : ''}>${meta[0]}</option>`).join('')}
        </select>
        <select id="q-dim">
          <option value="">全部维度</option>
          ${Object.entries(QUALITY_DIMENSIONS).map(([value, label]) =>
            `<option value="${value}" ${dimension === value ? 'selected' : ''}>${label}</option>`).join('')}
        </select>
        <div class="spacer"></div>
        <span class="muted">共 ${fmtInt(issues.total)} 条</span>
      </div>
      <div class="table-wrap"><table class="table">
        <thead><tr><th>级别</th><th>规则 / 问题</th><th>CI</th><th>维度</th><th>最近发现</th><th></th></tr></thead>
        <tbody>
          ${(issues.items || []).length ? issues.items.map((issue) => `
            <tr>
              <td>${qualityLevelBadge(issue.level)}</td>
              <td><div class="primary-cell">${esc(issue.rule_name)}</div>
                <div class="sub">${esc(issue.message || '')}</div></td>
              <td>${issue.ci_id
                ? `<a href="#/cis/${esc(issue.ci_id)}">${esc(issue.ci_name || issue.ci_id.slice(0, 8))}</a>
                   <div class="sub mono">${esc(issue.ci_type || '')}</div>`
                : '<span class="faint">—</span>'}</td>
              <td class="muted">${esc(QUALITY_DIMENSIONS[issue.dimension] || issue.dimension)}</td>
              <td class="muted nowrap">${relTime(issue.last_seen_at)}</td>
              <td class="nowrap">${status === 'open' && can('quality:write')
                ? `<button class="btn btn-sm" data-task="${esc(issue.id)}">转任务</button>
                   <button class="btn btn-sm" data-ignore="${esc(issue.id)}">忽略</button>` : ''}</td>
            </tr>`).join('')
            : '<tr><td colspan="6" class="faint">当前筛选下没有问题</td></tr>'}
        </tbody>
      </table></div>
    </div>
    <div class="grid-2" style="margin-top:16px">
      <div class="card card-pad">
        <div class="card-head"><h3>准确率抽检 · ${esc(accuracy.period)}</h3>
          <div class="spacer"></div>
          ${can('quality:write') ? `<button class="btn btn-sm" id="q-sample-gen">生成月度样本</button>` : ''}
        </div>
        <p class="faint" style="font-size:11.5px;margin:6px 0 12px">
          每类按 95% 置信度抽 84 条；核验值由服务端与冻结的系统值比对，不能手工改数。
        </p>
        <div class="account-meta" style="margin-bottom:10px">
          <span class="chip">样本 ${fmtInt(accuracy.samples)}</span>
          <span class="chip">已核验 ${fmtInt(accuracy.checked)}</span>
          <span class="chip">正确 ${fmtInt(accuracy.correct)}</span>
        </div>
        <div class="table-wrap" style="max-height:300px;overflow:auto"><table class="table">
          <thead><tr><th>CI</th><th>属性</th><th>系统值</th><th>状态</th><th></th></tr></thead>
          <tbody>${sampleRows || '<tr><td colspan="5" class="faint">当前周期没有待核验样本</td></tr>'}</tbody>
        </table></div>
      </div>
      <div class="card card-pad">
        <div class="card-head"><h3>质量报告</h3>
          <div class="spacer"></div>
          ${can('quality:write') ? `<button class="btn btn-sm" id="q-report-daily">生成日报</button>
          <button class="btn btn-sm" id="q-report-weekly">生成周报</button>` : ''}
        </div>
        <p class="faint" style="font-size:11.5px;margin:6px 0 12px">
          报告生成时冻结指标，可导出 CSV；订阅按日/周推送邮件（需配置 spring.mail.host）。
        </p>
        <div class="table-wrap"><table class="table">
          <thead><tr><th>类型</th><th>期间</th><th>生成时间</th><th></th></tr></thead>
          <tbody>${reportRows || '<tr><td colspan="4" class="faint">还没有生成过报告</td></tr>'}</tbody>
        </table></div>
        <div class="account-meta" style="margin-top:12px">
          ${(subscriptions || []).length
            ? subscriptions.map((sub) => `<span class="chip">${sub.period_type === 'weekly' ? '周报' : '日报'} · ${esc(sub.recipients)}</span>`).join(' ')
            : '<span class="faint" style="font-size:11.5px">未配置订阅</span>'}
          ${can('quality:write') ? `<button class="btn btn-sm" id="q-subscribe">新增订阅</button>` : ''}
        </div>
      </div>
    </div>`;

  const applyFilters = () => {
    const params = new URLSearchParams();
    const nextStatus = page.querySelector('#q-status').value;
    const nextLevel = page.querySelector('#q-level').value;
    const nextDimension = page.querySelector('#q-dim').value;
    if (nextStatus && nextStatus !== 'open') params.set('status', nextStatus);
    if (nextLevel) params.set('level', nextLevel);
    if (nextDimension) params.set('dimension', nextDimension);
    location.hash = `#/quality${params.toString() ? '?' + params.toString() : ''}`;
  };
  ['#q-status', '#q-level', '#q-dim'].forEach((selector) =>
    page.querySelector(selector).addEventListener('change', applyFilters));
  page.querySelector('#q-refresh').addEventListener('click', () => route());

  const runButton = page.querySelector('#q-run');
  if (runButton) {
    runButton.addEventListener('click', async () => {
      runButton.disabled = true;
      runButton.innerHTML = '<span class="spinner"></span> 检查中';
      try {
        const result = await api('/quality/run', {
          method: 'POST', body: { scope: 'all', trigger: 'manual' },
        });
        toast(`评估 ${fmtInt(result.evaluated)} 个 CI，新增 ${fmtInt(result.opened)}，关闭 ${fmtInt(result.resolved)}`, 'ok', '质量检查完成');
        await route();
      } catch (e) {
        toast(e.message, 'err');
        runButton.disabled = false;
        runButton.textContent = '立即检查';
      }
    });
  }
  page.querySelectorAll('[data-task]').forEach((button) => button.addEventListener('click', async () => {
    button.disabled = true;
    try {
      const task = await api('/governance/tasks', {
        method: 'POST', body: { issue_id: button.dataset.task },
      });
      toast(`已生成治理任务「${task.title}」，可在治理任务页跟踪`, 'ok');
      button.textContent = '已转任务';
    } catch (e) {
      toast(e.message, 'err');
      button.disabled = false;
    }
  }));
  page.querySelectorAll('[data-ignore]').forEach((button) => button.addEventListener('click', async () => {
    if (!await confirmDialog({
      title: '忽略质量问题',
      message: '忽略后该问题不再计入评分，并在后续检查中保持忽略状态。',
      confirmText: '忽略',
    })) return;
    try {
      await api(`/quality/issues/${button.dataset.ignore}/ignore`, { method: 'POST' });
      toast('已忽略该问题', 'ok');
      await route();
    } catch (e) { toast(e.message, 'err'); }
  }));

  const sampleGen = page.querySelector('#q-sample-gen');
  if (sampleGen) {
    sampleGen.addEventListener('click', async () => {
      sampleGen.disabled = true;
      try {
        const result = await api('/quality/samples/generate', { method: 'POST', body: {} });
        toast(`${result.period} 新增 ${fmtInt(result.generated)} 条抽检样本`, 'ok', '抽样完成');
        await route();
      } catch (e) {
        toast(e.message, 'err');
        sampleGen.disabled = false;
      }
    });
  }
  page.querySelectorAll('[data-sample]').forEach((button) => button.addEventListener('click', () => {
    const sample = (samples.items || []).find((row) => row.id === Number(button.dataset.sample));
    if (sample) openSampleVerify(sample);
  }));

  const generateReport = async (periodType) => {
    try {
      const report = await api('/quality/reports/generate', {
        method: 'POST', body: { period_type: periodType },
      });
      toast(`${periodType === 'weekly' ? '周报' : '日报'} ${report.period_start} 已生成`, 'ok');
      await route();
    } catch (e) { toast(e.message, 'err'); }
  };
  const dailyBtn = page.querySelector('#q-report-daily');
  if (dailyBtn) dailyBtn.addEventListener('click', () => generateReport('daily'));
  const weeklyBtn = page.querySelector('#q-report-weekly');
  if (weeklyBtn) weeklyBtn.addEventListener('click', () => generateReport('weekly'));
  page.querySelectorAll('[data-report]').forEach((button) => button.addEventListener('click', () =>
    downloadFile(`/quality/reports/${button.dataset.report}/export`, button.dataset.reportName)));

  const subscribeBtn = page.querySelector('#q-subscribe');
  if (subscribeBtn) subscribeBtn.addEventListener('click', () => openSubscriptionModal());
}

function openSubscriptionModal() {
  const modal = openModal(`
    <div class="modal-head">
      <div><h3>新增报告订阅</h3><p>报告生成后按订阅推送；未配置 SMTP 时记录为 skipped。</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      <div class="field"><label>订阅名称<span class="req">*</span></label>
        <input id="sub-name" placeholder="如：数据治理组"></div>
      <div class="form-grid">
        <div class="field"><label>报告类型</label>
          <select id="sub-period">
            <option value="daily">日报</option>
            <option value="weekly">周报</option>
          </select></div>
        <div class="field"><label>收件人<span class="req">*</span></label>
          <input id="sub-recipients" placeholder="a@example.com,b@example.com"></div>
      </div>
    </div>
    <div class="modal-foot">
      <div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn btn-primary" id="sub-save">保存订阅</button>
    </div>`);
  const save = modal.querySelector('#sub-save');
  save.addEventListener('click', async () => {
    const name = modal.querySelector('#sub-name').value.trim();
    const recipients = modal.querySelector('#sub-recipients').value.trim();
    if (!name || !recipients) {
      toast('请填写订阅名称与收件人', 'err');
      return;
    }
    save.disabled = true;
    try {
      await api('/quality/report-subscriptions', {
        method: 'POST',
        body: { name, period_type: modal.querySelector('#sub-period').value, recipients },
      });
      closeModal();
      toast('订阅已保存', 'ok');
      await route();
    } catch (e) {
      toast(e.message, 'err');
      save.disabled = false;
    }
  });
}

function openSampleVerify(sample) {
  const original = sample.system_value;
  const initial = original === null || original === undefined ? ''
    : typeof original === 'object' ? JSON.stringify(original) : String(original);
  const modal = openModal(`
    <div class="modal-head">
      <div><h3>核验抽检样本</h3>
        <p>${esc(sample.ci_name || sample.ci_id)} · <span class="mono">${esc(sample.attr_code)}</span></p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      <div class="field"><label>系统值（冻结）</label>
        <input value="${esc(initial)}" disabled></div>
      <div class="field"><label>实际值<span class="req">*</span></label>
        <input id="sample-actual" value="${esc(initial)}" placeholder="在源系统中核验到的值"></div>
      <div class="field"><label>备注</label>
        <input id="sample-note" placeholder="核验方式 / 数据来源"></div>
      <p class="faint" style="font-size:11.5px">提交后由服务端比对，结论不可再修改。</p>
    </div>
    <div class="modal-foot">
      <div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn btn-primary" id="sample-submit">提交核验</button>
    </div>`);
  const submit = modal.querySelector('#sample-submit');
  submit.addEventListener('click', async () => {
    const raw = modal.querySelector('#sample-actual').value;
    let actual = raw;
    if (original === null || original === undefined) actual = raw === '' ? null : raw;
    else if (typeof original === 'number') actual = Number(raw);
    else if (typeof original === 'boolean') actual = raw === 'true';
    else if (typeof original === 'object') {
      try { actual = JSON.parse(raw); } catch { toast('对象值需为合法 JSON', 'err'); return; }
    }
    submit.disabled = true;
    try {
      const result = await api(`/quality/samples/${sample.id}`, {
        method: 'PUT',
        body: { actual_value: actual, note: modal.querySelector('#sample-note').value.trim() || null },
      });
      closeModal();
      toast(result.verified ? '核验一致，计入准确率' : '核验不一致，已计入准确率分母',
        result.verified ? 'ok' : 'info');
      await route();
    } catch (e) {
      toast(e.message, 'err');
      submit.disabled = false;
    }
  });
}

/* ------------------------------------------------------------------ */
/* Governance                                                          */
/* ------------------------------------------------------------------ */

const TASK_STATUS_META = {
  open: ['待处理', 'amber'],
  assigned: ['已指派', 'blue'],
  fixed: ['待复核', 'blue'],
  verified: ['已复核', 'green'],
  closed: ['已关闭', 'muted'],
  ignored: ['已忽略', 'muted'],
};

const TASK_PRIORITY_META = {
  P0: ['P0 紧急', 'red'],
  P1: ['P1 高', 'amber'],
  P2: ['P2 中', 'blue'],
  P3: ['P3 低', 'muted'],
};

const CONFLICT_STATUS_META = {
  open: '待处理',
  manual_resolved: '人工已裁决',
  auto_resolved: '自动裁决',
  ignored: '已忽略',
};

function taskStatusBadge(status) {
  const [label, tone] = TASK_STATUS_META[status] || [status || '—', 'muted'];
  return `<span class="badge ${tone}">${label}</span>`;
}

function taskPriorityBadge(priority) {
  const [label, tone] = TASK_PRIORITY_META[priority] || [priority || '—', 'muted'];
  return `<span class="badge ${tone}">${label}</span>`;
}

function commentModal({ title, message, placeholder = '', required = false,
                        confirmText = '提交', withReview = false }) {
  return new Promise((resolve) => {
    const modal = openModal(`
      <div class="modal-head">
        <div><h3>${esc(title)}</h3>${message ? `<p>${esc(message)}</p>` : ''}</div>
        <button class="icon-btn" data-close>${ic('x', 18)}</button>
      </div>
      <div class="modal-body">
        ${withReview ? `<div class="field"><label>复核结论</label>
          <select id="cm-passed">
            <option value="true">通过（同时关闭关联质量问题）</option>
            <option value="false">不通过，退回处理</option>
          </select></div>` : ''}
        <div class="field"><label>备注${required ? '<span class="req">*</span>' : ''}</label>
          <textarea id="cm-comment" rows="3" placeholder="${esc(placeholder)}"></textarea></div>
      </div>
      <div class="modal-foot">
        <div class="spacer"></div>
        <button class="btn" data-close>取消</button>
        <button class="btn btn-primary" id="cm-ok">${esc(confirmText)}</button>
      </div>`);
    const done = (value) => { closeModal(); resolve(value); };
    modal.querySelectorAll('[data-close]').forEach((button) =>
      button.addEventListener('click', () => done(null)));
    modal.querySelector('#cm-ok').addEventListener('click', () => {
      const comment = modal.querySelector('#cm-comment').value.trim();
      const passed = withReview
        ? modal.querySelector('#cm-passed').value === 'true' : undefined;
      if (required && !comment) { toast('请填写备注', 'err'); return; }
      done({ comment: comment || null, passed });
    });
    setTimeout(() => modal.querySelector('#cm-comment')?.focus(), 40);
  });
}

function assignModal(task) {
  return new Promise((resolve) => {
    const modal = openModal(`
      <div class="modal-head">
        <div><h3>指派任务</h3><p>${esc(task.title)}</p></div>
        <button class="icon-btn" data-close>${ic('x', 18)}</button>
      </div>
      <div class="modal-body">
        <div class="field"><label>负责人<span class="req">*</span></label>
          <input id="as-assignee" value="${esc(task.assignee || '')}" placeholder="域账号 / 姓名"></div>
        <div class="field"><label>备注</label>
          <input id="as-comment" placeholder="可选的指派说明"></div>
      </div>
      <div class="modal-foot">
        <div class="spacer"></div>
        <button class="btn" data-close>取消</button>
        <button class="btn btn-primary" id="as-ok">指派</button>
      </div>`);
    const done = (value) => { closeModal(); resolve(value); };
    modal.querySelectorAll('[data-close]').forEach((button) =>
      button.addEventListener('click', () => done(null)));
    modal.querySelector('#as-ok').addEventListener('click', () => {
      const assignee = modal.querySelector('#as-assignee').value.trim();
      if (!assignee) { toast('请填写负责人', 'err'); return; }
      done({ assignee, comment: modal.querySelector('#as-comment').value.trim() || null });
    });
    setTimeout(() => modal.querySelector('#as-assignee')?.focus(), 40);
  });
}

async function viewGovernance(page, query) {
  const tab = query?.get('tab') === 'conflicts' ? 'conflicts' : 'tasks';
  page.innerHTML = loadingState(tab === 'conflicts' ? '加载冲突队列' : '加载治理任务');
  try {
    if (tab === 'conflicts') await renderConflicts(page, query);
    else await renderTasks(page, query);
  } catch (e) {
    page.innerHTML = `<div class="card card-pad">${emptyState('治理页面加载失败', e.message, 'alert-circle')}</div>`;
  }
}

function governanceTabs(active) {
  return `<div class="tabs">
      <div class="tab ${active === 'tasks' ? 'active' : ''}" data-go-tab="tasks">治理任务</div>
      <div class="tab ${active === 'conflicts' ? 'active' : ''}" data-go-tab="conflicts">冲突仲裁</div>
    </div>`;
}

function bindGovernanceTabs(page) {
  page.querySelectorAll('[data-go-tab]').forEach((node) => node.addEventListener('click', () => {
    location.hash = node.dataset.goTab === 'conflicts'
      ? '#/governance?tab=conflicts' : '#/governance';
  }));
}

async function renderTasks(page, query) {
  const status = query?.get('status') || '';
  const priority = query?.get('priority') || '';
  const overdue = query?.get('overdue') === '1';
  const [metrics, tasks] = await Promise.all([
    api('/governance/metrics'),
    api('/governance/tasks', {
      query: { status, priority, overdue: overdue ? 'true' : '', limit: 100 },
    }),
  ]);
  const rows = (tasks.items || []).map((task) => {
    const actions = [];
    if (can('quality:write')) {
      if (['open', 'assigned'].includes(task.status)) {
        actions.push(`<button class="btn btn-sm" data-assign="${esc(task.id)}">指派</button>`);
        actions.push(`<button class="btn btn-sm" data-fix="${esc(task.id)}">提交修复</button>`);
      }
      if (task.status === 'fixed') {
        actions.push(`<button class="btn btn-sm btn-primary" data-verify="${esc(task.id)}">复核</button>`);
      }
      if (['fixed', 'verified'].includes(task.status)) {
        actions.push(`<button class="btn btn-sm" data-close="${esc(task.id)}">关闭</button>`);
      }
      if (['closed', 'ignored'].includes(task.status)) {
        actions.push(`<button class="btn btn-sm" data-reopen="${esc(task.id)}">重新打开</button>`);
      }
      if (!['closed', 'ignored'].includes(task.status)) {
        actions.push(`<button class="btn btn-sm" data-task-ignore="${esc(task.id)}">忽略</button>`);
      }
    }
    return `<tr>
      <td><div class="primary-cell"><a href="#" data-task-detail="${esc(task.id)}">${esc(task.title)}</a></div>
        <div class="sub">${task.ci_id
          ? `CI <a href="#/cis/${esc(task.ci_id)}">${esc(task.ci_name || task.ci_id.slice(0, 8))}</a>`
          : ''}${task.issue_id ? ' · 来自质量问题' : ''}</div></td>
      <td>${taskPriorityBadge(task.priority)}</td>
      <td>${task.assignee ? esc(task.assignee) : '<span class="faint">未指派</span>'}</td>
      <td>${taskStatusBadge(task.status)}</td>
      <td class="muted nowrap">${task.due_at ? relTime(task.due_at) : '—'}
        ${task.overdue ? '<span class="badge red">逾期</span>' : ''}</td>
      <td class="nowrap">${actions.join(' ') || '<span class="faint">—</span>'}</td>
    </tr>`;
  }).join('');

  page.innerHTML = `
    ${governanceTabs('tasks')}
    <div class="page-head">
      <div><h2>治理任务</h2>
        <p>质量问题自动生成 blocker/major 任务；关闭前需完成修复与复核。</p></div>
      <div class="actions">
        <button class="btn" id="go-refresh">${ic('refresh', 15)} 刷新</button>
      </div>
    </div>
    <div class="kpi-grid">
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">未关闭任务</span>
          <span class="kpi-icon">${ic('check', 17)}</span></div>
        <div class="kpi-value">${fmtInt(metrics.open)}</div>
        <div class="kpi-foot">共 ${fmtInt(metrics.total)} 个任务</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">SLA 逾期</span>
          <span class="kpi-icon">${ic('clock', 17)}</span></div>
        <div class="kpi-value">${fmtInt(metrics.overdue)}</div>
        <div class="kpi-foot">${metrics.overdue ? '需要尽快处理' : '暂无逾期任务'}</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">平均处理时长</span>
          <span class="kpi-icon">${ic('activity', 17)}</span></div>
        <div class="kpi-value">${metrics.avg_resolution_hours}<span class="kpi-unit">h</span></div>
        <div class="kpi-foot">按已关闭任务计算</div>
      </div>
      <div class="card kpi">
        <div class="kpi-top"><span class="kpi-label">近 7 天关闭</span>
          <span class="kpi-icon">${ic('check-circle', 17)}</span></div>
        <div class="kpi-value">${fmtInt(metrics.closed_last_week)}</div>
        <div class="kpi-foot">闭环率 ${metrics.closed_rate}% · 新建 ${fmtInt(metrics.created_last_week)}</div>
      </div>
    </div>
    <div class="card" style="margin-top:16px">
      <div class="toolbar" style="margin:0;border-bottom:1px solid var(--border)">
        <select id="go-status">
          <option value="">全部状态</option>
          ${Object.entries(TASK_STATUS_META).map(([value, meta]) =>
            `<option value="${value}" ${status === value ? 'selected' : ''}>${meta[0]}</option>`).join('')}
        </select>
        <select id="go-priority">
          <option value="">全部优先级</option>
          ${Object.entries(TASK_PRIORITY_META).map(([value, meta]) =>
            `<option value="${value}" ${priority === value ? 'selected' : ''}>${meta[0]}</option>`).join('')}
        </select>
        <label class="inline"><input type="checkbox" id="go-overdue" ${overdue ? 'checked' : ''}> 只看逾期</label>
        <div class="spacer"></div>
        <span class="muted">共 ${fmtInt(tasks.total)} 条</span>
      </div>
      <div class="table-wrap"><table class="table">
        <thead><tr><th>任务</th><th>优先级</th><th>负责人</th><th>状态</th><th>SLA</th><th>操作</th></tr></thead>
        <tbody>${rows || '<tr><td colspan="6" class="faint">当前筛选下没有治理任务</td></tr>'}</tbody>
      </table></div>
    </div>`;

  bindGovernanceTabs(page);
  const apply = () => {
    const params = new URLSearchParams();
    const nextStatus = page.querySelector('#go-status').value;
    const nextPriority = page.querySelector('#go-priority').value;
    const nextOverdue = page.querySelector('#go-overdue').checked;
    if (nextStatus) params.set('status', nextStatus);
    if (nextPriority) params.set('priority', nextPriority);
    if (nextOverdue) params.set('overdue', '1');
    location.hash = `#/governance${params.toString() ? '?' + params.toString() : ''}`;
  };
  ['#go-status', '#go-priority', '#go-overdue'].forEach((selector) =>
    page.querySelector(selector).addEventListener('change', apply));
  page.querySelector('#go-refresh').addEventListener('click', () => route());

  const reload = async (message) => {
    toast(message, 'ok');
    await route();
  };
  page.querySelectorAll('[data-assign]').forEach((button) => button.addEventListener('click', async () => {
    const task = (tasks.items || []).find((item) => item.id === button.dataset.assign);
    const value = await assignModal(task);
    if (!value) return;
    try {
      await api(`/governance/tasks/${button.dataset.assign}/assign`, { method: 'POST', body: value });
      await reload('已指派');
    } catch (e) { toast(e.message, 'err'); }
  }));
  page.querySelectorAll('[data-fix]').forEach((button) => button.addEventListener('click', async () => {
    const value = await commentModal({
      title: '提交修复', message: '说明修复内容，等待治理员复核。',
      placeholder: '例如：已补全负责人并重新采集', confirmText: '提交修复',
    });
    if (!value) return;
    try {
      await api(`/governance/tasks/${button.dataset.fix}/fix`, { method: 'POST', body: value });
      await reload('已提交修复');
    } catch (e) { toast(e.message, 'err'); }
  }));
  page.querySelectorAll('[data-verify]').forEach((button) => button.addEventListener('click', async () => {
    const value = await commentModal({
      title: '复核任务', message: '通过会同时关闭关联质量问题；不通过则退回处理。',
      placeholder: '复核说明', confirmText: '提交复核', withReview: true,
    });
    if (!value) return;
    try {
      await api(`/governance/tasks/${button.dataset.verify}/verify`, { method: 'POST', body: value });
      await reload(value.passed ? '复核通过' : '已退回处理');
    } catch (e) { toast(e.message, 'err'); }
  }));
  page.querySelectorAll('[data-close]').forEach((button) => {
    if (!button.dataset.close) return;
    button.addEventListener('click', async () => {
      const value = await commentModal({
        title: '关闭任务', message: '确认修复已生效。', confirmText: '关闭',
      });
      if (!value) return;
      try {
        await api(`/governance/tasks/${button.dataset.close}/close`, { method: 'POST', body: value });
        await reload('任务已关闭');
      } catch (e) { toast(e.message, 'err'); }
    });
  });
  page.querySelectorAll('[data-reopen]').forEach((button) => button.addEventListener('click', async () => {
    try {
      await api(`/governance/tasks/${button.dataset.reopen}/reopen`, { method: 'POST', body: {} });
      await reload('任务已重新打开');
    } catch (e) { toast(e.message, 'err'); }
  }));
  page.querySelectorAll('[data-task-ignore]').forEach((button) => button.addEventListener('click', async () => {
    const value = await commentModal({
      title: '忽略任务', message: '忽略需填写理由，质量问题本身不会自动忽略。',
      placeholder: '忽略原因', required: true, confirmText: '忽略',
    });
    if (!value) return;
    try {
      await api(`/governance/tasks/${button.dataset.taskIgnore}/ignore`, { method: 'POST', body: value });
      await reload('任务已忽略');
    } catch (e) { toast(e.message, 'err'); }
  }));
  page.querySelectorAll('[data-task-detail]').forEach((node) => node.addEventListener('click', async (event) => {
    event.preventDefault();
    try {
      const detail = await api(`/governance/tasks/${node.dataset.taskDetail}`);
      openTaskDetail(detail);
    } catch (e) { toast(e.message, 'err'); }
  }));
}

function openTaskDetail(detail) {
  const task = detail.task || {};
  const events = detail.events || [];
  openModal(`
    <div class="modal-head">
      <div><h3>${esc(task.title)}</h3>
        <p>${taskStatusBadge(task.status)} ${taskPriorityBadge(task.priority)}
          ${task.overdue ? '<span class="badge red">逾期</span>' : ''}</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      ${task.description ? `<p class="muted">${esc(task.description)}</p>` : ''}
      <div class="account-meta" style="margin:12px 0">
        <span class="chip">负责人 ${esc(task.assignee || '未指派')}</span>
        <span class="chip">截止 ${task.due_at ? relTime(task.due_at) : '—'}</span>
        <span class="chip">创建于 ${relTime(task.created_at)}</span>
      </div>
      ${task.comment ? `<p class="faint" style="font-size:12px">最新备注：${esc(task.comment)}</p>` : ''}
      <div class="timeline">
        ${events.length ? events.map((event) => `
          <div class="timeline-item">
            <span class="timeline-dot"></span>
            <div>
              <div class="primary-cell">${esc(TASK_EVENT_LABELS[event.action] || event.action)}
                ${event.from_status ? `<span class="faint">${esc(event.from_status)} → </span>` : ''}
                ${taskStatusBadge(event.to_status)}</div>
              <div class="sub">${esc(event.actor || 'system')} · ${relTime(event.created_at)}</div>
              ${event.comment ? `<div class="sub">${esc(event.comment)}</div>` : ''}
            </div>
          </div>`).join('')
          : '<p class="faint">暂无流转记录</p>'}
      </div>
    </div>
    <div class="modal-foot">
      <div class="spacer"></div>
      <button class="btn btn-primary" data-close>关闭</button>
    </div>`);
}

const TASK_EVENT_LABELS = {
  create: '创建任务', assign: '指派', fix: '提交修复', verify: '复核',
  close: '关闭', ignore: '忽略', reopen: '重新打开',
};

async function renderConflicts(page, query) {
  const status = query?.get('status') || 'open';
  const data = await api('/reconcile/conflicts', { query: { status, limit: 50 } });
  const rows = (data.items || []).map((conflict) => {
    const candidates = (conflict.candidates || []).map((candidate, index) => {
      const label = `${candidate.source || '未知来源'} · ${fmtValueInline(candidate.value)}`;
      const confidence = candidate.confidence === null || candidate.confidence === undefined
        ? '' : ` <span class="faint">@${esc(String(candidate.confidence))}</span>`;
      return can('quality:write') && conflict.status === 'open'
        ? `<button class="chip chip-action" data-adopt="${esc(conflict.id)}" data-index="${index}"
             title="采用该候选值">${esc(label)}${confidence}</button>`
        : `<span class="chip">${esc(label)}${confidence}</span>`;
    }).join(' ');
    const resolution = conflict.resolution || {};
    return `<tr>
      <td>${conflict.ci_id
        ? `<a href="#/cis/${esc(conflict.ci_id)}">${esc(conflict.ci_name || conflict.ci_id.slice(0, 8))}</a>
           <div class="sub mono">${esc(conflict.ci_type || '')}</div>`
        : '<span class="faint">—</span>'}</td>
      <td><span class="mono">${esc(conflict.attr_code)}</span></td>
      <td><div class="candidate-list">${candidates || '<span class="faint">无候选</span>'}</div></td>
      <td>${relTime(conflict.created_at)}
        ${conflict.resolved_by ? `<div class="sub">${esc(conflict.resolved_by)} · ${esc(resolution.decision || '')}</div>` : ''}</td>
      <td class="nowrap">${conflict.status === 'open' && can('quality:write') ? `
        <button class="btn btn-sm" data-keep="${esc(conflict.id)}">保留现值</button>
        <button class="btn btn-sm" data-conflict-ignore="${esc(conflict.id)}">忽略</button>` : '—'}</td>
    </tr>`;
  }).join('');

  page.innerHTML = `
    ${governanceTabs('conflicts')}
    <div class="page-head">
      <div><h2>冲突仲裁</h2>
        <p>同一属性被多个来源以不同值上报时进入队列；人工决策会写入 CI 历史与审计。</p></div>
      <div class="actions">
        <select id="cf-status">
          ${[['open', '待处理'], ['manual_resolved', '人工已裁决'],
             ['auto_resolved', '自动裁决'], ['ignored', '已忽略']].map(([value, label]) =>
            `<option value="${value}" ${status === value ? 'selected' : ''}>${label}</option>`).join('')}
        </select>
        <button class="btn" id="cf-refresh">${ic('refresh', 15)} 刷新</button>
      </div>
    </div>
    <div class="account-meta" style="margin-bottom:14px">
      ${Object.entries(data.by_status || {}).map(([key, count]) =>
        `<span class="chip">${esc(CONFLICT_STATUS_META[key] || key)} ${fmtInt(count)}</span>`).join(' ')
        || '<span class="faint">暂无冲突</span>'}
    </div>
    <div class="card">
      <div class="table-wrap"><table class="table">
        <thead><tr><th>CI</th><th>属性</th><th>候选值（点击即采用）</th><th>发现时间</th><th>操作</th></tr></thead>
        <tbody>${rows || '<tr><td colspan="5" class="faint">当前筛选下没有冲突</td></tr>'}</tbody>
      </table></div>
    </div>`;

  bindGovernanceTabs(page);
  page.querySelector('#cf-status').addEventListener('change', (event) => {
    location.hash = `#/governance?tab=conflicts&status=${event.target.value}`;
  });
  page.querySelector('#cf-refresh').addEventListener('click', () => route());

  const resolve = async (id, body, message) => {
    try {
      await api(`/reconcile/conflicts/${id}/resolve`, { method: 'POST', body });
      toast(message, 'ok');
      await route();
    } catch (e) { toast(e.message, 'err'); }
  };
  page.querySelectorAll('[data-adopt]').forEach((button) => button.addEventListener('click', async () => {
    const conflict = (data.items || []).find((item) => item.id === button.dataset.adopt);
    const candidate = (conflict?.candidates || [])[Number(button.dataset.index)];
    if (!await confirmDialog({
      title: '采用候选值',
      message: `${conflict?.attr_code} ← ${candidate?.source || ''} ${fmtValueInline(candidate?.value)}`,
      confirmText: '采用并写回',
    })) return;
    await resolve(button.dataset.adopt,
      { decision: 'candidate', candidate_index: Number(button.dataset.index) }, '已采用候选值');
  }));
  page.querySelectorAll('[data-keep]').forEach((button) => button.addEventListener('click', async () => {
    if (!await confirmDialog({
      title: '保留现值', message: '不修改 CI，仅关闭该冲突记录。', confirmText: '保留',
    })) return;
    await resolve(button.dataset.keep, { decision: 'keep' }, '已保留现值');
  }));
  page.querySelectorAll('[data-conflict-ignore]').forEach((button) => button.addEventListener('click', async () => {
    const value = await commentModal({
      title: '忽略冲突', message: '仅关闭队列记录，不修改 CI。',
      placeholder: '忽略原因', required: true, confirmText: '忽略',
    });
    if (!value) return;
    await resolve(button.dataset.conflictIgnore,
      { decision: 'ignore', comment: value.comment }, '冲突已忽略');
  }));
}

function fmtValueInline(value) {
  if (value === null || value === undefined) return '—';
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}

/* ------------------------------------------------------------------ */
/* Discovery                                                           */
/* ------------------------------------------------------------------ */

async function viewDiscovery(page) {
  page.innerHTML = loadingState('加载采集配置');
  const [accounts, providers, tasks, runs] = await Promise.all([
    api('/discovery/cloud-accounts').catch(() => []),
    api('/discovery/providers').catch(() => []),
    api('/discovery/collect-tasks').catch(() => []),
    api('/discovery/runs/recent', { query: { limit: 20 } }).catch(() => []),
  ]);
  state.providers = providers;
  const providerMap = new Map(providers.map((p) => [p.code, p]));
  let tab = 'accounts';

  page.innerHTML = `
    <div class="page-head"><div><h2>云采集</h2>
      <p>接入公有云与 Kubernetes，自动发现资源并写入统一模型</p></div>
      <div class="actions">
        ${can('discovery:write') ? `<button class="btn btn-primary" id="account-add">${ic('plus', 16)} 添加云账号</button>` : ''}
      </div>
    </div>
    <div class="tabs">
      <div class="tab active" data-tab="accounts">云账号 <span class="faint">${accounts.length}</span></div>
      <div class="tab" data-tab="tasks">采集任务 <span class="faint">${tasks.length}</span></div>
      <div class="tab" data-tab="runs">运行记录 <span class="faint">${runs.length}</span></div>
    </div>
    <div id="discovery-body"></div>`;

  const body = page.querySelector('#discovery-body');

  const renderAccounts = () => {
    if (!accounts.length) {
      body.innerHTML = `<div class="card">${emptyState('还没有云账号', '添加账号并通过连接测试后即可开始采集', 'cloud')}</div>`;
      return;
    }
    body.innerHTML = `<div class="account-grid">${accounts.map((account) => {
      const provider = providerMap.get(account.provider);
      const check = account.last_check_result || {};
      return `<section class="card account-card">
        <div class="account-top">
          <span class="account-logo">${esc((provider?.name || account.provider).slice(0, 2))}</span>
          <div style="min-width:0;flex:1">
            <div class="account-name">${esc(account.alias || account.account_id)}</div>
            <div class="account-id">${esc(account.provider)} / ${esc(account.account_id)}</div>
          </div>
          ${statusBadge(account.status)}
        </div>
        <div class="account-meta">
          ${(account.regions || []).map((r) => `<span class="chip">${ic('globe', 11)} ${esc(r)}</span>`).join('')}
          <span class="chip">${ic('layers', 11)} ${fmtInt(account.task_count)} 个任务</span>
        </div>
        <div class="account-meta">
          ${check.message
            ? `<span class="badge ${check.ok ? 'green' : 'red'}">${esc(check.message)}</span>`
            : '<span class="badge muted">尚未测试</span>'}
          <span class="faint" style="font-size:11px">${account.last_check_at ? relTime(account.last_check_at) : ''}</span>
        </div>
        <div class="account-foot">
          <button class="btn btn-sm" data-test="${account.id}">${ic('refresh', 14)} 测试</button>
          ${can('discovery:write') ? `
            <button class="btn btn-sm" data-reconcile="${account.id}">${ic('activity', 14)} 对账</button>
            <button class="btn btn-sm" data-edit="${account.id}">${ic('edit', 14)} 编辑</button>
            <button class="btn btn-sm btn-danger right" data-del="${account.id}">${ic('trash', 14)}</button>` : ''}
        </div>
      </section>`;
    }).join('')}</div>`;
    body.querySelectorAll('[data-test]').forEach((btn) => btn.addEventListener('click', async () => {
      btn.disabled = true; btn.innerHTML = `<span class="spinner"></span> 测试中`;
      try {
        const result = await api(`/discovery/cloud-accounts/${btn.dataset.test}/test`, { method: 'POST' });
        toast(result.message, result.ok ? 'ok' : 'err', result.live ? '实时探测' : '凭证校验');
        const refreshed = await api('/discovery/cloud-accounts');
        accounts.splice(0, accounts.length, ...refreshed);
        renderAccounts();
      } catch (e) { toast(e.message, 'err'); btn.disabled = false; btn.textContent = '测试'; }
    }));
    body.querySelectorAll('[data-edit]').forEach((btn) => btn.addEventListener('click', () => {
      const account = accounts.find((a) => String(a.id) === btn.dataset.edit);
      openAccountWizard(providerMap, account, async () => {
        const refreshed = await api('/discovery/cloud-accounts');
        accounts.splice(0, accounts.length, ...refreshed);
        renderAccounts();
      });
    }));
    body.querySelectorAll('[data-del]').forEach((btn) => btn.addEventListener('click', async () => {
      const account = accounts.find((a) => String(a.id) === btn.dataset.del);
      if (!await confirmDialog({ title: '删除云账号', message: `将删除 ${account.alias || account.account_id} 及其采集任务，已采集的 CI 保留。`, confirmText: '删除', danger: true })) return;
      try {
        await api(`/discovery/cloud-accounts/${account.id}`, { method: 'DELETE' });
        toast('云账号已删除', 'ok');
        const refreshed = await api('/discovery/cloud-accounts');
        accounts.splice(0, accounts.length, ...refreshed);
        renderAccounts();
      } catch (e) { toast(e.message, 'err'); }
    }));
    body.querySelectorAll('[data-reconcile]').forEach((btn) => btn.addEventListener('click', () => {
      const account = accounts.find((a) => String(a.id) === btn.dataset.reconcile);
      if (account) openReconcileModal(account);
    }));
  };

  const openReconcileModal = (account) => {
    const region = (account.regions || [])[0] || 'default';
    const modal = openModal(`
      <div class="modal-head">
        <div><h3>采集对账</h3>
          <p>${esc(account.alias || account.account_id)} · ${esc(region)} · 云上清单 vs CMDB 在管清单</p></div>
        <button class="icon-btn" data-close>${ic('x', 18)}</button>
      </div>
      <div id="reconcile-body">${loadingState('正在对比云上清单')}</div>
      <div class="modal-foot">
        <div class="spacer"></div>
        <button class="btn" data-close>关闭</button>
      </div>`, { wide: true });
    const host = modal.querySelector('#reconcile-body');
    api('/discovery/reconcile', { method: 'POST', query: { account_id: account.id, region } })
      .then((report) => {
        const rows = (report.types || []).map((type) => `
          <tr>
            <td><span class="chip">${esc(type.resource_type)}</span></td>
            <td>${fmtInt(type.cloud)}</td>
            <td>${fmtInt(type.managed)}</td>
            <td>${type.missing_in_cmdb ? `<span class="badge amber">${fmtInt(type.missing_in_cmdb)}</span>` : '<span class="faint">0</span>'}</td>
            <td>${type.extra_in_cmdb ? `<span class="badge red">${fmtInt(type.extra_in_cmdb)}</span>` : '<span class="faint">0</span>'}</td>
          </tr>`).join('');
        host.innerHTML = `
          <div class="account-meta" style="margin-bottom:12px">
            <span class="chip">云上 ${fmtInt(report.cloud)}</span>
            <span class="chip">在管 ${fmtInt(report.managed)}</span>
            <span class="badge ${report.missing_in_cmdb ? 'amber' : 'green'}">漏采 ${fmtInt(report.missing_in_cmdb)}</span>
            <span class="badge ${report.extra_in_cmdb ? 'red' : 'green'}">多采 ${fmtInt(report.extra_in_cmdb)}</span>
          </div>
          <div class="table-wrap"><table class="table">
            <thead><tr><th>资源范围</th><th>云上</th><th>在管</th><th>漏采</th><th>多采</th></tr></thead>
            <tbody>${rows || '<tr><td colspan="5" class="faint">没有可对比的启用任务</td></tr>'}</tbody>
          </table></div>`;
      })
      .catch((error) => {
        host.innerHTML = emptyState('对账失败', error.message, 'alert-circle');
      });
  };

  const renderTasks = () => {
    body.innerHTML = `
      <div class="toolbar">
        <span class="muted">采集任务按账号维度运行，支持全量与增量模式</span>
        <div class="spacer"></div>
        ${can('discovery:write') ? `<button class="btn btn-primary btn-sm" id="task-add">${ic('plus', 14)} 新建任务</button>` : ''}
      </div>
      <div class="card"><div class="table-wrap"><table class="table">
        <thead><tr><th>账号</th><th>资源范围</th><th>模式</th><th>状态</th><th>上次运行</th><th>下次运行</th><th>操作</th></tr></thead>
        <tbody>
          ${tasks.length ? tasks.map((task) => `
            <tr>
              <td><div class="primary-cell">${esc(task.account_alias || task.account_code || '—')}</div>
                <div class="sub">${esc(task.provider || '')} · ${esc(task.account_code || '')}</div></td>
              <td><span class="chip">${esc(task.resource_type)}</span></td>
              <td class="muted">${esc(task.mode)}${task.config?.interval_seconds ? ` · ${task.config.interval_seconds}s` : ''}</td>
              <td><button class="switch ${task.enabled ? 'on' : ''}" data-toggle="${task.id}" data-value="${task.enabled}" title="启用/停用"></button></td>
              <td>${task.last_run_status ? statusBadge(task.last_run_status) : '<span class="faint">从未运行</span>'}
                <div class="sub">${task.last_run_at ? relTime(task.last_run_at) : ''}</div></td>
              <td class="muted nowrap">${task.next_run_at ? fmtTime(task.next_run_at) : '—'}</td>
              <td class="nowrap">
                ${can('discovery:write') ? `
                  <button class="btn btn-sm" data-run="${task.id}">${ic('play', 13)} 运行</button>
                  <button class="icon-btn" data-task-del="${task.id}" title="删除">${ic('trash', 15)}</button>` : ''}
              </td>
            </tr>`).join('') : `<tr><td colspan="7">${emptyState('暂无采集任务', '添加云账号会自动创建一个默认任务', 'cloud')}</td></tr>`}
        </tbody>
      </table></div></div>`;
    body.querySelectorAll('[data-toggle]').forEach((btn) => btn.addEventListener('click', async () => {
      const next = btn.dataset.value !== 'true';
      btn.disabled = true;
      try {
        await api(`/discovery/collect-tasks/${btn.dataset.toggle}/enabled?value=${next}`, { method: 'POST' });
        toast(next ? '任务已启用' : '任务已停用', 'ok');
        const refreshed = await api('/discovery/collect-tasks');
        tasks.splice(0, tasks.length, ...refreshed);
        renderTasks();
      } catch (e) { toast(e.message, 'err'); btn.disabled = false; }
    }));
    body.querySelectorAll('[data-run]').forEach((btn) => btn.addEventListener('click', async () => {
      btn.disabled = true; btn.innerHTML = `<span class="spinner"></span> 运行中`;
      try {
        const stats = await api(`/discovery/collect-tasks/${btn.dataset.run}/run`, { method: 'POST' });
        toast(`采集完成：新增 ${stats.created}，更新 ${stats.updated}，失败 ${stats.failed}`,
          stats.failed ? 'info' : 'ok', '采集结果');
        const refreshed = await api('/discovery/collect-tasks');
        tasks.splice(0, tasks.length, ...refreshed);
        renderTasks();
      } catch (e) { toast(e.message, 'err'); btn.disabled = false; btn.innerHTML = `${ic('play', 13)} 运行`; }
    }));
    body.querySelectorAll('[data-task-del]').forEach((btn) => btn.addEventListener('click', async () => {
      if (!await confirmDialog({ title: '删除采集任务', message: '任务与运行记录将被删除，已采集 CI 保留。', confirmText: '删除', danger: true })) return;
      try {
        await api(`/discovery/collect-tasks/${btn.dataset.taskDel}`, { method: 'DELETE' });
        toast('任务已删除', 'ok');
        const refreshed = await api('/discovery/collect-tasks');
        tasks.splice(0, tasks.length, ...refreshed);
        renderTasks();
      } catch (e) { toast(e.message, 'err'); }
    }));
    body.querySelector('#task-add')?.addEventListener('click', () => openTaskModal(accounts, async () => {
      const refreshed = await api('/discovery/collect-tasks');
      tasks.splice(0, tasks.length, ...refreshed);
      renderTasks();
    }));
  };

  const renderRuns = () => {
    body.innerHTML = `<div class="card"><div class="table-wrap"><table class="table">
      <thead><tr><th>时间</th><th>账号 / 范围</th><th>触发</th><th>状态</th><th>结果</th><th>耗时</th></tr></thead>
      <tbody>
        ${runs.length ? runs.map((run) => `
          <tr>
            <td class="nowrap">${fmtTime(run.started_at)}<div class="sub">${relTime(run.started_at)}</div></td>
            <td><div class="primary-cell">${esc(run.account_code || '—')}</div>
              <div class="sub">${esc(run.provider || '')} · ${esc(run.resource_type || '')}</div></td>
            <td><span class="chip">${esc(run.trigger_type)}</span></td>
            <td>${statusBadge(run.status)}</td>
            <td><div class="stat-pills">
              <span class="chip">新增 ${run.stats?.created ?? 0}</span>
              <span class="chip">更新 ${run.stats?.updated ?? 0}</span>
              <span class="chip">未变 ${run.stats?.unchanged ?? 0}</span>
              ${(run.stats?.failed ?? 0) > 0 ? `<span class="badge red">失败 ${run.stats.failed}</span>` : ''}
            </div>${run.error ? `<div class="sub" style="color:var(--danger)">${esc(run.error)}</div>` : ''}</td>
            <td class="muted nowrap">${run.finished_at ? `${Math.max(1, Math.round((new Date(run.finished_at) - new Date(run.started_at)) / 1000))}s` : '—'}</td>
          </tr>`).join('') : `<tr><td colspan="6">${emptyState('暂无运行记录', '手动运行或等待调度器触发', 'activity')}</td></tr>`}
      </tbody>
    </table></div></div>`;
  };

  const render = () => {
    page.querySelectorAll('[data-tab]').forEach((node) => node.classList.toggle('active', node.dataset.tab === tab));
    if (tab === 'accounts') renderAccounts();
    else if (tab === 'tasks') renderTasks();
    else renderRuns();
  };

  page.querySelectorAll('[data-tab]').forEach((node) => node.addEventListener('click', async () => {
    tab = node.dataset.tab;
    if (tab === 'tasks') {
      try {
        const refreshed = await api('/discovery/collect-tasks');
        tasks.splice(0, tasks.length, ...refreshed);
      } catch { /* keep the last snapshot */ }
    } else if (tab === 'runs') {
      try {
        const refreshed = await api('/discovery/runs/recent', { query: { limit: 20 } });
        runs.splice(0, runs.length, ...refreshed);
      } catch { /* keep the last snapshot */ }
    }
    render();
  }));
  page.querySelector('#account-add')?.addEventListener('click', () => openAccountWizard(providerMap, null, async () => {
    const refreshed = await api('/discovery/cloud-accounts');
    accounts.splice(0, accounts.length, ...refreshed);
    tab = 'accounts';
    render();
  }));
  render();
}

function openAccountWizard(providerMap, existing, onSaved) {
  const isEdit = Boolean(existing);
  const providers = [...providerMap.values()];
  let selectedProvider = existing?.provider || providers[0]?.code || '';
  let testResult = null;
  let testing = false;

  const modal = openModal(`
    <div class="modal-head">
      <div><h3>${isEdit ? '编辑云账号' : '添加云账号'}</h3>
        <p>先测试连接，通过后保存。密钥仅加密存储，永不回显。</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button>
    </div>
    <div class="modal-body">
      <div class="drawer-section"><h4>云厂商</h4>
        <div class="provider-grid" id="provider-grid">
          ${providers.map((provider) => `
            <div class="provider-card ${provider.code === selectedProvider ? 'on' : ''}" data-provider="${esc(provider.code)}">
              <h4>${esc(provider.name)}</h4>
              <p>${esc(provider.description)}</p>
            </div>`).join('')}
        </div>
      </div>
      <div class="form-grid">
        <div class="field"><label>账号 ID <span class="req">*</span></label>
          <input id="account-id" value="${esc(existing?.account_id || '')}" ${isEdit ? 'disabled' : ''} placeholder="华为云账号 ID / 集群 UID">
        </div>
        <div class="field"><label>别名</label>
          <input id="account-alias" value="${esc(existing?.alias || '')}" placeholder="便于识别的名称">
        </div>
      </div>
      <div class="drawer-section" style="margin-top:18px"><h4>区域 / 集群</h4>
        <div class="checks" id="region-chips"></div>
        <input id="region-custom" placeholder="自定义区域，多个用逗号分隔" style="margin-top:10px;width:100%"
          value="${esc((existing?.regions || []).filter((r) => !((providerMap.get(selectedProvider)?.suggested_regions) || []).includes(r)).join(','))}">
      </div>
      <div class="drawer-section" style="margin-top:18px"><h4>凭证</h4>
        <div class="form-grid" id="credential-fields"></div>
        <p class="hint" style="margin-top:8px">${isEdit ? '出于安全考虑不回显已存密钥；修改配置或区域后需重新测试。' : '凭证会使用 AES-256-GCM 加密后落库。'}</p>
      </div>
      <div id="test-result"></div>
      <div class="login-error" id="wizard-error"></div>
    </div>
    <div class="modal-foot">
      <span class="muted" style="font-size:12px" id="wizard-state">尚未测试连接</span>
      <div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn" id="wizard-test">${ic('activity', 15)} 测试连接</button>
      <button class="btn btn-primary" id="wizard-save" disabled>${ic('check', 15)} 保存</button>
    </div>`, { wide: true });

  const regionChips = modal.querySelector('#region-chips');
  const credentialHost = modal.querySelector('#credential-fields');
  const testHost = modal.querySelector('#test-result');
  const saveBtn = modal.querySelector('#wizard-save');
  const testBtn = modal.querySelector('#wizard-test');
  const stateNode = modal.querySelector('#wizard-state');

  const chosenRegions = () => {
    const selected = [...regionChips.querySelectorAll('input:checked')].map((n) => n.value);
    const custom = modal.querySelector('#region-custom').value.split(',').map((s) => s.trim()).filter(Boolean);
    return [...new Set([...selected, ...custom])];
  };

  const renderProvider = () => {
    const spec = providerMap.get(selectedProvider);
    const existingRegions = existing?.regions || [];
    const suggested = spec?.suggested_regions || [];
    const allRegions = [...new Set([...suggested, ...existingRegions])];
    regionChips.innerHTML = allRegions.map((region) => `
      <label class="check-chip ${existingRegions.includes(region) || (!isEdit && suggested[0] === region) ? 'on' : ''}">
        <input type="checkbox" value="${esc(region)}" ${existingRegions.includes(region) || (!isEdit && suggested[0] === region) ? 'checked' : ''}>
        ${esc(region)}
      </label>`).join('');
    regionChips.querySelectorAll('input').forEach((input) => input.addEventListener('change', () => {
      input.closest('.check-chip').classList.toggle('on', input.checked);
      invalidateTest();
    }));
    credentialHost.innerHTML = (spec?.fields || []).map((field) => `
      <div class="field">
        <label>${esc(field.label)} ${field.required ? '<span class="req">*</span>' : ''}</label>
        ${field.type === 'select'
          ? `<select data-cred="${esc(field.name)}">
              <option value="false">false</option><option value="true">true</option></select>`
          : `<input data-cred="${esc(field.name)}" type="${field.secret ? 'password' : 'text'}"
              placeholder="${esc(field.placeholder || '')}" ${field.required ? 'required' : ''} autocomplete="off">`}
        ${field.help ? `<span class="hint">${esc(field.help)}</span>` : ''}
      </div>`).join('');
    credentialHost.querySelectorAll('input,select').forEach((node) => node.addEventListener('input', invalidateTest));
  };

  const credentials = () => {
    const result = {};
    credentialHost.querySelectorAll('[data-cred]').forEach((node) => {
      if (node.value !== '') result[node.dataset.cred] = node.value;
    });
    return result;
  };

  const payload = () => ({
    provider: selectedProvider,
    account_id: modal.querySelector('#account-id').value.trim(),
    alias: modal.querySelector('#account-alias').value.trim(),
    regions: chosenRegions(),
    credentials: credentials(),
    ...(testResult?.test_token ? { test_token: testResult.test_token } : {}),
  });

  const invalidateTest = () => {
    testResult = null;
    saveBtn.disabled = true;
    stateNode.textContent = '配置已变更，请重新测试';
    testHost.innerHTML = '';
  };

  const showResult = (result) => {
    testResult = result;
    saveBtn.disabled = !result.ok;
    stateNode.textContent = result.ok ? '测试通过，可以保存' : '测试未通过';
    testHost.innerHTML = `<div class="test-result ${result.ok ? 'ok' : 'bad'}">
      <strong>${esc(result.message)}</strong>
      <div class="live">${result.live ? '已执行实时连通性探测' : '仅执行凭证与地址格式校验'}</div>
      ${(result.checks || []).length ? `<ul>${result.checks.map((c) => `<li>${esc(c)}</li>`).join('')}</ul>` : ''}
    </div>`;
  };

  modal.querySelectorAll('[data-provider]').forEach((card) => card.addEventListener('click', () => {
    if (isEdit) return;
    selectedProvider = card.dataset.provider;
    modal.querySelectorAll('[data-provider]').forEach((node) => node.classList.toggle('on', node === card));
    renderProvider();
    invalidateTest();
  }));

  modal.querySelector('#account-id').addEventListener('input', invalidateTest);
  modal.querySelector('#account-alias').addEventListener('input', invalidateTest);
  modal.querySelector('#region-custom').addEventListener('input', invalidateTest);
  renderProvider();

  testBtn.addEventListener('click', async () => {
    const body = payload();
    if (!body.account_id) { toast('请填写账号 ID', 'err'); return; }
    const spec = providerMap.get(selectedProvider);
    for (const field of spec?.fields || []) {
      if (field.required && !body.credentials[field.name]) {
        toast(`请填写 ${field.label}`, 'err'); return;
      }
    }
    if (!body.regions.length) { toast('请选择至少一个区域', 'err'); return; }
    testBtn.disabled = true;
    testBtn.innerHTML = `<span class="spinner"></span> 测试中`;
    try {
      const result = await api('/discovery/cloud-accounts/test', { method: 'POST', body });
      showResult(result);
      toast(result.message, result.ok ? 'ok' : 'err', result.live ? '实时探测' : '凭证校验');
    } catch (e) {
      testHost.innerHTML = `<div class="test-result bad"><strong>${esc(e.message)}</strong></div>`;
      toast(e.message, 'err');
    } finally {
      testBtn.disabled = false;
      testBtn.innerHTML = `${ic('activity', 15)} 测试连接`;
    }
  });

  saveBtn.addEventListener('click', async () => {
    if (!testResult?.ok) return;
    const error = modal.querySelector('#wizard-error');
    error.classList.remove('show');
    saveBtn.disabled = true;
    saveBtn.innerHTML = `<span class="spinner"></span> 保存中`;
    try {
      if (isEdit) await api(`/discovery/cloud-accounts/${existing.id}`, { method: 'PUT', body: payload() });
      else await api('/discovery/cloud-accounts', { method: 'POST', body: payload() });
      closeModal();
      toast(isEdit ? '云账号已更新' : '云账号已创建，默认采集任务已生成', 'ok');
      onSaved?.();
    } catch (e) {
      error.textContent = e.message;
      error.classList.add('show');
      saveBtn.disabled = false;
      saveBtn.innerHTML = `${ic('check', 15)} 保存`;
    }
  });
}

function openTaskModal(accounts, onSaved) {
  if (!accounts.length) { toast('请先添加云账号', 'err'); return; }
  const modal = openModal(`
    <div class="modal-head"><div><h3>新建采集任务</h3>
      <p>选择账号与采集范围；区域默认取账号第一个区域</p></div>
      <button class="icon-btn" data-close>${ic('x', 18)}</button></div>
    <div class="modal-body">
      <div class="form-grid">
        <div class="field"><label>云账号 <span class="req">*</span></label>
          <select id="task-account">${accounts.map((a) => `<option value="${a.id}">${esc(a.alias || a.account_id)} (${esc(a.provider)})</option>`).join('')}</select></div>
        <div class="field"><label>资源范围</label>
          <select id="task-scope"><option value="all">全部资源</option><option value="cloud_host">仅云主机</option>
            <option value="vpc">仅 VPC</option><option value="rds">仅 RDS</option><option value="cluster">仅集群</option></select></div>
        <div class="field"><label>模式</label>
          <select id="task-mode"><option value="full">全量</option><option value="incr">增量</option></select></div>
        <div class="field"><label>环境</label>
          <select id="task-env"><option value="prod">prod</option><option value="staging">staging</option>
            <option value="test">test</option><option value="dev">dev</option></select></div>
        <div class="field"><label>采集周期（秒）</label>
          <input id="task-interval" type="number" value="1800" min="60"></div>
        <div class="field"><label>区域</label>
          <input id="task-region" placeholder="默认账号区域"></div>
      </div>
      <div class="login-error" id="task-error"></div>
    </div>
    <div class="modal-foot"><div class="spacer"></div>
      <button class="btn" data-close>取消</button>
      <button class="btn btn-primary" id="task-save">${ic('check', 15)} 创建</button></div>`);
  modal.querySelector('#task-save').addEventListener('click', async (event) => {
    const button = event.currentTarget;
    const error = modal.querySelector('#task-error');
    error.classList.remove('show');
    const config = {
      env: modal.querySelector('#task-env').value,
      interval_seconds: Number(modal.querySelector('#task-interval').value || 1800),
    };
    const region = modal.querySelector('#task-region').value.trim();
    if (region) config.region = region;
    button.disabled = true;
    button.innerHTML = `<span class="spinner"></span> 创建中`;
    try {
      await api('/discovery/collect-tasks', { method: 'POST', body: {
        account_id: Number(modal.querySelector('#task-account').value),
        resource_type: modal.querySelector('#task-scope').value,
        mode: modal.querySelector('#task-mode').value,
        enabled: true,
        config,
      } });
      closeModal();
      toast('采集任务已创建', 'ok');
      onSaved?.();
    } catch (e) {
      error.textContent = e.message; error.classList.add('show');
      button.disabled = false; button.innerHTML = `${ic('check', 15)} 创建`;
    }
  });
}

/* ------------------------------------------------------------------ */
/* Audit                                                               */
/* ------------------------------------------------------------------ */

async function viewAudit(page) {
  page.innerHTML = loadingState('加载审计日志');
  const [log, verify] = await Promise.all([
    api('/audit/logs', { query: { limit: 50 } }),
    api('/audit/verify', { query: { limit: 500 } }).catch(() => null),
  ]);
  let items = log.items || [];
  let nextBefore = log.next_before_id;
  let hasMore = log.has_more;

  const render = () => {
    page.innerHTML = `
      <div class="page-head"><div><h2>审计日志</h2>
        <p>共 ${fmtInt(log.total)} 条 · 每条记录通过 SHA-256 哈希链串联</p></div>
        <div class="actions"><button class="btn btn-sm" id="audit-refresh">${ic('refresh', 15)} 刷新校验</button></div>
      </div>
      <div class="verify-card">
        <span class="verify-icon ${verify?.valid ? '' : 'bad'}">${ic(verify?.valid ? 'shield' : 'alert-circle', 20)}</span>
        <div>
          <h4>${verify?.valid ? '哈希链校验通过' : verify ? '哈希链存在断点' : '校验不可用'}</h4>
          <p>${verify?.valid
            ? `已重算最近 ${fmtInt(verify.checked)} 条记录，hash_prev 链接与 hash_self 均一致。`
            : verify ? `断点记录 #${verify.broken_at ?? '—'}，原因：${esc(verify.reason || '未知')}`
              : '审计校验接口暂不可用'}</p>
        </div>
        <div class="right"><span class="badge ${verify?.valid ? 'green' : 'red'}">${verify?.valid ? '可信' : '需排查'}</span></div>
      </div>
      <div class="card">
        <div class="table-wrap"><table class="table">
          <thead><tr><th>时间</th><th>操作者</th><th>动作</th><th>对象</th><th>来源</th><th>哈希</th></tr></thead>
          <tbody>
            ${items.length ? items.map((row, index) => `
              <tr class="clickable" data-audit="${index}">
                <td class="nowrap">${fmtTime(row.created_at, true)}<div class="sub">${relTime(row.created_at)}</div></td>
                <td><div class="primary-cell">${esc(row.actor)}</div><div class="sub">${esc(row.actor_type)}</div></td>
                <td><span class="chip">${esc(row.action)}</span></td>
                <td><div>${esc(row.object_type || '—')}</div><div class="sub mono">${esc(row.object_id || '')}</div></td>
                <td class="muted nowrap">${esc(row.ip || '—')}</td>
                <td><span class="hash" title="${esc(row.hash_self)}">${esc(shortHash(row.hash_self))}</span></td>
              </tr>`).join('') : `<tr><td colspan="6">${emptyState('暂无审计记录', '写入 CI、修改模型或登录都会产生审计', 'shield')}</td></tr>`}
          </tbody>
        </table></div>
        <div class="card-body" style="padding-top:4px">
          <button class="btn" id="audit-more" style="width:100%" ${hasMore ? '' : 'disabled'}>
            ${hasMore ? '加载更多' : '已经全部加载'}
          </button>
        </div>
      </div>`;

    page.querySelector('#audit-refresh').addEventListener('click', () => route());
    page.querySelector('#audit-more').addEventListener('click', async () => {
      if (!hasMore || !nextBefore) return;
      try {
        const more = await api('/audit/logs', { query: { limit: 50, before_id: nextBefore } });
        items = items.concat(more.items || []);
        nextBefore = more.next_before_id;
        hasMore = more.has_more;
        render();
      } catch (e) { toast(e.message, 'err'); }
    });
    page.querySelectorAll('[data-audit]').forEach((row) => row.addEventListener('click', () => {
      const item = items[Number(row.dataset.audit)];
      openModal(`
        <div class="modal-head"><div><h3>审计详情</h3>
          <p>${esc(item.action)} · ${fmtTime(item.created_at, true)}</p></div>
          <button class="icon-btn" data-close>${ic('x', 18)}</button></div>
        <div class="modal-body">
          <div class="meta-grid">
            <div class="meta-item"><div class="k">操作者</div><div class="v">${esc(item.actor)}</div></div>
            <div class="meta-item"><div class="k">动作</div><div class="v">${esc(item.action)}</div></div>
            <div class="meta-item"><div class="k">对象</div><div class="v mono">${esc(item.object_type || '')}/${esc(item.object_id || '')}</div></div>
            <div class="meta-item"><div class="k">请求 ID</div><div class="v mono">${esc(item.request_id || '—')}</div></div>
            <div class="meta-item"><div class="k">IP</div><div class="v">${esc(item.ip || '—')}</div></div>
            <div class="meta-item"><div class="k">客户端</div><div class="v" style="font-size:11px">${esc(item.ua || '—')}</div></div>
          </div>
          <hr class="hr">
          <div class="diff-grid">
            <div><h5>变更前</h5><pre class="code-block">${esc(JSON.stringify(item.before, null, 2) || 'null')}</pre></div>
            <div><h5>变更后</h5><pre class="code-block">${esc(JSON.stringify(item.after, null, 2) || 'null')}</pre></div>
          </div>
          <hr class="hr">
          <div class="meta-item"><div class="k">hash_prev</div><div class="v mono" style="font-size:11px">${esc(item.hash_prev || '—')}</div></div>
          <div class="meta-item" style="margin-top:8px"><div class="k">hash_self</div><div class="v mono" style="font-size:11px">${esc(item.hash_self)}</div></div>
        </div>
        <div class="modal-foot"><div class="spacer"></div><button class="btn" data-close>关闭</button></div>`, { wide: true });
    }));
  };
  render();
}

/* ------------------------------------------------------------------ */
/* Inventory                                                           */
/* ------------------------------------------------------------------ */

async function viewInventory(page) {
  page.innerHTML = `
    <div class="page-head"><div><h2>动态 Inventory</h2>
      <p>按服务、环境或标签分组输出 Ansible 主机清单</p></div></div>
    <div class="toolbar">
      <div class="field-inline"><label class="inline">分组</label>
        <select id="inv-group"><option value="service">按服务</option><option value="env">按环境</option><option value="tag">按标签</option></select></div>
      <div class="field-inline" id="inv-tag-wrap" style="display:none"><label class="inline">标签键</label>
        <input id="inv-tag-key" value="system" style="width:130px"></div>
      <div class="field-inline"><label class="inline">过滤标签</label>
        <input id="inv-tag" placeholder="key:value" style="width:150px"></div>
      <div class="field-inline"><label class="inline">环境</label>
        <select id="inv-env"><option value="">全部</option><option value="prod">prod</option>
          <option value="staging">staging</option><option value="test">test</option><option value="dev">dev</option></select></div>
      <label class="check-chip"><input type="checkbox" id="inv-hostvars" checked> 包含 hostvars</label>
      <div class="spacer"></div>
      <button class="btn btn-primary" id="inv-run">${ic('terminal', 15)} 生成</button>
    </div>
    <div class="card">
      <div class="card-head"><div><h3>YAML 输出</h3><p>可直接保存为 inventory.yml 或接入 Ansible Tower</p></div>
        <div class="spacer"></div>
        <button class="btn btn-sm" id="inv-copy">${ic('copy', 14)} 复制</button>
      </div>
      <div class="card-body">
        <pre class="yaml" id="inv-output">点击“生成”按钮输出主机清单。</pre>
      </div>
    </div>`;

  const tagWrap = page.querySelector('#inv-tag-wrap');
  page.querySelector('#inv-group').addEventListener('change', (e) => {
    tagWrap.style.display = e.target.value === 'tag' ? '' : 'none';
  });

  const generate = async () => {
    const button = page.querySelector('#inv-run');
    button.disabled = true;
    button.innerHTML = `<span class="spinner"></span> 生成中`;
    try {
      const data = await api('/inventory/ansible', { query: {
        group_by: page.querySelector('#inv-group').value,
        tag_key: page.querySelector('#inv-group').value === 'tag'
          ? page.querySelector('#inv-tag-key').value : undefined,
        tag: page.querySelector('#inv-tag').value,
        env: page.querySelector('#inv-env').value,
        include: page.querySelector('#inv-hostvars').checked ? 'hostvars' : undefined,
      } });
      const yaml = toYaml(data);
      page.querySelector('#inv-output').textContent = yaml || '# 没有匹配的主机';
    } catch (e) {
      page.querySelector('#inv-output').textContent = `# 生成失败：${e.message}`;
      toast(e.message, 'err');
    } finally {
      button.disabled = false;
      button.innerHTML = `${ic('terminal', 15)} 生成`;
    }
  };
  page.querySelector('#inv-run').addEventListener('click', generate);
  page.querySelector('#inv-copy').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(page.querySelector('#inv-output').textContent);
      toast('Inventory 已复制', 'ok');
    } catch { toast('复制失败', 'err'); }
  });
}

function toYaml(value, indent = 0) {
  const pad = '  '.repeat(indent);
  if (value === null || value === undefined) return 'null';
  if (typeof value === 'string') {
    return /^[\w./:-]+$/.test(value) ? value : JSON.stringify(value);
  }
  if (typeof value !== 'object') return String(value);
  if (Array.isArray(value)) {
    if (!value.length) return '[]';
    return '\n' + value.map((item) => `${pad}- ${toYaml(item, indent + 1).replace(/^\n/, '')}`).join('\n');
  }
  return '\n' + Object.entries(value).map(([key, item]) => {
    const rendered = toYaml(item, indent + 1);
    if (rendered.startsWith('\n')) return `${pad}${key}:${rendered}`;
    return `${pad}${key}: ${rendered}`;
  }).join('\n');
}

/* ------------------------------------------------------------------ */
/* Start                                                               */
/* ------------------------------------------------------------------ */

boot();