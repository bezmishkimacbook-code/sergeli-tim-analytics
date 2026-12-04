// Sergeli TIM Analytics Frontend Logic
let currentTab = 'overview';
let selectedReportFormat = 'xlsx';
let certChartInstance = null;
let bsbChartInstance = null;

// ================= GLOBAL AUTH & FETCH INTERCEPTOR =================
let authToken = localStorage.getItem('stim_auth_token') || sessionStorage.getItem('stim_auth_token') || '';

const _origFetch = window.fetch;
window.fetch = async function(url, options = {}) {
  options.headers = options.headers || {};
  const token = localStorage.getItem('stim_auth_token') || sessionStorage.getItem('stim_auth_token');
  if (token) {
    if (options.headers instanceof Headers) {
      if (!options.headers.has('Authorization')) options.headers.set('Authorization', 'Bearer ' + token);
    } else if (Array.isArray(options.headers)) {
      options.headers.push(['Authorization', 'Bearer ' + token]);
    } else {
      if (!options.headers['Authorization']) options.headers['Authorization'] = 'Bearer ' + token;
    }
  }

  const response = await _origFetch(url, options);
  if (response.status === 401 && typeof url === 'string' && !url.includes('/api/auth/')) {
    const gate = document.getElementById('securityGate');
    if (gate && gate.style.display !== 'flex') {
      gate.style.display = 'flex';
      gate.style.opacity = '1';
      if (typeof showToast === 'function') {
        showToast('⚠️ Sessiya muddati tugadi. Iltimos, qaytadan kiring.');
      }
    }
  }
  return response;
};

async function checkAuth() {
  const gate = document.getElementById('securityGate');
  try {
    const res = await fetch('/api/auth/status');
    const data = await res.json();
    if (data.authenticated) {
      if (gate) gate.style.display = 'none';
      state.isAdmin = data.isAdmin === true;
      const adminBtn = document.getElementById('tabBtnAdmin');
      if (adminBtn) adminBtn.style.display = state.isAdmin ? 'inline-flex' : 'none';
      initTabs();
      fetchAllData();
    } else {
      if (gate) gate.style.display = 'flex';
      const pwdInput = document.getElementById('loginPassword');
      if (pwdInput) setTimeout(() => pwdInput.focus(), 100);
    }
  } catch (err) {
    if (gate) gate.style.display = 'flex';
  }
}

async function handleAdminLogin(e) {
  if (e) e.preventDefault();
  const username = document.getElementById('loginUsername').value.trim();
  const password = document.getElementById('loginPassword').value;
  const remember = document.getElementById('loginRemember').checked;
  const errBox = document.getElementById('loginError');
  const btn = document.getElementById('btnLoginSubmit');

  if (errBox) errBox.style.display = 'none';
  if (btn) {
    btn.disabled = true;
    btn.innerText = 'Tekshirilmoqda...';
  }

  try {
    const res = await _origFetch('/api/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password, rememberMe: remember })
    });
    const data = await res.json();
    if (res.ok && data.success) {
      authToken = data.token;
      if (remember) {
        localStorage.setItem('stim_auth_token', authToken);
      } else {
        sessionStorage.setItem('stim_auth_token', authToken);
      }
      state.isAdmin = data.isAdmin === true;
      const adminBtn = document.getElementById('tabBtnAdmin');
      if (adminBtn) adminBtn.style.display = state.isAdmin ? 'inline-flex' : 'none';

      const gate = document.getElementById('securityGate');
      if (gate) {
        gate.style.opacity = '0';
        gate.style.transition = 'opacity 0.25s ease';
        setTimeout(() => gate.style.display = 'none', 250);
      }
      initTabs();
      fetchAllData();
    } else {
      if (errBox) {
        errBox.innerText = data.error || 'Kirish taqiqlangan! Parol noto\'g\'ri.';
        errBox.style.display = 'block';
      }
    }
  } catch (err) {
    if (errBox) {
      errBox.innerText = 'Server bilan aloqa uzildi. Qaytadan urinib ko\'ring.';
      errBox.style.display = 'block';
    }
  } finally {
    if (btn) {
      btn.disabled = false;
      btn.innerText = 'Xavfsiz tizimga kirish ➔';
    }
  }
}

async function logoutAdmin() {
  try {
    await _origFetch('/api/auth/logout', { method: 'POST' });
  } catch (ignored) {}
  authToken = '';
  localStorage.removeItem('stim_auth_token');
  sessionStorage.removeItem('stim_auth_token');
  location.reload();
}

let state = {
  classes: [],
  students: [],
  certificates: [],
  bsbList: [],
  events: [],
  summary: null,
  roles: [],
  currentRole: null,
  systemUsers: [],
  cabinet: [],
  reportCatalog: [],
  catalogFilter: 'ALL',
  catalogSearch: ''
};

document.addEventListener('DOMContentLoaded', () => {
  initTheme();
  checkAuth();
});

// ================= THEME =================
const SUN_ICON = `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="5"></circle><line x1="12" y1="1" x2="12" y2="3"></line><line x1="12" y1="21" x2="12" y2="23"></line><line x1="4.22" y1="4.22" x2="5.64" y2="5.64"></line><line x1="18.36" y1="18.36" x2="19.78" y2="19.78"></line><line x1="1" y1="12" x2="3" y2="12"></line><line x1="21" y1="12" x2="23" y2="12"></line><line x1="4.22" y1="19.78" x2="5.64" y2="18.36"></line><line x1="18.36" y1="5.64" x2="19.78" y2="4.22"></line></svg>`;
const MOON_ICON = `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"></path></svg>`;

function updateThemeIcon(isDark) {
  const btn = document.getElementById('themeToggle');
  if (btn) {
    btn.innerHTML = isDark ? SUN_ICON : MOON_ICON;
  }
}

function initTheme() {
  const saved = localStorage.getItem('theme') || localStorage.getItem('sergeli_theme') || 'dark';
  const isDark = saved === 'dark';
  if (isDark) {
    document.documentElement.setAttribute('data-theme', 'dark');
  } else {
    document.documentElement.removeAttribute('data-theme');
  }
  updateThemeIcon(isDark);

  const toggleBtn = document.getElementById('themeToggle');
  if (toggleBtn) {
    toggleBtn.addEventListener('click', () => {
      const currentlyDark = document.documentElement.getAttribute('data-theme') === 'dark';
      const nextDark = !currentlyDark;
      if (nextDark) {
        document.documentElement.setAttribute('data-theme', 'dark');
        localStorage.setItem('theme', 'dark');
        localStorage.setItem('sergeli_theme', 'dark');
      } else {
        document.documentElement.removeAttribute('data-theme');
        localStorage.setItem('theme', 'light');
        localStorage.setItem('sergeli_theme', 'light');
      }
      updateThemeIcon(nextDark);
      renderCharts();
    });
  }
}

// ================= TABS =================
let tabsInitialized = false;
function initTabs() {
  if (tabsInitialized) return;
  tabsInitialized = true;
  const pills = document.querySelectorAll('.tb-pills .pill-btn');
  pills.forEach(btn => {
    btn.addEventListener('click', () => {
      switchTab(btn.dataset.tab);
    });
  });

  const repBtn = document.getElementById('btnOpenReportModal');
  if (repBtn) {
    repBtn.addEventListener('click', () => {
      openReportModal('school', '');
    });
  }

  // Filter listeners
  const stSearch = document.getElementById('studentSearchInput');
  if (stSearch) stSearch.addEventListener('input', renderStudentsTable);
  const stClass = document.getElementById('studentClassFilter');
  if (stClass) stClass.addEventListener('change', renderStudentsTable);
  const stGrade = document.getElementById('studentGradeFilter');
  if (stGrade) stGrade.addEventListener('change', renderStudentsTable);

  const certClass = document.getElementById('certClassFilter');
  if (certClass) certClass.addEventListener('change', renderCertsTable);
  const certCat = document.getElementById('certCategoryFilter');
  if (certCat) certCat.addEventListener('change', renderCertsTable);
  const certSort = document.getElementById('certSortSelect');
  if (certSort) certSort.addEventListener('change', renderCertsTable);
  const certSearch = document.getElementById('certSearchInput');
  if (certSearch) certSearch.addEventListener('input', renderCertsTable);

  const bsbSearch = document.getElementById('bsbSearchInput');
  if (bsbSearch) bsbSearch.addEventListener('input', renderBsbTable);
  const bsbClass = document.getElementById('bsbClassFilter');
  if (bsbClass) bsbClass.addEventListener('change', renderBsbTable);
  const bsbSubj = document.getElementById('bsbSubjectFilter');
  if (bsbSubj) bsbSubj.addEventListener('change', renderBsbTable);
  const bsbQuarter = document.getElementById('bsbQuarterFilter');
  if (bsbQuarter) bsbQuarter.addEventListener('change', renderBsbTable);

  initBulkCertDropzone();
  initSpatialCards();
}

function toggleMobileSidebar(forceOpen) {
  const sb = document.getElementById('appSidebar');
  const bd = document.getElementById('sidebarBackdrop');
  if (!sb || !bd) return;
  const open = typeof forceOpen === 'boolean' ? forceOpen : !sb.classList.contains('open');
  sb.classList.toggle('open', open);
  bd.classList.toggle('open', open);
}

function initSpatialCards() {
  if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  document.querySelectorAll('.spatial-card').forEach(card => {
    if (card.dataset.spatialBound) return;
    card.dataset.spatialBound = '1';
    card.addEventListener('mousemove', (e) => {
      const rect = card.getBoundingClientRect();
      const x = (e.clientX - rect.left) / rect.width - 0.5;
      const y = (e.clientY - rect.top) / rect.height - 0.5;
      card.style.transform = `perspective(900px) translateY(-4px) rotateX(${(-y * 5).toFixed(2)}deg) rotateY(${(x * 5).toFixed(2)}deg)`;
    });
    card.addEventListener('mouseleave', () => {
      card.style.transform = '';
    });
  });
}

function togglePwdVisibility(inputId, btn) {
  const inp = document.getElementById(inputId);
  if (!inp) return;
  const isPwd = inp.type === 'password';
  inp.type = isPwd ? 'text' : 'password';
  if (btn) btn.textContent = isPwd ? '🙈' : '👁';
}

async function refreshPortalData() {
  const btn = document.getElementById('btnRefreshAll');
  if (btn) btn.disabled = true;
  await fetchAllData();
  if (btn) btn.disabled = false;
  showToast('🔄 Ma\'lumotlar yangilandi!');
}

const TAB_PAGE_TITLES = {
  overview: 'Umumiy monitoring',
  leaderboard: 'Maktab reytingi',
  catalog: 'Tahliliy hisobotlar',
  classes: 'Sinflar boshqaruvi',
  students: "O'quvchilar bazasi",
  certs: 'Yutuqlar va sertifikatlar tekshiruvi',
  bsb: 'CHSB va yakuniy baholar',
  events: 'Tadbirlar va Zakovat ligalari',
  cabinet: 'Maktab Parlamenti va Kengashi',
  roles: 'Rollar va ruxsatlar',
  admin: 'Admin boshqaruv paneli'
};

function switchTab(tabId) {
  currentTab = tabId;
  toggleMobileSidebar(false);
  const titleEl = document.getElementById('activePageTitle');
  if (titleEl && TAB_PAGE_TITLES[tabId]) {
    titleEl.textContent = TAB_PAGE_TITLES[tabId];
  }
  document.querySelectorAll('.tb-pills .pill-btn').forEach(b => {
    b.classList.toggle('active', b.dataset.tab === tabId);
  });
  document.querySelectorAll('.tab-pane').forEach(p => {
    p.style.display = p.id === `tab-${tabId}` ? 'block' : 'none';
  });

  if (tabId === 'overview') renderCharts();
  if (tabId === 'events') {
    renderEventsTable();
    loadZakovatTeams();
  }
  if (tabId === 'leaderboard') renderLeaderboard();
  if (tabId === 'cabinet') renderCabinetGrid();
  if (tabId === 'catalog') renderReportCatalog();
  if (tabId === 'roles') {
    renderRolesMatrix();
    renderSystemUsersTable();
  }
  if (tabId === 'admin') {
    loadAdminUsers();
    loadAdminAiStatus();
  }
}

// ================= FETCH ALL DATA =================
async function fetchAllData() {
  try {
    const [clsRes, stRes, certRes, bsbRes, evRes, sumRes, rolesRes, curRoleRes, usersRes, cabRes, catRes] = await Promise.all([
      fetch('/api/classes').then(r => r.json()),
      fetch('/api/students').then(r => r.json()),
      fetch('/api/certificates').then(r => r.json()),
      fetch('/api/bsb').then(r => r.json()),
      fetch('/api/events').then(r => r.json()),
      fetch('/api/analytics/summary').then(r => r.json()),
      fetch('/api/roles').then(r => r.json()).catch(() => []),
      fetch('/api/roles/current').then(r => r.json()).catch(() => null),
      fetch('/api/roles/users').then(r => r.json()).catch(() => []),
      fetch('/api/council/cabinet').then(r => r.json()).catch(() => []),
      fetch('/api/reports/catalog').then(r => r.json()).catch(() => [])
    ]);

    state.classes = Array.isArray(clsRes) ? clsRes : [];
    state.students = Array.isArray(stRes) ? stRes : [];
    state.certificates = Array.isArray(certRes) ? certRes : [];
    state.bsbList = Array.isArray(bsbRes) ? bsbRes : [];
    state.events = Array.isArray(evRes) ? evRes : [];
    state.summary = (sumRes && !sumRes.error) ? sumRes : {};
    state.roles = Array.isArray(rolesRes) ? rolesRes : [];
    state.currentRole = (curRoleRes && !curRoleRes.error) ? curRoleRes : (state.roles[0] || null);
    state.systemUsers = Array.isArray(usersRes) ? usersRes : [];
    state.cabinet = Array.isArray(cabRes) ? cabRes : [];
    state.reportCatalog = Array.isArray(catRes) ? catRes : [];

    updateKpis();
    renderCharts();
    renderTopStudentsPreview();
    renderRecentCertsFeed();
    renderClassesTable();
    populateSelects();
    renderStudentsTable();
    renderCertsTable();
    renderBsbTable();
    renderEventsTable();
    renderLeaderboard();
    renderRoleSelector();
    renderRolesMatrix();
    renderSystemUsersTable();
    renderCabinetGrid();
    renderReportCatalog();
    loadZakovatTeams();
    applyRolePermissions();
  } catch (err) {
    console.error('Data fetch error:', err);
    showToast('⚠️ Ma\'lumotlarni yuklashda xatolik yuz berdi');
  }
}

// ================= POPULATE SELECTS =================
function populateSelects() {
  const preserveVal = (el) => el ? el.value : '';
  const classOptsHtml = state.classes.map(c => `<option value="${c.id}">${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`).join('');
  const classCodeOptsHtml = state.classes.map(c => `<option value="${escapeHtml(c.code)}">${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`).join('');

  // Student class filter & edit student class
  const classFilter = document.getElementById('studentClassFilter');
  const editClassSel = document.getElementById('editStudentClassSelect');
  const certClassFilter = document.getElementById('certClassFilter');
  const bsbClassFilter = document.getElementById('bsbClassFilter');
  const certModalCls = document.getElementById('certModalClassFilter');
  const bsbModalCls = document.getElementById('bsbModalClassFilter');

  if (classFilter) {
    const prev = preserveVal(classFilter);
    classFilter.innerHTML = '<option value="">Barcha sinflar</option>' + classOptsHtml;
    if (prev) classFilter.value = prev;
  }
  if (editClassSel) {
    const prev = preserveVal(editClassSel);
    editClassSel.innerHTML = classOptsHtml;
    if (prev) editClassSel.value = prev;
  }
  if (certClassFilter) {
    const prev = preserveVal(certClassFilter);
    certClassFilter.innerHTML = '<option value="">Barcha sinflar</option>' + classCodeOptsHtml;
    if (prev) certClassFilter.value = prev;
  }
  if (bsbClassFilter) {
    const prev = preserveVal(bsbClassFilter);
    bsbClassFilter.innerHTML = '<option value="">Barcha sinflar</option>' + classCodeOptsHtml;
    if (prev) bsbClassFilter.value = prev;
  }
  if (certModalCls) certModalCls.innerHTML = '<option value="">Barcha sinflar</option>' + classOptsHtml;
  if (bsbModalCls) bsbModalCls.innerHTML = '<option value="">Barcha sinflar</option>' + classOptsHtml;

  // Students select for certs and BSB
  const certStSel = document.getElementById('certStudentSelect');
  const bsbStSel = document.getElementById('bsbStudentSelect');
  const studentOptsHtml = state.students.map(s => `<option value="${s.id}">${escapeHtml(s.fullName)} (${escapeHtml(s.classCode || '')})</option>`).join('');
  if (certStSel) certStSel.innerHTML = studentOptsHtml;
  if (bsbStSel) bsbStSel.innerHTML = studentOptsHtml;
}

function filterStudentDropdown(selectId, classFilterId, searchInputId, selectedStudentId = null) {
  const sel = document.getElementById(selectId);
  if (!sel) return;
  const clsId = document.getElementById(classFilterId)?.value || '';
  const q = (document.getElementById(searchInputId)?.value || '').toLowerCase().trim();
  const prevVal = selectedStudentId != null ? String(selectedStudentId) : sel.value;

  const list = state.students.filter(s => {
    if (clsId && String(s.classId) !== String(clsId)) return false;
    if (q && !(s.fullName || '').toLowerCase().includes(q) && !(s.classCode || '').toLowerCase().includes(q)) return false;
    return true;
  });

  if (list.length === 0) {
    sel.innerHTML = '<option value="">-- O\'quvchi topilmadi --</option>';
  } else {
    sel.innerHTML = list.map(s => `<option value="${s.id}">${escapeHtml(s.fullName)} (${escapeHtml(s.classCode || '')})</option>`).join('');
    if (prevVal && list.some(s => String(s.id) === prevVal)) {
      sel.value = prevVal;
    }
  }
}

// ================= OVERVIEW & CHARTS =================
function updateKpis() {
  const s = state.summary || {};
  const verifiedCerts = (state.certificates || []).filter(c => getCertStatus(c) === 'TASDIQLANGAN').length;
  const pendingCerts = (state.certificates || []).filter(c => getCertStatus(c) === 'KUTILMOQDA').length;

  document.getElementById('kpiTotalStudents').textContent = s.totalStudents ?? state.students.length;
  document.getElementById('kpiTotalClasses').textContent = s.totalClasses ?? state.classes.length;
  document.getElementById('kpiTotalCerts').textContent = s.totalCertificates ?? verifiedCerts;
  const kpiCertsSub = document.getElementById('kpiCertsSub');
  if (kpiCertsSub) {
    if (pendingCerts > 0) {
      kpiCertsSub.innerHTML = `<span style="color:#f59e0b; font-weight:700;">⏳ ${pendingCerts} ta tekshiruv kutmoqda</span>`;
    } else {
      kpiCertsSub.textContent = 'IELTS, SAT, CEFR, IT, Olimpiadalar';
    }
  }
  const navBadge = document.getElementById('navPendingCertBadge');
  if (navBadge) {
    if (pendingCerts > 0) {
      navBadge.textContent = String(pendingCerts);
      navBadge.style.display = 'inline-flex';
    } else {
      navBadge.style.display = 'none';
    }
  }
  const ovBanner = document.getElementById('overviewPendingBanner');
  const ovText = document.getElementById('overviewPendingText');
  if (ovBanner && ovText) {
    if (pendingCerts > 0) {
      ovText.textContent = `${pendingCerts} ta sertifikat`;
      ovBanner.style.display = 'flex';
    } else {
      ovBanner.style.display = 'none';
    }
  }

  const kpiFinal = document.getElementById('kpiAvgFinal');
  if (kpiFinal) kpiFinal.textContent = (s.avgFinal || s.avgBsb || 0).toFixed(1);
  const kpiChsb = document.getElementById('kpiAvgChsb');
  if (kpiChsb) kpiChsb.textContent = (s.avgChsb || 0).toFixed(1);
  document.getElementById('kpiTotalEvents').textContent = s.totalEvents ?? state.events.length;
}

function renderCharts() {
  if (certChartInstance) {
    try { certChartInstance.destroy(); } catch (e) {}
    certChartInstance = null;
  }
  if (bsbChartInstance) {
    try { bsbChartInstance.destroy(); } catch (e) {}
    bsbChartInstance = null;
  }

  const isDark = document.documentElement.getAttribute('data-theme') === 'dark';
  const textColor = isDark ? '#8e8e93' : '#6e6e73';
  const gridColor = isDark ? 'rgba(255, 255, 255, 0.08)' : 'rgba(0, 0, 0, 0.06)';

  // Chart 1: Certificates category
  const box1 = document.getElementById('certCategoryBox');
  if (box1) {
    if (state.certificates.length === 0) {
      if (certChartInstance) { certChartInstance.destroy(); certChartInstance = null; }
      box1.innerHTML = `
        <div style="height:100%; display:flex; flex-direction:column; align-items:center; justify-content:center; color:var(--muted); text-align:center; padding:20px;">
          <b style="color:var(--ink); font-size:14px;">Hozircha sertifikatlar mavjud emas</b>
          <p style="font-size:12.5px; margin-top:4px; max-width:320px;">Telegram bot (@Sergeli_TIM_Analitika_bot) yoki «Sertifikat qo'shish» tugmasi orqali kiritilganda bu yerda aks etadi</p>
        </div>`;
    } else {
      box1.innerHTML = '<canvas id="certCategoryChart" style="display:block; width:100%; height:260px; max-height:260px;"></canvas>';
      const ctx1 = document.getElementById('certCategoryChart');
      const catStats = (state.summary && state.summary.categoryStats) || {};
      const catLabels = Object.keys(catStats);
      const catValues = catLabels.map(l => catStats[l] || 0);

      certChartInstance = new Chart(ctx1, {
        type: 'doughnut',
        data: {
          labels: catLabels,
          datasets: [{
            data: catValues,
            backgroundColor: ['#0071e3', '#30d158', '#ff9f0a', '#bf5af2', '#ff453a', '#5e5ce6'],
            borderWidth: 2,
            borderColor: isDark ? '#141416' : '#ffffff'
          }]
        },
        options: {
          responsive: true,
          maintainAspectRatio: false,
          resizeDelay: 200,
          plugins: {
            legend: {
              position: 'right',
              labels: { color: textColor, font: { family: '-apple-system, Inter, sans-serif' } }
            }
          }
        }
      });
    }
  }

  // Chart 2: Grade averages
  const box2 = document.getElementById('gradeBsbBox');
  if (box2) {
    if (state.students.length === 0) {
      if (bsbChartInstance) { bsbChartInstance.destroy(); bsbChartInstance = null; }
      box2.innerHTML = `
        <div style="height:100%; display:flex; flex-direction:column; align-items:center; justify-content:center; color:var(--muted); text-align:center; padding:20px;">
          <b style="color:var(--ink); font-size:14px;">Baholash monitoringi bo'sh</b>
          <p style="font-size:12.5px; margin-top:4px; max-width:320px;">O'quvchilar qo'shilib, CHSB va Yakuniy baholar kiritilgach parallellar dinamikasi ko'rinadi</p>
        </div>`;
    } else {
      box2.innerHTML = '<canvas id="gradeBsbChart" style="display:block; width:100%; height:260px; max-height:260px;"></canvas>';
      const ctx2 = document.getElementById('gradeBsbChart');
      const grades = [5, 6, 7, 8, 9, 10, 11];
      const chsbAvgs = [];
      const finalAvgs = [];

      grades.forEach(g => {
        const sts = state.students.filter(s => s.classCode && s.classCode.startsWith(g + '-'));
        const chsbSts = sts.filter(s => (s.avgChsb || 0) > 0);
        const fnSts = sts.filter(s => (s.avgFinal || s.avgBsb || 0) > 0);
        const chsb = chsbSts.length ? chsbSts.reduce((acc, s) => acc + (s.avgChsb || 0), 0) / chsbSts.length : 0;
        const fn = fnSts.length ? fnSts.reduce((acc, s) => acc + (s.avgFinal || s.avgBsb || 0), 0) / fnSts.length : 0;
        chsbAvgs.push(Math.round(chsb * 10) / 10);
        finalAvgs.push(Math.round(fn * 10) / 10);
      });

      bsbChartInstance = new Chart(ctx2, {
        type: 'bar',
        data: {
          labels: grades.map(g => `${g}-sinflar`),
          datasets: [
            {
              label: 'CHSB (maks 40)',
              data: chsbAvgs,
              backgroundColor: '#0071e3',
              borderRadius: 6
            },
            {
              label: 'Yakuniy ball (maks 100)',
              data: finalAvgs,
              backgroundColor: '#30d158',
              borderRadius: 6
            }
          ]
        },
        options: {
          responsive: true,
          maintainAspectRatio: false,
          resizeDelay: 200,
          scales: {
            y: {
              beginAtZero: true,
              max: 100,
              grid: { color: gridColor },
              ticks: { color: textColor }
            },
            x: {
              grid: { display: false },
              ticks: { color: textColor }
            }
          },
          plugins: {
            legend: {
              labels: { color: textColor, font: { family: '-apple-system, Inter, sans-serif' } }
            }
          }
        }
      });
    }
  }
}

function renderTopStudentsPreview() {
  const tbody = document.getElementById('topStudentsPreviewTable');
  if (!tbody) return;

  const sorted = [...state.students].sort((a, b) => b.certCount - a.certCount || (b.avgFinal || 0) - (a.avgFinal || 0)).slice(0, 5);
  if (sorted.length === 0) {
    tbody.innerHTML = '<tr><td colspan="6" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Hozircha o\'quvchilar ro\'yxatga olinmagan. Telegram bot (<b>@Sergeli_TIM_Analitika_bot</b>) orqali yoki «O\'quvchilar» bo\'limidan yangi o\'quvchi qo\'shishingiz mumkin.</td></tr>';
    return;
  }

  tbody.innerHTML = sorted.map((s, idx) => `
    <tr>
      <td><b>#${idx + 1}</b></td>
      <td>
        <div class="student-col" style="cursor:pointer;" onclick="openStudentDetail(${s.id})">
          ${renderStudentAvatarHtml(s)}
          <span><b>${escapeHtml(s.fullName)}</b></span>
        </div>
      </td>
      <td><span class="tag tag-blue">${escapeHtml(s.classCode)} (${escapeHtml(s.legacyCode || '')})</span></td>
      <td><span class="tag tag-green">${s.certCount} ta</span></td>
      <td><b>${(s.avgFinal || s.avgBsb || 0).toFixed(1)} ball</b></td>
      <td>
        <button class="btn small" onclick="openStudentDetail(${s.id})">Profil</button>
      </td>
    </tr>
  `).join('');
}

function renderRecentCertsFeed() {
  const feed = document.getElementById('recentCertsFeed');
  if (!feed) return;
  const recent = (state.certificates || []).slice(0, 6);
  if (recent.length === 0) {
    feed.innerHTML = '<div style="text-align:center; padding:28px; color:var(--muted); font-size:13px;">Hozircha sertifikatlar kiritilmagan. Telegram botdan yoki «+ Sertifikat» tugmasidan qo\'shing.</div>';
    return;
  }
  feed.innerHTML = recent.map(c => {
    const isPdf = (c.fileUrl || '').toLowerCase().endsWith('.pdf');
    const thumbHtml = c.fileUrl
      ? (isPdf
          ? `<div class="recent-cert-thumb" style="display:flex; align-items:center; justify-content:center; font-weight:700; font-size:11px; color:var(--accent);" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')}')">PDF</div>`
          : `<img src="${escapeAttr(c.fileUrl)}" class="recent-cert-thumb" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')}')" title="Rasmni kattalashtirish">`)
      : `<div class="recent-cert-thumb" style="display:flex; align-items:center; justify-content:center; font-size:16px;">📜</div>`;
    const st = getCertStatus(c);
    const stTag = st === 'KUTILMOQDA'
      ? `<span class="tag tag-orange" style="font-size:10.5px; cursor:pointer;" onclick="certStatusFilter='KUTILMOQDA'; certViewMode='cards'; switchTab('certs'); renderCertsTable();">⏳ Tekshiruvda</span>`
      : (st === 'RAD_ETILGAN'
          ? `<span class="tag tag-red" style="font-size:10.5px;">❌ Rad etilgan</span>`
          : `<span class="tag tag-green" style="font-size:10.5px;">✅ Tasdiqlangan</span>`);
    return `
      <div class="recent-cert-item">
        <div style="display:flex; align-items:center; gap:10px; min-width:0;">
          ${thumbHtml}
          <div style="min-width:0;">
            <div style="font-weight:600; font-size:13.5px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; display:flex; align-items:center; gap:5px; flex-wrap:wrap;">
              <span class="clickable-link" onclick="openStudentDetail(${c.studentId})">${escapeHtml(c.studentName || '')}</span>
              <span class="tag tag-blue" style="font-size:10.5px;">${escapeHtml(c.classCode || '')}</span>
              ${stTag}
            </div>
            <div style="font-size:12px; color:var(--muted); white-space:nowrap; overflow:hidden; text-overflow:ellipsis;">
              <b>${escapeHtml(c.title || '')}</b> ${c.score && c.score !== '-' ? `• <span style="color:var(--green); font-weight:600;">${escapeHtml(c.score)}</span>` : ''} • ${escapeHtml(c.submittedBy || 'Admin')}
            </div>
          </div>
        </div>
        <span style="font-size:11px; color:var(--muted); white-space:nowrap;">${escapeHtml(c.issueDate || '')}</span>
      </div>
    `;
  }).join('');
}

// ================= CLASSES TABLE & MANAGEMENT =================
function jumpToClassStudents(classId) {
  const sel = document.getElementById('studentClassFilter');
  if (sel) sel.value = String(classId);
  const grd = document.getElementById('studentGradeFilter');
  if (grd) grd.value = '';
  switchTab('students');
  renderStudentsTable();
}

function jumpToClassCerts(classCode) {
  const sel = document.getElementById('certClassFilter');
  if (sel) sel.value = classCode;
  switchTab('certs');
  renderCertsTable();
}

function renderClassesTable() {
  const tbody = document.getElementById('classesTableBody');
  if (!tbody) return;

  if (state.classes.length === 0) {
    tbody.innerHTML = '<tr><td colspan="8" style="text-align:center; padding:32px; color:var(--muted);">Hozircha sinflar kiritilmagan. «Yangi sinf qo\'shish» tugmasi orqali qo\'shing.</td></tr>';
    return;
  }

  tbody.innerHTML = state.classes.map(c => {
    const classCerts = (state.certificates || []).filter(cert => cert.classCode === c.code && getCertStatus(cert) === 'TASDIQLANGAN').length;
    return `
    <tr>
      <td><b>${c.grade}-sinf</b></td>
      <td><span class="tag tag-blue">${escapeHtml(c.code)}</span></td>
      <td><b>${escapeHtml(c.legacyCode)}</b></td>
      <td><span class="tag ${c.streamType === 'TABIY' ? 'tag-purple' : 'tag-orange'}">${c.streamType === 'TABIY' ? 'Tabiiy fan' : 'Aniq fan'}</span></td>
      <td><span class="clickable-link" onclick="jumpToClassStudents(${c.id})" title="Sinf o'quvchilarini ko'rish">${c.studentCount} nafar →</span></td>
      <td><span class="tag tag-green" style="cursor:pointer;" onclick="jumpToClassCerts('${escapeAttr(c.code)}')" title="Sinf sertifikatlarini ko'rish">${classCerts} ta</span></td>
      <td>
        <span style="color:var(--muted);">${escapeHtml(c.starastaContact || 'Mavjud emas')}</span>
      </td>
      <td>
        <div style="display:flex; gap:6px;">
          <button class="btn small" onclick="openClassModal(${c.id})">Tahrirlash</button>
          <button class="btn small" onclick="openReportModal('class', '${escapeAttr(c.code)}')">Hisobot</button>
          <button class="btn small danger" onclick="deleteClass(${c.id})">O'chirish</button>
        </div>
      </td>
    </tr>
  `;
  }).join('');
}

function openClassModal(classId = null) {
  document.getElementById('editClassId').value = classId || '';
  if (classId) {
    document.getElementById('classModalTitle').textContent = 'Sinfni tahrirlash';
    const c = state.classes.find(item => item.id === classId);
    if (c) {
      document.getElementById('editClassCode').value = c.code || '';
      document.getElementById('editClassLegacyCode').value = c.legacyCode || '';
      document.getElementById('editClassGrade').value = String(c.grade || 9);
      document.getElementById('editClassStream').value = c.streamType || 'ANIQ';
      document.getElementById('editClassStarasta').value = c.starastaContact || '';
    }
  } else {
    document.getElementById('classModalTitle').textContent = 'Yangi sinf qo\'shish';
    document.getElementById('editClassCode').value = '';
    document.getElementById('editClassLegacyCode').value = '';
    document.getElementById('editClassGrade').value = '9';
    document.getElementById('editClassStream').value = 'ANIQ';
    document.getElementById('editClassStarasta').value = '';
  }
  openModal('classModal');
}

async function saveClassFromModal() {
  const id = document.getElementById('editClassId').value;
  const code = document.getElementById('editClassCode').value.trim();
  const legacyCode = document.getElementById('editClassLegacyCode').value.trim();
  const grade = Number(document.getElementById('editClassGrade').value);
  const streamType = document.getElementById('editClassStream').value;
  const starastaContact = document.getElementById('editClassStarasta').value.trim();

  if (!code || !legacyCode) {
    showToast('⚠️ Iltimos, sinf kodini to\'liq kiriting');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    code,
    legacyCode,
    grade,
    streamType,
    starastaContact
  };

  try {
    const res = await fetch('/api/classes', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    if (res.ok) {
      closeModal('classModal');
      showToast('✅ Sinf muvaffaqiyatli saqlandi');
      fetchAllData();
    } else {
      showToast('⚠️ Sinfni saqlashda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Server bilan bog\'lanishda xatolik');
  }
}

async function deleteClass(id) {
  if (!confirm('Haqiqatan ham ushbu sinfni o\'chirmoqchimisiz?')) return;
  try {
    const res = await fetch(`/api/classes/${id}`, { method: 'DELETE' });
    if (res.ok) {
      showToast('✅ Sinf o\'chirildi');
      fetchAllData();
    } else {
      showToast('⚠️ Sinfni o\'chirishda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Server bilan bog\'lanishda xatolik');
  }
}

// ================= STUDENTS TABLE =================
function renderStudentsTable() {
  const tbody = document.getElementById('studentsTableBody');
  if (!tbody) return;

  const search = (document.getElementById('studentSearchInput').value || '').toLowerCase().trim();
  const classFilter = document.getElementById('studentClassFilter').value;
  const gradeFilter = document.getElementById('studentGradeFilter').value;

  const filtered = state.students.filter(s => {
    if (search && !(s.fullName || '').toLowerCase().includes(search) && !(s.classCode || '').toLowerCase().includes(search) && !(s.legacyCode || '').toLowerCase().includes(search)) return false;
    if (classFilter && String(s.classId) !== String(classFilter)) return false;
    if (gradeFilter && (!s.classCode || !s.classCode.startsWith(gradeFilter + '-'))) return false;
    return true;
  });

  const badge = document.getElementById('studentCountBadge');
  if (badge) badge.textContent = `${filtered.length} nafar`;

  if (filtered.length === 0) {
    tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Hozircha o\'quvchilar ro\'yxati bo\'sh. Yangi o\'quvchi qo\'shish uchun yuqoridagi tugmani bosing yoki Telegram bot orqali sertifikat yuboring.</td></tr>';
    return;
  }

  tbody.innerHTML = filtered.map((s, idx) => `
    <tr>
      <td>${idx + 1}</td>
      <td>
        <div class="student-col" style="cursor:pointer;" onclick="openStudentDetail(${s.id})">
          ${renderStudentAvatarHtml(s)}
          <div>
            <b>${escapeHtml(s.fullName)}</b>
            <div style="font-size:11.5px; color:var(--muted);">${s.gender === 'AYOL' ? 'Qiz bola' : 'O\'g\'il bola'}</div>
          </div>
        </div>
      </td>
      <td><span class="tag tag-blue">${escapeHtml(s.classCode)} (${escapeHtml(s.legacyCode || '')})</span></td>
      <td>${escapeHtml(s.phone || '-')}</td>
      <td>${escapeHtml(s.telegramUsername || '-')}</td>
      <td><span class="tag tag-green">${s.certCount} ta</span></td>
      <td>
        <div>CHSB: <b>${(s.avgChsb || 0).toFixed(1)}</b></div>
        <div style="font-size:11.5px; color:var(--muted);">Yakuniy: <b>${(s.avgFinal || s.avgBsb || 0).toFixed(1)}</b></div>
      </td>
      <td>${s.volunteerHours || 0} soat</td>
      <td>
        <div style="display:flex; gap:5px; flex-wrap:nowrap;">
          <button class="btn small" onclick="openStudentDetail(${s.id})">Profil</button>
          <button class="btn small" onclick="openCertModal(${s.id})" title="Sertifikat qo'shish">+Sert</button>
          <button class="btn small" onclick="openStudentModalForEdit(${s.id})" title="Tahrirlash">✏️</button>
          <button class="btn small danger" onclick="deleteStudent(${s.id})" title="O'chirish">🗑</button>
        </div>
      </td>
    </tr>
  `).join('');
}

// ================= CERTIFICATES TABLE =================
let selectedCertIds = new Set();

function toggleCertCheck(id, checked) {
  if (checked) selectedCertIds.add(id);
  else selectedCertIds.delete(id);
  updateCertBulkBar();
}

function toggleSelectAllCerts(checked) {
  document.querySelectorAll('.cert-row-cb').forEach(cb => {
    cb.checked = checked;
    const id = Number(cb.value);
    if (checked) selectedCertIds.add(id);
    else selectedCertIds.delete(id);
  });
  updateCertBulkBar();
}

function clearCertSelection() {
  selectedCertIds.clear();
  const allCb = document.getElementById('certSelectAllCb');
  if (allCb) allCb.checked = false;
  document.querySelectorAll('.cert-row-cb').forEach(cb => cb.checked = false);
  updateCertBulkBar();
}

function updateCertBulkBar() {
  const bar = document.getElementById('certBulkBar');
  const cnt = document.getElementById('certSelectedCount');
  if (cnt) cnt.textContent = String(selectedCertIds.size);
  if (bar) bar.classList.toggle('visible', selectedCertIds.size > 0);
}

async function deleteSelectedCertificates() {
  if (selectedCertIds.size === 0) return;
  if (!confirm(`Haqiqatan ham tanlangan ${selectedCertIds.size} ta sertifikatni o'chirmoqchimisiz?`)) return;
  try {
    const res = await fetch('/api/certificates/bulk-delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ ids: Array.from(selectedCertIds) })
    });
    const data = await res.json();
    if (res.ok && data.deletedCount > 0) {
      clearCertSelection();
      showToast(`✅ ${data.deletedCount} ta sertifikat o'chirildi!`);
      fetchAllData();
    } else {
      showToast('⚠️ O\'chirishda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

let certStatusFilter = null; // 'KUTILMOQDA' | 'TASDIQLANGAN' | 'RAD_ETILGAN' | 'ALL'
let certViewMode = 'cards';  // 'cards' | 'table'
const certExpandedReviewIds = new Set();

const CERT_QUICK_REASONS = [
  "QR-kod ko'rinmagan umuman",
  "Sertifikat qalbakilashtirilgan",
  "Rasm xira / ma'lumotlar o'qib bo'lmaydi",
  "F.I.SH. yoki ball rasmga mos emas",
  "Boshqa o'quvchining sertifikati"
];

function getCertStatus(c) {
  if (!c) return 'KUTILMOQDA';
  if (c.status && c.status.trim()) return c.status.trim().toUpperCase();
  return c.verified ? 'TASDIQLANGAN' : 'KUTILMOQDA';
}

function getCertCatBannerClass(category) {
  const cat = (category || 'BOSHQA').toUpperCase();
  if (cat === 'CEFR') return 'cat-cefr';
  if (cat === 'IELTS') return 'cat-ielts';
  if (cat === 'SAT') return 'cat-sat';
  if (cat === 'IT') return 'cat-it';
  if (cat === 'OLIMPIADA') return 'cat-olimpiada';
  if (cat === 'FAN') return 'cat-fan';
  return 'cat-boshqa';
}

function setCertStatusTab(status) {
  certStatusFilter = status;
  if (status === 'KUTILMOQDA' || status === 'RAD_ETILGAN') {
    certViewMode = 'cards';
  }
  renderCertsTable();
}

function setCertViewMode(mode) {
  certViewMode = mode;
  renderCertsTable();
}

function fillCertReason(certId, reasonText) {
  const inp = document.getElementById(`certIzoh_${certId}`);
  if (!inp) return;
  const cur = inp.value.trim();
  if (!cur) {
    inp.value = reasonText;
  } else if (!cur.toLowerCase().includes(reasonText.toLowerCase())) {
    inp.value = `${cur}, ${reasonText.toLowerCase()}`;
  }
  inp.focus();
}

function toggleCertModControls(certId) {
  if (certExpandedReviewIds.has(certId)) {
    certExpandedReviewIds.delete(certId);
  } else {
    certExpandedReviewIds.add(certId);
  }
  renderCertsTable();
}

async function reviewCert(certId, status) {
  const inp = document.getElementById(`certIzoh_${certId}`);
  const note = inp ? inp.value.trim() : '';

  if (status === 'RAD_ETILGAN' && !note) {
    showToast('⚠️ Rad etish uchun sabab (Izoh) kiriting yoki «⚡ Xulosani izohga» tugmasini bosing!');
    if (inp) inp.focus();
    return;
  }

  // Zero-Trust double-confirmation guard against accidentally approving a high-forgery-risk cert!
  if (status === 'TASDIQLANGAN') {
    const cert = (state.certificates || []).find(c => c.id === certId);
    if (cert && typeof cert.trustScore === 'number' && cert.trustScore >= 0 && cert.trustScore < 45) {
      const ok = confirm(
        `🚨 DIQQAT! Zero-Trust tizimi bu sertifikatda SOXTA XAVFI aniqladi (Ishonchlilik: ${cert.trustScore}%).\n\n` +
        `Sabab: ${cert.forensicSummary || 'Qalbakilashtirish belgilari topilgan'}\n\n` +
        `Shunga qaramay qo'lda TASDIQLASHGA ishonchingiz komilmi?`
      );
      if (!ok) return;
    }
  }

  try {
    const res = await fetch(`/api/certificates/${certId}/review`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        status,
        reviewNote: note,
        reviewedBy: state.currentUser?.username || 'Mr_Life'
      })
    });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast('⚠️ ' + (data.error || 'Tekshiruvni saqlashda xatolik'));
      return;
    }
    certExpandedReviewIds.delete(certId);
    const label = status === 'TASDIQLANGAN'
      ? '✅ Sertifikat tasdiqlandi va reytingga qo\'shildi!'
      : (status === 'RAD_ETILGAN' ? '❌ Sertifikat rad etildi (Izoh saqlandi)!' : '⏳ Qayta tekshiruvga yuborildi!');
    showToast(label);
    await fetchAllData();
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function rescanCertQr(certId) {
  showToast('🔍 QR-kod skanerlanmoqda...');
  try {
    const res = await fetch(`/api/certificates/${certId}/scan-qr`, { method: 'POST' });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast('⚠️ QR skanerlashda xatolik');
      return;
    }
    if (data.certificate) {
      const idx = state.certificates.findIndex(c => c.id === certId);
      if (idx >= 0) state.certificates[idx] = data.certificate;
    }
    if (data.qrDetected) {
      showToast('✅ QR-kod topildi!');
    } else {
      showToast('⚠️ Rasmda QR-kod topilmadi (xira yoki mavjud emas)');
    }
    renderCertsTable();
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function approveAllPendingCerts() {
  const pendingCount = (state.certificates || []).filter(c => getCertStatus(c) === 'KUTILMOQDA').length;
  if (pendingCount === 0) return;
  if (!confirm(`Tekshiruvda turgan barcha ${pendingCount} ta sertifikatni tasdiqlaysizmi?`)) return;
  try {
    const res = await fetch('/api/certificates/approve-all-pending', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ reviewedBy: state.currentUser?.username || 'Mr_Life' })
    });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      const appCnt = data.approvedCount || 0;
      const skipCnt = data.skippedRiskyCount || 0;
      if (skipCnt > 0) {
        showToast(`✅ ${appCnt} ta ishonchli tasdiqlandi · 🛡️ ${skipCnt} ta shubhali/soxta xavfi bloklandi!`);
      } else {
        showToast(`✅ ${appCnt} ta sertifikat tasdiqlandi!`);
      }
      await fetchAllData();
    } else {
      showToast('⚠️ Xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function runCertForensics(certId) {
  showToast('🔬 7 bosqichli chuqur tekshiruv ishga tushdi...');
  try {
    const res = await fetch(`/api/certificates/${certId}/forensics`, { method: 'POST' });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      showToast('⚠️ Chuqur tekshiruvda xatolik');
      return;
    }
    if (data.certificate) {
      const idx = state.certificates.findIndex(c => c.id === certId);
      if (idx >= 0) state.certificates[idx] = data.certificate;
    }
    const ts = data.certificate ? data.certificate.trustScore : (data.report?.trustScore ?? -1);
    const vd = data.certificate ? data.certificate.forensicVerdict : '';
    showToast(`🔬 Tekshiruv yakunlandi: Ishonchlilik ${ts}% (${vd || 'OK'})`);
    renderCertsTable();
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function runForensicsAllCerts() {
  const btn = document.getElementById('btnRunAllForensics');
  if (btn) btn.disabled = true;
  showToast('🔬 Barcha sertifikatlar 7 bosqichli tekshiruvdan o\'tkazilmoqda...');
  try {
    const res = await fetch('/api/certificates/forensics-all', { method: 'POST' });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      showToast(`✅ ${data.scannedCount || 0} ta sertifikat chuqur tekshirildi!`);
      await fetchAllData();
    } else {
      showToast('⚠️ Tekshiruvda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  } finally {
    if (btn) btn.disabled = false;
  }
}

let activeElaBlobUrl = null;
let activeForensicModalCertId = null;

async function openElaModal(certId, mode = 'tamper') {
  const c = (state.certificates || []).find(x => x.id === certId);
  if (!c || !c.fileUrl) {
    showToast('⚠️ Sertifikat rasmi mavjud emas');
    return;
  }
  activeForensicModalCertId = certId;
  document.getElementById('elaModalTitle').textContent = `🔬 Forensik Vizual Tahlil — ${c.title || 'Sertifikat'} (#${c.id})`;
  document.getElementById('elaModalSub').textContent = `${c.studentName || ''} (${c.classCode || ''}) · Asl rasm bilan solishtirish`;
  document.getElementById('elaOrigImg').src = c.fileUrl;
  openModal('elaCompareModal');
  await switchForensicVisualMode(mode);
}

async function switchForensicVisualMode(mode) {
  if (!activeForensicModalCertId) return;
  const heatImg = document.getElementById('elaHeatmapImg');
  const loadEl = document.getElementById('elaLoadingState');
  const headEl = document.getElementById('forensicRightPaneHead');
  const btnTamper = document.getElementById('btnModeTamperMask');
  const btnEla = document.getElementById('btnModeElaMap');

  if (btnTamper) btnTamper.classList.toggle('primary', mode === 'tamper');
  if (btnEla) btnEla.classList.toggle('primary', mode === 'ela');

  const endpoint = mode === 'tamper'
    ? `/api/certificates/${activeForensicModalCertId}/tamper-mask`
    : `/api/certificates/${activeForensicModalCertId}/ela-image`;
  if (headEl) {
    headEl.textContent = mode === 'tamper'
      ? "🖌️ Bo'yash / Замазка xaritasi (Oq cho'tka / o'chirilgan sohalar)"
      : '🔥 ELA Forensik xaritasi (Piksel siqilish farqi ×12)';
  }

  heatImg.style.display = 'none';
  loadEl.style.display = 'block';
  loadEl.textContent = '🔬 Forensik xarita hisoblanmoqda...';

  try {
    const res = await fetch(endpoint);
    if (!res.ok) {
      loadEl.textContent = '⚠️ Ushbu fayl uchun vizual xarita yaratib bo\'lmadi (PDF yoki buzilgan fayl).';
      return;
    }
    const blob = await res.blob();
    if (activeElaBlobUrl) URL.revokeObjectURL(activeElaBlobUrl);
    activeElaBlobUrl = URL.createObjectURL(blob);
    heatImg.src = activeElaBlobUrl;
    heatImg.style.display = 'block';
    loadEl.style.display = 'none';
  } catch (err) {
    loadEl.textContent = '⚠️ Tarmoq xatosi';
  }
}

function applyForensicSummaryToIzoh(certId) {
  const c = (state.certificates || []).find(x => x.id === certId);
  if (!c || !c.forensicSummary) return;
  certExpandedReviewIds.add(certId);
  renderCertsTable();
  const inp = document.getElementById(`certIzoh_${certId}`);
  if (inp) {
    inp.value = c.forensicSummary;
    inp.focus();
  }
}

function getTrustBadgeHtml(c) {
  const score = typeof c.trustScore === 'number' ? c.trustScore : -1;
  if (score < 0) {
    return '<span class="trust-pill unscanned">🔬 Tekshirilmagan</span>';
  }
  if (score === 0) {
    return '<span class="trust-pill danger">🚫 SERTIFIKAT EMAS · 0%</span>';
  }
  if (score >= 75) {
    return `<span class="trust-pill safe">🛡️ Ishonchli · ${score}%</span>`;
  }
  if (score >= 45) {
    return `<span class="trust-pill warn">⚠️ Qo'lda tekshiring · ${score}%</span>`;
  }
  return `<span class="trust-pill danger">🚨 Soxta xavfi · ${score}%</span>`;
}

function renderForensicPanelHtml(c, isPdf) {
  const score = typeof c.trustScore === 'number' ? c.trustScore : -1;
  const panelCls = score < 0 ? '' : (score >= 75 ? 'verdict-safe' : (score >= 45 ? 'verdict-warn' : 'verdict-danger'));
  const barColor = score >= 75 ? 'var(--green)' : (score >= 45 ? 'var(--gold)' : 'var(--red)');

  let checks = [];
  if (c.forensicDetails) {
    try {
      const parsed = JSON.parse(c.forensicDetails);
      if (Array.isArray(parsed)) checks = parsed;
    } catch (e) {}
  }

  const failCount = checks.filter(ch => (ch.status || '').toUpperCase() === 'FAIL').length;
  const warnCount = checks.filter(ch => (ch.status || '').toUpperCase() === 'WARN').length;

  let summaryBoxHtml = '';
  if (score < 0) {
    summaryBoxHtml = `<div class="forensic-verdict-summary">Tekshirilmagan — <b>«🔬 Zero-Trust tekshirish»</b> tugmasini bosing.</div>`;
  } else if (score < 45) {
    summaryBoxHtml = `<div class="forensic-verdict-summary danger"><b>Aniqlangan muammolar:</b> ${escapeHtml(c.forensicSummary || 'Qalbakilashtirish belgilari topildi.')}</div>`;
  } else if (score < 75) {
    summaryBoxHtml = `<div class="forensic-verdict-summary"><b>Diqqat:</b> ${escapeHtml(c.forensicSummary || 'Rasmiy QR-kod orqali qo\'lda tekshiring.')}</div>`;
  } else {
    summaryBoxHtml = `<div class="forensic-verdict-summary safe"><b>Xulosa:</b> ${escapeHtml(c.forensicSummary || 'Tekshiruv muvaffaqiyatli o\'tdi.')}</div>`;
  }

  const detailsAccordionHtml = checks.length > 0
    ? `<details class="forensic-acc">
         <summary>Batafsil texnik hisobot (${checks.length} bosqich${failCount ? ` · ${failCount} xato` : ''}${warnCount ? ` · ${warnCount} ogohlantirish` : ''})</summary>
         <div class="forensic-checks-grid">
           ${checks.map(ch => {
             const st = (ch.status || 'INFO').toUpperCase();
             const icon = st === 'PASS' ? '✅' : (st === 'FAIL' ? '❌' : (st === 'WARN' ? '⚠️' : 'ℹ️'));
             const stCls = st === 'PASS' ? 'st-pass' : (st === 'FAIL' ? 'st-fail' : (st === 'WARN' ? 'st-warn' : ''));
             return `
               <div class="forensic-check-item ${stCls}">
                 <span style="flex-shrink:0;">${icon}</span>
                 <div style="min-width:0;">
                   <span class="forensic-check-title">${escapeHtml(ch.title || ch.layer || '')}</span>
                   <span class="forensic-check-detail">${escapeHtml(ch.detail || '')}</span>
                 </div>
               </div>
             `;
           }).join('')}
         </div>
       </details>`
    : '';

  return `
    <div class="forensic-panel ${panelCls}">
      <div class="forensic-head">
        <div class="forensic-score-wrap">
          ${getTrustBadgeHtml(c)}
          ${score >= 0 ? `<div class="trust-bar"><div class="trust-bar-fill" style="width:${score}%; background:${barColor};"></div></div>` : ''}
        </div>
        <div style="display:flex; gap:6px; flex-wrap:wrap;">
          <button type="button" class="btn small" onclick="runCertForensics(${c.id})">🔬 Zero-Trust tekshirish</button>
          ${c.fileUrl && !isPdf ? `<button type="button" class="btn small" onclick="openElaModal(${c.id}, 'tamper')">🖌️ Замазка xaritasi</button>` : ''}
          ${c.fileUrl && !isPdf ? `<button type="button" class="btn small" onclick="openElaModal(${c.id}, 'ela')">🔥 ELA</button>` : ''}
          ${score >= 0 && score < 75 && c.forensicSummary ? `<button type="button" class="btn small" onclick="applyForensicSummaryToIzoh(${c.id})" title="Tekshiruv xulosasini rad etish izohiga ko'chirish">⚡ Xulosani izohga</button>` : ''}
        </div>
      </div>
      ${summaryBoxHtml}
      ${detailsAccordionHtml}
    </div>
  `;
}

function renderCertsTable() {
  const tbody = document.getElementById('certsTableBody');
  const cardsContainer = document.getElementById('certsCardsContainer');
  const tableContainer = document.getElementById('certsTableContainer');
  if (!tbody || !cardsContainer || !tableContainer) return;

  const allCerts = state.certificates || [];
  const pendingCnt = allCerts.filter(c => getCertStatus(c) === 'KUTILMOQDA').length;
  const approvedCnt = allCerts.filter(c => getCertStatus(c) === 'TASDIQLANGAN').length;
  const rejectedCnt = allCerts.filter(c => getCertStatus(c) === 'RAD_ETILGAN').length;

  // Smart default: if pending certs exist on first load, show KUTILMOQDA immediately!
  if (!certStatusFilter) {
    certStatusFilter = pendingCnt > 0 ? 'KUTILMOQDA' : 'TASDIQLANGAN';
  }

  // Update sub-tab counters & active states
  const setCnt = (id, val) => { const el = document.getElementById(id); if (el) el.textContent = String(val); };
  setCnt('cntCertPending', pendingCnt);
  setCnt('cntCertApproved', approvedCnt);
  setCnt('cntCertRejected', rejectedCnt);
  setCnt('cntCertAll', allCerts.length);

  document.querySelectorAll('#certStatusTabs .cert-st-tab').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.status === certStatusFilter);
  });

  const btnApproveAll = document.getElementById('btnApproveAllPending');
  if (btnApproveAll) {
    btnApproveAll.style.display = (certStatusFilter === 'KUTILMOQDA' && pendingCnt > 0) ? 'inline-flex' : 'none';
  }

  const btnCards = document.getElementById('btnCertViewCards');
  const btnTable = document.getElementById('btnCertViewTable');
  if (btnCards) btnCards.classList.toggle('active', certViewMode === 'cards');
  if (btnTable) btnTable.classList.toggle('active', certViewMode === 'table');

  const clsFilter = document.getElementById('certClassFilter')?.value || '';
  const catFilter = document.getElementById('certCategoryFilter')?.value || '';
  const sortMode = document.getElementById('certSortSelect')?.value || 'newest';
  const search = (document.getElementById('certSearchInput')?.value || '').toLowerCase().trim();

  let filtered = allCerts.filter(c => {
    const st = getCertStatus(c);
    if (certStatusFilter !== 'ALL' && st !== certStatusFilter) return false;
    if (clsFilter && c.classCode !== clsFilter) return false;
    if (catFilter && c.category !== catFilter) return false;
    if (search) {
      const hay = `${c.studentName || ''} ${c.studentPhone || ''} ${c.title || ''} ${c.score || ''} ${c.classCode || ''} ${c.issuer || ''} ${c.reviewNote || ''} ${c.submittedBy || ''}`.toLowerCase();
      if (!hay.includes(search)) return false;
    }
    return true;
  });

  if (sortMode === 'student') {
    filtered = [...filtered].sort((a, b) => (a.studentName || '').localeCompare(b.studentName || ''));
  } else if (sortMode === 'class') {
    filtered = [...filtered].sort((a, b) => (a.classCode || '').localeCompare(b.classCode || '') || (a.studentName || '').localeCompare(b.studentName || ''));
  }

  const badge = document.getElementById('certCountBadge');
  if (badge) badge.textContent = `${filtered.length} ta`;
  updateCertBulkBar();

  if (certViewMode === 'cards') {
    cardsContainer.style.display = 'flex';
    tableContainer.style.display = 'none';
    renderCertVerifyCards(cardsContainer, filtered);
    return;
  }

  cardsContainer.style.display = 'none';
  tableContainer.style.display = 'block';

  if (filtered.length === 0) {
    tbody.innerHTML = '<tr><td colspan="12" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Ushbu bo\'limda sertifikatlar topilmadi.</td></tr>';
    return;
  }

  tbody.innerHTML = filtered.map(c => {
    const st = getCertStatus(c);
    const stBadge = st === 'TASDIQLANGAN'
      ? '<span class="tag tag-green">✅ Tasdiqlangan</span>'
      : (st === 'RAD_ETILGAN' ? '<span class="tag tag-red">❌ Rad etilgan</span>' : '<span class="tag tag-orange">⏳ Kutilmoqda</span>');
    const qrBadge = c.qrDetected
      ? (c.qrContent && /^https?:\/\//i.test(c.qrContent)
          ? `<a href="${escapeAttr(c.qrContent)}" target="_blank" rel="noopener" class="tag tag-green" style="text-decoration:none;">✅ QR havola ↗</a>`
          : `<span class="tag tag-green" title="${escapeAttr(c.qrContent || '')}">✅ QR bor</span>`)
      : `<span class="tag tag-orange" style="cursor:pointer;" onclick="rescanCertQr(${c.id})" title="Qayta skanerlash">⚠️ Yo'q</span>`;
    return `
    <tr>
      <td><input type="checkbox" class="cert-row-cb" value="${c.id}" ${selectedCertIds.has(c.id) ? 'checked' : ''} onchange="toggleCertCheck(${c.id}, this.checked)"></td>
      <td>${c.id}</td>
      <td>${stBadge}</td>
      <td><span class="clickable-link" onclick="openStudentDetail(${c.studentId})">${escapeHtml(c.studentName || '')}</span></td>
      <td><span class="tag tag-blue">${escapeHtml(c.classCode || '')}</span></td>
      <td><span class="tag tag-purple">${escapeHtml(c.category)}</span></td>
      <td><b>${escapeHtml(c.title)}</b>${c.reviewNote ? `<div style="font-size:11.5px; color:var(--muted); margin-top:2px;">Izoh: ${escapeHtml(c.reviewNote)}</div>` : ''}</td>
      <td><span class="tag tag-green">${escapeHtml(c.score || '-')}</span></td>
      <td>
        <div style="display:flex; flex-direction:column; gap:4px; align-items:flex-start;">
          ${qrBadge}
          ${typeof c.trustScore === 'number' && c.trustScore >= 0 ? getTrustBadgeHtml(c) : ''}
        </div>
      </td>
      <td>${escapeHtml(c.issueDate || '')}</td>
      <td>
        ${c.fileUrl ? `<button type="button" class="btn small" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')} (${escapeAttr(c.score || '-')})')">👁 Ko'rish</button>` : '<span style="color:var(--faint); font-size:12px;">Yo\'q</span>'}
      </td>
      <td>
        <div style="display:flex; gap:5px;">
          <button class="btn small" onclick="certViewMode='cards'; certExpandedReviewIds.add(${c.id}); renderCertsTable();" title="Tekshirish / Izoh yozish">⚖️</button>
          <button class="btn small" onclick="openCertModalForEdit(${c.id})" title="Tahrirlash">✏️</button>
          <button class="btn small danger" onclick="deleteCertificate(${c.id})" title="O'chirish">🗑</button>
        </div>
      </td>
    </tr>
  `;
  }).join('');
}

function renderCertVerifyCards(container, list) {
  if (list.length === 0) {
    const emptyMsg = certStatusFilter === 'KUTILMOQDA'
      ? '🎉 Tekshiruv kutayotgan sertifikatlar yo\'q! Yangi sertifikatlar Telegram bot orqali yuborilganda shu yerda paydo bo\'ladi.'
      : (certStatusFilter === 'RAD_ETILGAN'
          ? 'Rad etilgan sertifikatlar mavjud emas.'
          : 'Ushbu filtr bo\'yicha sertifikatlar topilmadi.');
    container.innerHTML = `<div style="text-align:center; padding:40px 20px; color:var(--muted); font-size:14px;">${emptyMsg}</div>`;
    return;
  }

  container.innerHTML = list.map(c => {
    const st = getCertStatus(c);
    const statusClass = st === 'TASDIQLANGAN' ? 'status-approved' : (st === 'RAD_ETILGAN' ? 'status-rejected' : 'status-pending');
    const statusLabel = st === 'TASDIQLANGAN' ? '✅ Tasdiqlangan' : (st === 'RAD_ETILGAN' ? '❌ Rad etilgan' : '⏳ Tekshiruv kutmoqda');
    const catCls = getCertCatBannerClass(c.category);
    const isPdf = (c.fileUrl || '').toLowerCase().endsWith('.pdf');
    const showControls = st === 'KUTILMOQDA' || certExpandedReviewIds.has(c.id);

    const mediaHtml = c.fileUrl
      ? (isPdf
          ? `<div class="cert-verify-media" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')}')">
               <div style="text-align:center; color:#1e293b; padding:20px;">
                 <div style="font-size:44px; margin-bottom:8px;">📄</div>
                 <div style="font-weight:700; font-size:14px;">PDF Sertifikat</div>
                 <div style="font-size:12px; color:#64748b; margin-top:4px;">Ochish uchun bosing</div>
               </div>
             </div>`
          : `<div class="cert-verify-media" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')} (${escapeAttr(c.score || '-')})')" title="To'liq ekranda kattalashtirish">
               <img src="${escapeAttr(c.fileUrl)}" alt="${escapeAttr(c.title || 'Sertifikat')}" loading="lazy">
               <span class="cert-zoom-hint">🔍 Kattalashtirish</span>
             </div>`)
      : `<div class="cert-verify-media" style="background:var(--surface); cursor:default;">
           <div style="text-align:center; color:var(--muted); padding:20px;">
             <div style="font-size:36px; margin-bottom:6px;">🖼️</div>
             <div style="font-size:12.5px;">Rasm biriktirilmagan</div>
           </div>
         </div>`;

    const qrIsUrl = c.qrContent && /^https?:\/\//i.test(c.qrContent.trim());
    const qrHtml = c.qrDetected
      ? `<div class="cert-qr-box qr-ok">
           <div style="min-width:0; word-break:break-all;">
             <b>✅ QR-kod rasmda aniqlandi:</b>
             ${qrIsUrl
               ? `<a href="${escapeAttr(c.qrContent.trim())}" target="_blank" rel="noopener" style="color:var(--accent); font-weight:700; margin-left:6px; text-decoration:underline;">🔗 Rasmiy tekshirish sahifasini ochish ↗</a>`
               : `<span style="margin-left:6px; font-family:monospace; font-size:12px;">${escapeHtml(c.qrContent || '')}</span>`}
           </div>
           ${qrIsUrl ? `<a href="${escapeAttr(c.qrContent.trim())}" target="_blank" rel="noopener" class="btn small primary" style="text-decoration:none; white-space:nowrap;">Tekshirish ↗</a>` : ''}
         </div>`
      : `<div class="cert-qr-box qr-missing">
           <div>
             <b>⚠️ QR-kod rasmda topilmadi!</b>
             <span style="color:var(--muted); margin-left:4px;">Sertifikatdagi QR-kod xira, kesilgan yoki qalbakilashtirilgan bo'lishi mumkin.</span>
           </div>
           ${c.fileUrl && !isPdf ? `<button type="button" class="btn small" onclick="rescanCertQr(${c.id})">🔍 Qayta skanerlash</button>` : ''}
         </div>`;

    const reviewDisplayHtml = (st !== 'KUTILMOQDA' && (c.reviewNote || c.reviewedAt))
      ? `<div class="cert-review-note-display ${st === 'RAD_ETILGAN' ? 'rejected' : 'approved'}">
           ${c.reviewNote ? `• <b>Izoh:</b> ${escapeHtml(c.reviewNote)}` : `• <b>Holati:</b> Rasmiy tekshiruvdan o'tdi`}
           ${c.reviewedAt ? ` <span style="color:var(--muted);">· ${escapeHtml(c.reviewedAt)}${c.reviewedBy ? ` (${escapeHtml(c.reviewedBy)})` : ''}</span>` : ''}
         </div>`
      : '';

    const quickChipsHtml = CERT_QUICK_REASONS.map(r =>
      `<button type="button" class="reason-chip" onclick="fillCertReason(${c.id}, '${escapeAttr(r)}')">+ ${escapeHtml(r)}</button>`
    ).join('');

    const modControlsHtml = showControls
      ? `<div class="cert-mod-controls">
           <div class="cert-quick-reasons">${quickChipsHtml}</div>
           <input type="text" id="certIzoh_${c.id}" class="cert-izoh-input" value="${escapeAttr(c.reviewNote || '')}" placeholder="Izoh / rad etish sababi (masalan: qr kod korinmagan umuman va sertifikat qalbakilashtirilgan)...">
           <div class="cert-mod-actions">
             <div style="display:flex; gap:8px; flex-wrap:wrap;">
               <button type="button" class="btn small btn-approve" onclick="reviewCert(${c.id}, 'TASDIQLANGAN')">✅ Tasdiqlash</button>
               <button type="button" class="btn small btn-reject" onclick="reviewCert(${c.id}, 'RAD_ETILGAN')">❌ Rad etish</button>
               ${st !== 'KUTILMOQDA' ? `<button type="button" class="btn small" onclick="reviewCert(${c.id}, 'KUTILMOQDA')">⏳ Tekshiruvga qaytarish</button>` : ''}
             </div>
             <div style="display:flex; gap:6px;">
               <button type="button" class="btn small" onclick="openCertModalForEdit(${c.id})" title="Ma'lumotlarni tahrirlash">✏️ Tahrirlash</button>
               <button type="button" class="btn small danger" onclick="deleteCertificate(${c.id})" title="O'chirish">🗑</button>
             </div>
           </div>
         </div>`
      : `<div class="cert-mod-actions" style="margin-top:4px; padding-top:10px; border-top:1px dashed var(--line);">
           <div style="display:flex; gap:8px; flex-wrap:wrap;">
             <button type="button" class="btn small" onclick="toggleCertModControls(${c.id})">⚖️ Holatni o'zgartirish / Izoh</button>
             ${st === 'RAD_ETILGAN' ? `<button type="button" class="btn small btn-approve" onclick="reviewCert(${c.id}, 'TASDIQLANGAN')">✅ Qayta tasdiqlash</button>` : ''}
           </div>
           <div style="display:flex; gap:6px;">
             <button type="button" class="btn small" onclick="openCertModalForEdit(${c.id})" title="Tahrirlash">✏️</button>
             <button type="button" class="btn small danger" onclick="deleteCertificate(${c.id})" title="O'chirish">🗑</button>
           </div>
         </div>`;

    const scoreSuffix = (c.score && c.score !== '-' && !(c.title || '').toLowerCase().includes(c.score.toLowerCase()))
      ? ` <span class="tag tag-green" style="font-size:13px; vertical-align:middle; margin-left:6px;">${escapeHtml(c.score)}</span>`
      : '';

    return `
      <div class="cert-verify-card ${statusClass}">
        ${mediaHtml}
        <div class="cert-verify-body">
          <div class="cert-cat-banner ${catCls}">
            <span>📜 ${escapeHtml(c.category || 'SERTIFIKAT')}</span>
            <span class="cert-status-pill">${statusLabel}</span>
          </div>

          <h3 class="cert-verify-title">${escapeHtml(c.title || 'Sertifikat')}${scoreSuffix}</h3>

          <div class="cert-verify-student">
            <b class="clickable-link" onclick="openStudentDetail(${c.studentId})">${escapeHtml(c.studentName || 'Noma\'lum o\'quvchi')}</b>
            <span>·</span>
            <span class="tag tag-blue">${escapeHtml(c.classCode || '-')}</span>
            ${c.studentPhone ? `<span>·</span><span>📞 ${escapeHtml(c.studentPhone)}</span>` : ''}
          </div>

          <div class="cert-verify-meta">
            <span>🏢 ${escapeHtml(c.issuer || 'Tashkilot ko\'rsatilmagan')}</span>
            <span>·</span>
            <span>📅 ${escapeHtml(c.issueDate || '-')}</span>
            <span>·</span>
            <span>👤 Yubordi: <b>${escapeHtml(c.submittedBy || 'Admin')}</b></span>
            <span>·</span>
            <span style="color:var(--faint);">ID #${c.id}</span>
          </div>

          ${qrHtml}
          ${renderForensicPanelHtml(c, isPdf)}
          ${reviewDisplayHtml}
          ${modControlsHtml}
        </div>
      </div>
    `;
  }).join('');
}

// ================= BSB / CHSB TABLE =================
function renderBsbTable() {
  const tbody = document.getElementById('bsbTableBody');
  if (!tbody) return;

  const search = (document.getElementById('bsbSearchInput')?.value || '').toLowerCase().trim();
  const clsFilter = document.getElementById('bsbClassFilter')?.value || '';
  const subj = document.getElementById('bsbSubjectFilter') ? document.getElementById('bsbSubjectFilter').value : '';
  const quarter = document.getElementById('bsbQuarterFilter') ? document.getElementById('bsbQuarterFilter').value : '';

  const filtered = state.bsbList.filter(b => {
    if (search && !(b.studentName || '').toLowerCase().includes(search)) return false;
    if (clsFilter && b.classCode !== clsFilter) return false;
    if (subj && b.subject !== subj) return false;
    if (quarter && String(b.quarter) !== String(quarter)) return false;
    return true;
  });

  if (filtered.length === 0) {
    tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Hozircha baholar kiritilmagan. «+ Baho kiritish» yoki «📊 Sinf bo\'yicha ommaviy baholash» tugmasini bosing.</td></tr>';
    return;
  }

  tbody.innerHTML = filtered.map(b => `
    <tr>
      <td>${b.id}</td>
      <td><span class="clickable-link" onclick="openStudentDetail(${b.studentId})">${escapeHtml(b.studentName || '')}</span></td>
      <td><span class="tag tag-blue">${escapeHtml(b.classCode || '')}</span></td>
      <td><b>${escapeHtml(b.subject || '')}</b></td>
      <td>${b.quarter}-chorak</td>
      <td><span class="tag tag-blue">${b.chsbScore} / 40</span></td>
      <td><b style="color:var(--accent); font-size:14px;">${b.finalScore || b.totalScore} / 100</b></td>
      <td>${escapeHtml(b.recordedDate || '')}</td>
      <td>
        <div style="display:flex; gap:6px;">
          <button class="btn small" onclick="openBsbModalForEdit(${b.id})">✏️ Tahrir</button>
          <button class="btn small danger" onclick="deleteBsb(${b.id})">O'chirish</button>
        </div>
      </td>
    </tr>
  `).join('');
}

// ================= EVENTS TABLE =================
function renderEventsTable() {
  const tbody = document.getElementById('eventsTableBody');
  if (!tbody) return;

  if (state.events.length === 0) {
    tbody.innerHTML = '<tr><td colspan="8" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Hozircha tadbirlar mavjud emas. «➕ Yangi tadbir yaratish» tugmasi orqali Zakovat, sport yoki debat tadbirlarini qo\'shing.</td></tr>';
    return;
  }

  tbody.innerHTML = state.events.map(ev => {
    const statusClass = ev.status === 'OTKAZILGAN' ? 'tag-green' : (ev.status === 'BEKOR_QILINGAN' ? 'tag-red' : 'tag-orange');
    const statusText = ev.status === 'OTKAZILGAN' ? 'O\'tkazilgan' : (ev.status === 'BEKOR_QILINGAN' ? 'Bekor qilingan' : 'Rejalashtirilgan');
    const classCount = ev.participatingClasses ? ev.participatingClasses.split(',').filter(x => x.trim()).length : 0;
    const winnerBadge = (ev.hasWinners && ev.winnerFirst) ? `<div style="font-size:11px; color:var(--orange); margin-top:2px;">🏆 G'olib: <b>${escapeHtml(ev.winnerFirst)}</b></div>` : '';
    return `
    <tr>
      <td>${ev.id}</td>
      <td><b>${escapeHtml(ev.title)}</b>${winnerBadge}</td>
      <td><span class="tag tag-purple">${escapeHtml(ev.category)}</span></td>
      <td>${escapeHtml(ev.eventDate)}</td>
      <td>${escapeHtml(ev.location || '')}</td>
      <td><span class="tag ${statusClass}">${statusText}</span></td>
      <td>
        <div><b>${classCount}</b> sinf</div>
        <div style="font-size:11px; color:var(--muted);">Parlament: ${ev.participantCount || 0}</div>
      </td>
      <td>
        <div style="display:flex; gap:6px;">
          <button class="btn small primary" onclick="openEventModalForEdit(${ev.id})">Davomat / Tahrir</button>
          <button class="btn small" onclick="openReportModal('event', '${ev.id}')">Hisobot</button>
          <button class="btn small danger" onclick="deleteEvent(${ev.id})">O'chirish</button>
        </div>
      </td>
    </tr>
  `;
  }).join('');
}

// ================= LEADERBOARD =================
function renderStudentAvatarHtml(s) {
  const name = (s && s.fullName ? s.fullName : 'O').trim();
  const parts = name.split(/\s+/).filter(Boolean);
  const initials = ((parts[0]?.[0] || '') + (parts[1]?.[0] || '')).toUpperCase() || 'ST';
  if (s && s.photoUrl && String(s.photoUrl).trim() && String(s.photoUrl).trim() !== '/logo.webp') {
    return `<img src="${escapeAttr(s.photoUrl)}" class="avatar" onerror="this.outerHTML='<span class=\\'avatar avatar-initials\\'>${escapeHtml(initials)}</span>'">`;
  }
  return `<span class="avatar avatar-initials">${escapeHtml(initials)}</span>`;
}

function renderLeaderboard() {
  const stBody = document.getElementById('leaderboardStudentsBody');
  const clsBody = document.getElementById('leaderboardClassesBody');
  if (!stBody || !clsBody) return;

  const topStudents = [...state.students]
    .sort((a, b) => b.certCount - a.certCount || (b.avgFinal || b.avgBsb || 0) - (a.avgFinal || a.avgBsb || 0))
    .slice(0, 15);

  if (topStudents.length === 0) {
    stBody.innerHTML = '<tr><td colspan="5" style="text-align:center; padding:32px; color:var(--muted); font-size:13.5px;">Hozircha o\'quvchilar ro\'yxatga olinmagan.</td></tr>';
  } else {
    stBody.innerHTML = topStudents.map((s, idx) => `
    <tr>
      <td class="nowrap-cell"><b>#${idx + 1}</b></td>
      <td>
        <div class="student-col" style="cursor:pointer;" onclick="openStudentDetail(${s.id})">
          ${renderStudentAvatarHtml(s)}
          <span><b>${escapeHtml(s.fullName)}</b></span>
        </div>
      </td>
      <td class="nowrap-cell"><span class="tag tag-blue">${escapeHtml(s.classCode)}</span></td>
      <td class="nowrap-cell"><span class="tag tag-green">${s.certCount} ta</span></td>
      <td class="nowrap-cell"><b>${(s.avgFinal || s.avgBsb || 0).toFixed(1)} ball</b></td>
    </tr>
  `).join('');
  }

  // Top classes (factoring in certificates, event participation, wins, and academic score)
  const classScores = state.classes.map(c => {
    const sts = state.students.filter(s => s.classId === c.id);
    const certs = sts.reduce((acc, s) => acc + (s.certCount || 0), 0);
    const graded = sts.filter(s => (s.avgFinal || s.avgBsb || 0) > 0);
    const avgFinal = graded.length ? graded.reduce((acc, s) => acc + (s.avgFinal || s.avgBsb || 0), 0) / graded.length : 0;

    const codeUpper = (c.code || '').toUpperCase();
    const legUpper = (c.legacyCode || '').toUpperCase();
    let evCount = 0;
    let winCount = 0;
    (state.events || []).forEach(ev => {
      const pList = (ev.participatingClasses || '').split(',').map(x => x.trim().toUpperCase()).filter(Boolean);
      if (pList.includes(codeUpper) || pList.includes(legUpper)) evCount++;
      if (ev.hasWinners) {
        const w1 = (ev.winnerFirst || '').trim().toUpperCase();
        if (w1 && (w1 === codeUpper || w1 === legUpper)) winCount++;
      }
    });

    return { ...c, certs, evCount, winCount, avgFinal: Math.round(avgFinal * 10) / 10 };
  }).sort((a, b) => (b.certs + b.evCount * 2 + b.winCount * 3) - (a.certs + a.evCount * 2 + a.winCount * 3) || b.certs - a.certs || b.avgFinal - a.avgFinal);

  clsBody.innerHTML = classScores.map((c, idx) => `
    <tr>
      <td><b>#${idx + 1}</b></td>
      <td><span class="tag tag-blue">${escapeHtml(c.code)}</span></td>
      <td><b>${escapeHtml(c.legacyCode)}</b></td>
      <td><span class="tag tag-green">${c.certs} ta</span></td>
      <td>
        <span class="tag tag-purple">${c.evCount} tadbir</span>
        ${c.winCount > 0 ? `<span class="tag tag-orange" style="margin-left:4px;">🏆 ${c.winCount}</span>` : ''}
      </td>
      <td><b>${(c.avgFinal || 0).toFixed(1)} ball</b></td>
    </tr>
  `).join('');
}

// ================= STUDENT DETAIL PROFILE MODAL =================
async function openStudentDetail(studentId) {
  try {
    const res = await fetch(`/api/students/${studentId}`);
    const data = await res.json();
    const s = data.student;
    const certs = data.certificates || [];
    const bsb = data.assessments || [];

    const body = document.getElementById('studentDetailBody');
    body.innerHTML = `
      <div class="profile-head">
        <img src="${s.photoUrl || '/logo.webp'}" class="profile-avatar">
        <div class="profile-info" style="flex:1;">
          <h2>${escapeHtml(s.fullName)}</h2>
          <p>Sinfi: <b>${escapeHtml(s.classCode)}</b> (Eski: ${escapeHtml(s.legacyCode || '-')}) • ${s.gender === 'AYOL' ? 'Qiz bola' : 'O\'g\'il bola'}</p>
          <p style="margin-top:4px;">Tel: ${escapeHtml(s.phone || 'Kiritilmagan')} • Telegram: <b>${escapeHtml(s.telegramUsername || '-')}</b></p>
          <div style="margin-top:8px; display:flex; gap:6px; flex-wrap:wrap;">
            <button class="btn small primary" onclick="closeModal('studentDetailModal'); openCertModal(${s.id})">+ Sertifikat qo'shish</button>
            <button class="btn small" onclick="closeModal('studentDetailModal'); openBsbModal(${s.id})">+ Baho kiritish</button>
            <button class="btn small" onclick="closeModal('studentDetailModal'); openStudentModalForEdit(${s.id})">✏️ Tahrirlash</button>
          </div>
        </div>
      </div>

      <div class="profile-stats">
        <div class="p-stat">
          <div class="ps-val">${certs.length}</div>
          <div class="ps-lbl">Sertifikatlar</div>
        </div>
        <div class="p-stat">
          <div class="ps-val" style="color:var(--accent);">${(s.avgChsb || 0).toFixed(1)}</div>
          <div class="ps-lbl">O'rtacha CHSB (40)</div>
        </div>
        <div class="p-stat">
          <div class="ps-val" style="color:var(--green);">${(s.avgFinal || s.avgBsb || 0).toFixed(1)}</div>
          <div class="ps-lbl">Yakuniy ball (100)</div>
        </div>
        <div class="p-stat">
          <div class="ps-val">${s.volunteerHours || 0}</div>
          <div class="ps-lbl">Volontyorlik (soat)</div>
        </div>
      </div>

      <h4 style="font-size:15px; margin-bottom:10px;">Sertifikatlar ro'yxati:</h4>
      ${certs.length === 0 ? '<p style="color:var(--muted); font-size:13px;">Hozircha sertifikatlar mavjud emas.</p>' : `
        <div class="table-wrap" style="margin-bottom:16px;">
          <table>
            <thead>
              <tr>
                <th>Yo'nalish</th>
                <th>Sertifikat</th>
                <th>Ball</th>
                <th>Tashkilot</th>
                <th>Sana</th>
                <th>Amal</th>
              </tr>
            </thead>
            <tbody>
              ${certs.map(c => `
                <tr>
                  <td><span class="tag tag-purple">${escapeHtml(c.category)}</span></td>
                  <td><b>${escapeHtml(c.title)}</b></td>
                  <td><span class="tag tag-green">${escapeHtml(c.score || '-')}</span></td>
                  <td>${escapeHtml(c.issuer || '')}</td>
                  <td>${escapeHtml(c.issueDate || '')}</td>
                  <td>
                    <div style="display:flex; gap:4px;">
                      ${c.fileUrl ? `<button class="btn small" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(s.fullName || '')}', '${escapeAttr(c.title || '')}')">👁</button>` : ''}
                      <button class="btn small" onclick="closeModal('studentDetailModal'); openCertModalForEdit(${c.id})">✏️</button>
                    </div>
                  </td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      `}

      <h4 style="font-size:15px; margin-bottom:10px;">CHSB va Yakuniy baholar:</h4>
      ${bsb.length === 0 ? '<p style="color:var(--muted); font-size:13px;">Baholar kiritilmagan.</p>' : `
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Fan</th>
                <th>Chorak</th>
                <th>CHSB (40)</th>
                <th>Yakuniy ball (100)</th>
                <th>Sana</th>
                <th>Amal</th>
              </tr>
            </thead>
            <tbody>
              ${bsb.map(b => `
                <tr>
                  <td><b>${escapeHtml(b.subject)}</b></td>
                  <td>${b.quarter}-chorak</td>
                  <td><span class="tag tag-blue">${b.chsbScore} / 40</span></td>
                  <td><b style="color:var(--accent); font-size:13px;">${b.finalScore || b.totalScore} / 100</b></td>
                  <td>${escapeHtml(b.recordedDate || '')}</td>
                  <td>
                    <button class="btn small" onclick="closeModal('studentDetailModal'); openBsbModalForEdit(${b.id})">✏️ Tahrir</button>
                  </td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      `}
    `;

    document.getElementById('btnDownloadSingleStudentReport').onclick = () => {
      openReportModal('student', String(studentId));
    };

    openModal('studentDetailModal');
  } catch (err) {
    console.error(err);
    showToast('⚠️ O\'quvchi profilini yuklashda xatolik');
  }
}

// ================= REPORT MODAL & 5 FORMAT EXPORTS =================
function openReportModal(scope = 'school', targetId = '') {
  let mappedScope = scope;
  if (scope === 'student_list' || scope === 'certs' || scope === 'bsb' || scope === 'leaderboard') {
    mappedScope = 'school';
  }

  const scopeSel = document.getElementById('reportScopeSelect');
  if (scopeSel) {
    scopeSel.value = mappedScope;
  }
  onReportScopeChange();

  if (targetId) {
    const tSel = document.getElementById('reportTargetSelect');
    if (tSel) tSel.value = targetId;
  }

  // Pre-configure checkboxes based on button context
  if (scope === 'student_list') {
    toggleAllChecks(false);
    document.getElementById('chkStudentList').checked = true;
    document.getElementById('chkContacts').checked = true;
    document.getElementById('chkClassRankings').checked = true;
    document.getElementById('chkOfficialHeader').checked = true;
  } else if (scope === 'certs') {
    toggleAllChecks(false);
    document.getElementById('chkStudentList').checked = true;
    document.getElementById('chkCertificates').checked = true;
    document.getElementById('chkCertStats').checked = true;
    document.getElementById('chkOfficialHeader').checked = true;
  } else if (scope === 'bsb') {
    toggleAllChecks(false);
    document.getElementById('chkStudentList').checked = true;
    document.getElementById('chkChsb').checked = true;
    document.getElementById('chkBsb').checked = true;
    document.getElementById('chkSubjectBreakdown').checked = true;
    document.getElementById('chkOfficialHeader').checked = true;
  } else if (scope === 'leaderboard') {
    toggleAllChecks(false);
    document.getElementById('chkStudentRankings').checked = true;
    document.getElementById('chkClassRankings').checked = true;
    document.getElementById('chkChsb').checked = true;
    document.getElementById('chkBsb').checked = true;
    document.getElementById('chkCertStats').checked = true;
    document.getElementById('chkOfficialHeader').checked = true;
  } else if (scope === 'school' || scope === 'class' || scope === 'parallel') {
    toggleAllChecks(true);
  }

  openModal('reportModal');
}

function onReportScopeChange() {
  const scope = document.getElementById('reportScopeSelect').value;
  const grp = document.getElementById('reportTargetGroup');
  const sel = document.getElementById('reportTargetSelect');
  const lbl = document.getElementById('reportTargetLabel');

  if (scope === 'school') {
    grp.style.display = 'none';
  } else if (scope === 'parallel') {
    grp.style.display = 'block';
    lbl.textContent = 'Parallel (sinf guruhi)ni tanlang:';
    sel.innerHTML = [5,6,7,8,9,10,11].map(g => `<option value="${g}">${g}-sinflar paralleli</option>`).join('');
  } else if (scope === 'class') {
    grp.style.display = 'block';
    lbl.textContent = 'Aniq sinfni tanlang:';
    sel.innerHTML = state.classes.map(c => `<option value="${c.code}">${c.code} (${c.legacyCode})</option>`).join('');
  } else if (scope === 'event') {
    grp.style.display = 'block';
    lbl.textContent = 'Tadbirni tanlang:';
    sel.innerHTML = '<option value="">Barcha maktab tadbirlari (Umumiy hisobot)</option>' + state.events.map(e => `<option value="${e.id}">${escapeHtml(e.title)} (${escapeHtml(e.eventDate || '')})</option>`).join('');
  } else if (scope === 'student') {
    grp.style.display = 'block';
    lbl.textContent = 'O\'quvchini tanlang:';
    sel.innerHTML = state.students.map(s => `<option value="${s.id}">${s.fullName} (${s.classCode})</option>`).join('');
  }
}

function selectFormat(fmt) {
  selectedReportFormat = fmt;
  document.querySelectorAll('.format-btn').forEach(b => {
    b.classList.toggle('active', b.dataset.fmt === fmt);
  });
}

function toggleAllChecks(check) {
  document.querySelectorAll('.checklist-grid input[type="checkbox"]').forEach(c => c.checked = check);
}

async function executeReportDownload() {
  const btn = document.getElementById('btnExecuteDownload');
  btn.disabled = true;
  btn.textContent = '⏳ Yuklanmoqda...';

  const scope = document.getElementById('reportScopeSelect').value;
  const targetId = scope === 'school' ? '' : document.getElementById('reportTargetSelect').value;

  const payload = {
    format: selectedReportFormat,
    scope: scope,
    targetId: targetId,
    incStudentList: document.getElementById('chkStudentList').checked,
    incContacts: document.getElementById('chkContacts').checked,
    incCertificates: document.getElementById('chkCertificates').checked,
    incCertStats: document.getElementById('chkCertStats').checked,
    incBsb: document.getElementById('chkBsb').checked,
    incChsb: document.getElementById('chkChsb').checked,
    incSubjectBreakdown: document.getElementById('chkSubjectBreakdown').checked,
    incVolunteering: document.getElementById('chkVolunteering').checked,
    incEvents: document.getElementById('chkEvents').checked,
    incAttendance: document.getElementById('chkAttendance').checked,
    incStudentRankings: document.getElementById('chkStudentRankings').checked,
    incClassRankings: document.getElementById('chkClassRankings').checked,
    incStarastaInfo: document.getElementById('chkStarastaInfo').checked,
    incOfficialHeader: document.getElementById('chkOfficialHeader').checked
  };

  try {
    const res = await fetch('/api/reports/download', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });

    if (!res.ok) throw new Error('Yuklab olishda xatolik yuz berdi');

    const blob = await res.blob();
    const disposition = res.headers.get('Content-Disposition') || '';
    let filename = `sergeli_tim_hisobot_${Date.now()}.${selectedReportFormat}`;
    const match = disposition.match(/filename="?([^";]+)"?/);
    if (match && match[1]) filename = match[1];

    const url = window.URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    window.URL.revokeObjectURL(url);

    closeModal('reportModal');
    showToast(`✅ Hisobot muvaffaqiyatli saqlandi: ${filename}`);
  } catch (err) {
    console.error(err);
    showToast('⚠️ Hisobotni yaratishda xatolik yuz berdi');
  } finally {
    btn.disabled = false;
    btn.textContent = 'Hisobotni yuklab olish';
  }
}

// ================= ADD / EDIT STUDENT =================
function openStudentModalForEdit(studentId) {
  document.getElementById('editStudentId').value = studentId || '';
  document.getElementById('editStudentPhotoFile').value = '';

  if (studentId) {
    const s = state.students.find(x => x.id === studentId);
    if (s) {
      document.getElementById('studentEditTitle').textContent = 'O\'quvchi ma\'lumotlarini tahrirlash';
      document.getElementById('editStudentFullName').value = s.fullName;
      document.getElementById('editStudentClassSelect').value = s.classId;
      document.getElementById('editStudentGender').value = s.gender || 'ERKAK';
      document.getElementById('editStudentBirthDate').value = s.birthDate || '';
      document.getElementById('editStudentPhone').value = s.phone || '';
      document.getElementById('editStudentTelegram').value = s.telegramUsername || '';
      document.getElementById('editStudentNotes').value = s.notes || '';
    }
  } else {
    document.getElementById('studentEditTitle').textContent = 'Yangi o\'quvchi qo\'shish';
    document.getElementById('editStudentFullName').value = '';
    document.getElementById('editStudentPhone').value = '';
    document.getElementById('editStudentTelegram').value = '';
    document.getElementById('editStudentNotes').value = '';
    document.getElementById('editStudentBirthDate').value = '';
  }
  openModal('studentEditModal');
}

async function saveStudentFromModal() {
  const id = document.getElementById('editStudentId').value;
  const fullName = document.getElementById('editStudentFullName').value.trim();
  const classId = document.getElementById('editStudentClassSelect').value;

  if (!fullName) {
    showToast('⚠️ Iltimos, o\'quvchining to\'liq familiyasi va ismini kiriting.');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    classId: Number(classId),
    fullName: fullName,
    gender: document.getElementById('editStudentGender').value,
    birthDate: document.getElementById('editStudentBirthDate').value,
    phone: document.getElementById('editStudentPhone').value,
    telegramUsername: document.getElementById('editStudentTelegram').value,
    notes: document.getElementById('editStudentNotes').value
  };

  try {
    const res = await fetch('/api/students', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const saved = await res.json();

    // Check if photo file uploaded
    const photoFile = document.getElementById('editStudentPhotoFile').files[0];
    if (photoFile && saved.id) {
      const fd = new FormData();
      fd.append('file', photoFile);
      await fetch(`/api/students/${saved.id}/photo`, { method: 'POST', body: fd });
    }

    closeModal('studentEditModal');
    showToast('✅ O\'quvchi muvaffaqiyatli saqlandi!');
    fetchAllData();
  } catch (err) {
    console.error(err);
    showToast('⚠️ Saqlashda xatolik yuz berdi');
  }
}

async function deleteStudent(id) {
  if (!confirm('Ushbu o\'quvchini ro\'yxatdan o\'chirishga ishonchingiz komilmi?')) return;
  try {
    await fetch(`/api/students/${id}`, { method: 'DELETE' });
    showToast('✅ O\'quvchi o\'chirildi');
    fetchAllData();
  } catch (err) {
    showToast('⚠️ O\'chirishda xatolik');
  }
}

// ================= ADD / EDIT CERTIFICATE =================
function openCertModal(studentId = null) {
  document.getElementById('certModalTitle').textContent = 'Yangi sertifikat kiritish';
  document.getElementById('editCertId').value = '';
  document.getElementById('editCertExistingFileUrl').value = '';
  document.getElementById('certTitleInput').value = '';
  document.getElementById('certScoreInput').value = '';
  document.getElementById('certIssuerInput').value = '';
  document.getElementById('certDateInput').value = new Date().toISOString().split('T')[0];
  document.getElementById('certFileInput').value = '';
  const clsF = document.getElementById('certModalClassFilter');
  const stS = document.getElementById('certModalStudentSearch');
  if (clsF) clsF.value = '';
  if (stS) stS.value = '';
  filterStudentDropdown('certStudentSelect', 'certModalClassFilter', 'certModalStudentSearch', studentId);

  const fileBox = document.getElementById('certCurrentFileBox');
  if (fileBox) fileBox.style.display = 'none';

  if (studentId && document.getElementById('certStudentSelect')) {
    document.getElementById('certStudentSelect').value = String(studentId);
  }
  openModal('certModal');
}

function openCertModalForEdit(certId) {
  const c = (state.certificates || []).find(item => item.id === certId);
  if (!c) return;

  document.getElementById('certModalTitle').textContent = `Sertifikatni tahrirlash (#${certId})`;
  document.getElementById('editCertId').value = String(c.id);
  document.getElementById('editCertExistingFileUrl').value = c.fileUrl || '';

  const clsF = document.getElementById('certModalClassFilter');
  const stS = document.getElementById('certModalStudentSearch');
  if (clsF) clsF.value = '';
  if (stS) stS.value = '';
  filterStudentDropdown('certStudentSelect', 'certModalClassFilter', 'certModalStudentSearch', c.studentId);

  if (document.getElementById('certCategorySelect')) {
    document.getElementById('certCategorySelect').value = c.category || 'BOSHQA';
  }
  document.getElementById('certTitleInput').value = c.title || '';
  document.getElementById('certScoreInput').value = c.score || '';
  document.getElementById('certIssuerInput').value = c.issuer || '';
  document.getElementById('certDateInput').value = c.issueDate || new Date().toISOString().split('T')[0];
  document.getElementById('certFileInput').value = '';

  const fileBox = document.getElementById('certCurrentFileBox');
  if (fileBox) {
    if (c.fileUrl) {
      fileBox.innerHTML = `📁 <b>Mavjud fayl:</b> <a href="javascript:void(0)" onclick="openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName || '')}', '${escapeAttr(c.title || '')}')" style="color:var(--primary); font-weight:600;">👁 Ko'rish</a> <span style="color:var(--muted); font-size:11px;">(Yangi fayl tanlamasangiz saqlanib qoladi)</span>`;
      fileBox.style.display = 'block';
    } else {
      fileBox.style.display = 'none';
    }
  }

  openModal('certModal');
}

async function saveCertificateFromModal() {
  const id = document.getElementById('editCertId').value;
  const existingFileUrl = document.getElementById('editCertExistingFileUrl').value;
  const studentId = document.getElementById('certStudentSelect').value;
  const category = document.getElementById('certCategorySelect').value;
  const title = document.getElementById('certTitleInput').value.trim();
  const score = document.getElementById('certScoreInput').value.trim();
  const issuer = document.getElementById('certIssuerInput').value.trim();
  const date = document.getElementById('certDateInput').value;

  if (!title) {
    showToast('⚠️ Iltimos, sertifikat nomini kiriting.');
    return;
  }
  if (!studentId) {
    showToast('⚠️ Iltimos, o\'quvchini tanlang.');
    return;
  }

  const existingCert = id ? (state.certificates || []).find(c => c.id === Number(id)) : null;
  let qrDetected = existingCert ? !!existingCert.qrDetected : false;
  let qrContent = existingCert ? (existingCert.qrContent || '') : '';

  let fileUrl = existingFileUrl || '';
  const file = document.getElementById('certFileInput').files[0];
  if (file) {
    const fd = new FormData();
    fd.append('file', file);
    try {
      const upRes = await fetch('/api/certificates/upload', { method: 'POST', body: fd });
      const upData = await upRes.json();
      if (upData.fileUrl) {
        fileUrl = upData.fileUrl;
        qrDetected = !!upData.qrDetected;
        qrContent = upData.qrContent || '';
      }
    } catch (e) {
      console.warn('File upload failed', e);
    }
  }

  const preservedStatus = existingCert ? getCertStatus(existingCert) : 'TASDIQLANGAN';
  const payload = {
    id: id ? Number(id) : null,
    studentId: Number(studentId),
    category: category,
    title: title,
    score: score,
    issuer: issuer,
    issueDate: date,
    fileUrl: fileUrl,
    verified: preservedStatus === 'TASDIQLANGAN',
    status: preservedStatus,
    reviewNote: existingCert ? (existingCert.reviewNote || '') : '',
    reviewedBy: existingCert ? (existingCert.reviewedBy || '') : '',
    reviewedAt: existingCert ? (existingCert.reviewedAt || '') : '',
    qrDetected: qrDetected,
    qrContent: qrContent,
    fileSha256: (!file && existingCert) ? (existingCert.fileSha256 || '') : '',
    imagePhash: (!file && existingCert) ? (existingCert.imagePhash || '') : '',
    trustScore: (!file && existingCert && typeof existingCert.trustScore === 'number') ? existingCert.trustScore : -1,
    forensicVerdict: (!file && existingCert) ? (existingCert.forensicVerdict || '') : '',
    forensicSummary: (!file && existingCert) ? (existingCert.forensicSummary || '') : '',
    forensicDetails: (!file && existingCert) ? (existingCert.forensicDetails || '[]') : '[]',
    submittedBy: existingCert ? (existingCert.submittedBy || 'Admin') : 'Admin'
  };

  try {
    const res = await fetch('/api/certificates', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    if (res.ok) {
      closeModal('certModal');
      showToast(id ? '✅ Sertifikat muvaffaqiyatli tahrirlandi!' : '✅ Yangi sertifikat muvaffaqiyatli saqlandi!');
      fetchAllData();
    } else {
      showToast('⚠️ Sertifikatni saqlashda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function deleteCertificate(id) {
  if (!confirm('Sertifikatni o\'chirishga ishonchingiz komilmi?')) return;
  try {
    await fetch(`/api/certificates/${id}`, { method: 'DELETE' });
    showToast('✅ Sertifikat o\'chirildi');
    fetchAllData();
  } catch (err) {
    showToast('⚠️ Xatolik yuz berdi');
  }
}

let bulkCertSelectedFiles = [];
let bulkCertPreviewTimer = null;

function initBulkCertDropzone() {
  const dz = document.getElementById('bulkCertDropzone');
  if (!dz || dz.dataset.bound) return;
  dz.dataset.bound = '1';
  dz.addEventListener('dragover', (e) => {
    e.preventDefault();
    dz.classList.add('dragover');
  });
  dz.addEventListener('dragleave', () => dz.classList.remove('dragover'));
  dz.addEventListener('drop', (e) => {
    e.preventDefault();
    dz.classList.remove('dragover');
    if (e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files.length) {
      onBulkCertFilesPicked(e.dataTransfer.files);
    }
  });
}

function onBulkCertFilesPicked(fileList) {
  if (!fileList || !fileList.length) return;
  for (let i = 0; i < fileList.length; i++) {
    bulkCertSelectedFiles.push(fileList[i]);
  }
  const fi = document.getElementById('bulkCertFilesInput');
  if (fi) fi.value = '';
  renderBulkCertThumbs();
  scheduleBulkCertPreview();
}

function removeBulkCertFile(idx) {
  bulkCertSelectedFiles.splice(idx, 1);
  renderBulkCertThumbs();
  scheduleBulkCertPreview();
}

function renderBulkCertThumbs() {
  const wrap = document.getElementById('bulkCertThumbs');
  if (!wrap) return;
  if (bulkCertSelectedFiles.length === 0) {
    wrap.innerHTML = '';
    return;
  }
  wrap.innerHTML = bulkCertSelectedFiles.map((f, idx) => {
    const isImg = f.type && f.type.startsWith('image/');
    const objUrl = isImg ? URL.createObjectURL(f) : null;
    return `
      <div class="thumb-item" title="${escapeHtml(f.name)}">
        <span class="thumb-num">#${idx + 1}</span>
        <button type="button" class="thumb-rm" onclick="event.stopPropagation(); removeBulkCertFile(${idx})">×</button>
        ${objUrl ? `<img src="${objUrl}" alt="${escapeHtml(f.name)}">` : `<div style="padding:6px; text-align:center; word-break:break-all;">📄 ${escapeHtml(f.name.slice(0, 12))}</div>`}
      </div>
    `;
  }).join('');
}

function fillBulkCertSample(mode) {
  const ta = document.getElementById('bulkCertLinesInput');
  if (!ta) return;
  if (mode === 'blocks') {
    ta.value = `Sinf: 9-B\nO'quvchi: Hayot Hayotov\nSertifikat: IELTS 7.5\nBall: 7.5\n\nSinf: 9-B\nO'quvchi: Asad Asadov\nSertifikat: SAT 1450\nBall: 1450`;
  } else {
    ta.value = `1. 9-B Hayot Hayotov - IELTS 7.5\n2. 9-B Asad Asadov - SAT 1450\n3. 10-A Malika Olimova - Milliy sertifikat B2`;
  }
  scheduleBulkCertPreview();
}

function scheduleBulkCertPreview() {
  clearTimeout(bulkCertPreviewTimer);
  bulkCertPreviewTimer = setTimeout(runBulkCertPreview, 250);
}

async function runBulkCertPreview() {
  const box = document.getElementById('bulkCertPreviewBox');
  const linesText = (document.getElementById('bulkCertLinesInput')?.value || '').trim();
  const defaultClassId = document.getElementById('bulkCertClassSelect')?.value || '';
  if (!box) return;
  if (!linesText) {
    box.style.display = 'none';
    box.innerHTML = '';
    return;
  }
  try {
    const res = await fetch('/api/certificates/preview-parse', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        defaultClassId: defaultClassId ? Number(defaultClassId) : null,
        linesText
      })
    });
    if (!res.ok) return;
    const data = await res.json();
    const rows = data.rows || [];
    if (rows.length === 0) {
      box.style.display = 'none';
      return;
    }
    const fCount = bulkCertSelectedFiles.length;
    box.style.display = 'block';
    box.innerHTML = `
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:6px; font-size:12.5px;">
        <span><b>🔎 Dastlabki tekshiruv:</b> <span style="color:var(--green); font-weight:700;">✅ ${data.validCount} ta tayyor</span>${data.errorCount > 0 ? ` • <span style="color:var(--red); font-weight:700;">⚠️ ${data.errorCount} ta xato</span>` : ''}</span>
        <span style="color:var(--muted);">Biriktirilgan fayllar: <b>${fCount} ta</b></span>
      </div>
      <div class="table-wrap" style="max-height:190px; overflow-y:auto;">
        <table>
          <thead>
            <tr>
              <th>№</th>
              <th>Sinf</th>
              <th>O'quvchi</th>
              <th>Sertifikat</th>
              <th>Ball</th>
              <th>Holat</th>
            </tr>
          </thead>
          <tbody>
            ${rows.map((r, idx) => `
              <tr>
                <td>${r.index}</td>
                <td><span class="tag tag-blue">${escapeHtml(r.classCode)}</span></td>
                <td><b>${escapeHtml(r.studentName)}</b></td>
                <td>${escapeHtml(r.certTitle)}</td>
                <td><span class="tag tag-green">${escapeHtml(r.score)}</span></td>
                <td>${r.valid ? `<span style="color:var(--green); font-weight:600;">✅ Tayyor${fCount > idx ? ` (#${idx + 1} rasm)` : ''}</span>` : `<span style="color:var(--red); font-size:12px;">⚠️ ${escapeHtml(r.error)}</span>`}</td>
              </tr>
            `).join('')}
          </tbody>
        </table>
      </div>
    `;
  } catch (ignored) {}
}

function openBulkCertModal() {
  const sel = document.getElementById('bulkCertClassSelect');
  if (sel) {
    sel.innerHTML = '<option value="">-- Qatorlarda ko\'rsatilgan sinf bo\'yicha --</option>'
      + (state.classes || []).map(c => `<option value="${c.id}">${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`).join('');
  }
  const ta = document.getElementById('bulkCertLinesInput');
  if (ta) ta.value = '';
  const fi = document.getElementById('bulkCertFilesInput');
  if (fi) fi.value = '';
  bulkCertSelectedFiles = [];
  renderBulkCertThumbs();
  const pb = document.getElementById('bulkCertPreviewBox');
  if (pb) { pb.style.display = 'none'; pb.innerHTML = ''; }
  const rb = document.getElementById('bulkCertResultBox');
  if (rb) { rb.style.display = 'none'; rb.innerHTML = ''; }
  openModal('bulkCertModal');
}

async function saveBulkCertificatesFromModal() {
  const btn = document.getElementById('btnSaveBulkCerts');
  const defaultClassId = document.getElementById('bulkCertClassSelect')?.value || '';
  const linesText = (document.getElementById('bulkCertLinesInput')?.value || '').trim();
  const files = bulkCertSelectedFiles;
  const resBox = document.getElementById('bulkCertResultBox');

  if (!linesText) {
    showToast('⚠️ Iltimos, kamida bitta sertifikat qatorini kiriting.');
    return;
  }

  if (btn) { btn.disabled = true; btn.textContent = '⏳ Saqlanmoqda...'; }
  try {
    const uploadedUrls = [];
    for (let i = 0; i < files.length; i++) {
      const fd = new FormData();
      fd.append('file', files[i]);
      const upRes = await fetch('/api/certificates/upload', { method: 'POST', body: fd });
      if (upRes.ok) {
        const upData = await upRes.json();
        if (upData.fileUrl) uploadedUrls.push(upData.fileUrl);
      }
    }

    const res = await fetch('/api/certificates/bulk', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        defaultClassId: defaultClassId ? Number(defaultClassId) : null,
        linesText,
        fileUrls: uploadedUrls
      })
    });
    const data = await res.json();
    if (res.ok && data.addedCount > 0) {
      showToast(`✅ ${data.addedCount} ta sertifikat muvaffaqiyatli saqlandi!`);
      fetchAllData();
      if (data.skippedCount > 0 && resBox) {
        resBox.style.display = 'block';
        resBox.style.background = 'rgba(255,149,0,0.12)';
        resBox.style.border = '1px solid rgba(255,149,0,0.35)';
        resBox.innerHTML = `<b>✅ Saqlandi: ${data.addedCount} ta</b><br><b>⚠️ O'tkazib yuborildi (${data.skippedCount} ta):</b><ul style="margin:6px 0 0 18px;">${(data.skipped || []).map(s => `<li>${escapeHtml(s)}</li>`).join('')}</ul>`;
      } else {
        closeModal('bulkCertModal');
      }
    } else {
      if (resBox) {
        resBox.style.display = 'block';
        resBox.style.background = 'rgba(255,59,48,0.12)';
        resBox.style.border = '1px solid rgba(255,59,48,0.35)';
        const errs = (data.skipped || []).map(s => `<li>${escapeHtml(s)}</li>`).join('');
        resBox.innerHTML = `<b>⚠️ Hech qanday sertifikat saqlanmadi.</b>${errs ? `<ul style="margin:6px 0 0 18px;">${errs}</ul>` : ''}`;
      }
      showToast('⚠️ Formatni tekshiring');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  } finally {
    if (btn) { btn.disabled = false; btn.textContent = 'Barchasini saqlash'; }
  }
}

// ================= ADD / EDIT ASSESSMENT =================
function openBsbModal(studentId = null) {
  document.getElementById('bsbModalTitle').textContent = 'CHSB va Yakuniy bahoni kiritish';
  document.getElementById('editBsbId').value = '';
  const chsb = document.getElementById('chsbScoreInput');
  const final = document.getElementById('finalScoreInput');
  if (chsb) chsb.value = '';
  if (final) final.value = '';
  document.getElementById('bsbDateInput').value = new Date().toISOString().split('T')[0];

  const clsF = document.getElementById('bsbModalClassFilter');
  const stS = document.getElementById('bsbModalStudentSearch');
  if (clsF) clsF.value = '';
  if (stS) stS.value = '';
  filterStudentDropdown('bsbStudentSelect', 'bsbModalClassFilter', 'bsbModalStudentSearch', studentId);

  openModal('bsbModal');
}

function openBsbModalForEdit(bsbId) {
  const b = (state.bsbList || []).find(item => item.id === bsbId);
  if (!b) return;

  document.getElementById('bsbModalTitle').textContent = `Bahoni tahrirlash (#${bsbId})`;
  document.getElementById('editBsbId').value = String(b.id);

  const clsF = document.getElementById('bsbModalClassFilter');
  const stS = document.getElementById('bsbModalStudentSearch');
  if (clsF) clsF.value = '';
  if (stS) stS.value = '';
  filterStudentDropdown('bsbStudentSelect', 'bsbModalClassFilter', 'bsbModalStudentSearch', b.studentId);

  if (document.getElementById('bsbSubjectSelect')) {
    document.getElementById('bsbSubjectSelect').value = b.subject;
  }
  if (document.getElementById('bsbQuarterSelect')) {
    document.getElementById('bsbQuarterSelect').value = String(b.quarter);
  }
  document.getElementById('chsbScoreInput').value = b.chsbScore != null ? b.chsbScore : '';
  document.getElementById('finalScoreInput').value = (b.finalScore != null ? b.finalScore : b.totalScore) ?? '';
  document.getElementById('bsbDateInput').value = b.recordedDate || new Date().toISOString().split('T')[0];

  openModal('bsbModal');
}

async function saveBsbFromModal() {
  const id = document.getElementById('editBsbId').value;
  const studentId = document.getElementById('bsbStudentSelect').value;
  const subject = document.getElementById('bsbSubjectSelect').value;
  const quarter = document.getElementById('bsbQuarterSelect').value;
  const chsb = parseFloat(document.getElementById('chsbScoreInput').value) || 0;
  const finalScore = parseFloat(document.getElementById('finalScoreInput').value) || 0;
  const date = document.getElementById('bsbDateInput').value;

  if (!studentId) {
    showToast('⚠️ Iltimos, o\'quvchini tanlang.');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    studentId: Number(studentId),
    subject: subject,
    quarter: Number(quarter),
    chsbScore: Math.min(40, Math.max(0, chsb)),
    finalScore: Math.min(100, Math.max(0, finalScore)),
    totalScore: Math.min(100, Math.max(0, finalScore)),
    recordedDate: date
  };

  try {
    const res = await fetch('/api/bsb', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    if (res.ok) {
      closeModal('bsbModal');
      showToast(id ? '✅ Baho muvaffaqiyatli tahrirlandi!' : '✅ Baho muvaffaqiyatli saqlandi!');
      fetchAllData();
    } else {
      showToast('⚠️ Bahoni saqlashda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Bahoni saqlashda tarmoq xatosi');
  }
}

async function deleteBsb(id) {
  if (!confirm('Ushbu bahoni o\'chirishga ishonchingiz komilmi?')) return;
  try {
    await fetch(`/api/bsb/${id}`, { method: 'DELETE' });
    showToast('✅ Baho o\'chirildi');
    fetchAllData();
  } catch (err) {
    showToast('⚠️ Xatolik yuz berdi');
  }
}

// ================= EVENTS & ATTENDANCE =================
function toggleEventWinnersSection(checked) {
  const row = document.getElementById('eventWinnersRow');
  if (row) row.style.display = checked ? 'grid' : 'none';
}

function selectAllEventClasses(check) {
  document.querySelectorAll('.ev-class-cb').forEach(cb => cb.checked = check);
}

async function openEventModalForEdit(eventId) {
  document.getElementById('editEventId').value = eventId || '';
  const partSec = document.getElementById('eventParticipantsSection');
  const directBtn = document.getElementById('btnEventExportDirect');

  // Populate class checkboxes
  const classBox = document.getElementById('eventClassCheckboxes');
  if (classBox) {
    classBox.innerHTML = (state.classes || []).map(c => `
      <label style="display:inline-flex; align-items:center; gap:5px; background:var(--bg); padding:5px 10px; border-radius:6px; font-size:12.5px; cursor:pointer;">
        <input type="checkbox" class="ev-class-cb" value="${escapeHtml(c.legacyCode || c.code)}" id="evClass_${c.id}">
        <span>${escapeHtml(c.legacyCode || c.code)}</span>
      </label>
    `).join('');
  }

  // Populate winners options
  const optHtml = '<option value="">-- Tanlanmagan --</option>' + (state.classes || []).map(c => 
    `<option value="${escapeHtml(c.legacyCode || c.code)}">${escapeHtml(c.legacyCode || c.code)}</option>`
  ).join('');
  ['editEventWinner1', 'editEventWinner2', 'editEventWinner3'].forEach(id => {
    const el = document.getElementById(id);
    if (el) el.innerHTML = optHtml;
  });

  // Populate minister select
  const minSel = document.getElementById('addParticipantMinisterSelect');
  if (minSel) {
    minSel.innerHTML = '<option value="">-- Vazirlardan tanlang --</option>' + (state.cabinet || []).map(m =>
      `<option value="${m.id}">${escapeHtml(m.fullName)} (${escapeHtml(m.roleDisplayName || m.roleName)})</option>`
    ).join('');
  }

  if (eventId) {
    document.getElementById('eventModalTitle').textContent = 'Tadbirni tahrirlash va Davomat';
    if (directBtn) directBtn.style.display = 'inline-block';
    const ev = state.events.find(e => e.id === eventId);
    if (ev) {
      document.getElementById('editEventTitle').value = ev.title;
      document.getElementById('editEventCategory').value = ev.category;
      document.getElementById('editEventDate').value = ev.eventDate;
      document.getElementById('editEventLocation').value = ev.location || '';
      document.getElementById('editEventStatus').value = ev.status;
      document.getElementById('editEventDesc').value = ev.description || '';

      // Check participated classes
      const partClasses = (ev.participatingClasses || '').split(',').map(s => s.trim().toUpperCase());
      document.querySelectorAll('.ev-class-cb').forEach(cb => {
        cb.checked = partClasses.includes(cb.value.toUpperCase());
      });

      // Winners
      const hasWin = !!ev.hasWinners;
      const winCheck = document.getElementById('editEventHasWinners');
      if (winCheck) winCheck.checked = hasWin;
      toggleEventWinnersSection(hasWin);
      if (document.getElementById('editEventWinner1')) document.getElementById('editEventWinner1').value = ev.winnerFirst || '';
      if (document.getElementById('editEventWinner2')) document.getElementById('editEventWinner2').value = ev.winnerSecond || '';
      if (document.getElementById('editEventWinner3')) document.getElementById('editEventWinner3').value = ev.winnerThird || '';
    }
    partSec.style.display = 'block';
    loadEventParticipants(eventId);
  } else {
    document.getElementById('eventModalTitle').textContent = 'Yangi tadbir yaratish';
    if (directBtn) directBtn.style.display = 'none';
    document.getElementById('editEventTitle').value = '';
    document.getElementById('editEventLocation').value = '';
    document.getElementById('editEventDesc').value = '';
    document.getElementById('editEventDate').value = new Date().toISOString().split('T')[0];
    document.querySelectorAll('.ev-class-cb').forEach(cb => cb.checked = false);
    const winCheck = document.getElementById('editEventHasWinners');
    if (winCheck) winCheck.checked = false;
    toggleEventWinnersSection(false);
    if (document.getElementById('editEventWinner1')) document.getElementById('editEventWinner1').value = '';
    if (document.getElementById('editEventWinner2')) document.getElementById('editEventWinner2').value = '';
    if (document.getElementById('editEventWinner3')) document.getElementById('editEventWinner3').value = '';
    partSec.style.display = 'none';
  }
  openModal('eventModal');
}

function exportCurrentEventReport() {
  const eventId = document.getElementById('editEventId').value;
  if (!eventId) return;
  closeModal('eventModal');
  openReportModal('event', eventId);
}

async function loadEventParticipants(eventId) {
  const tbody = document.getElementById('eventParticipantsTableBody');
  if (!tbody) return;

  try {
    const res = await fetch(`/api/events/${eventId}/participants`);
    const list = await res.json();

    if (!list || list.length === 0) {
      tbody.innerHTML = '<tr><td colspan="5" style="text-align:center; color:var(--muted); padding:20px;">Ishtirokchilar / Parlament a\'zolari hali kiritilmagan. Yuqoridagi "🏛 Barcha vazirlarni kiritish" tugmasini bosing.</td></tr>';
      return;
    }

    tbody.innerHTML = list.map(p => {
      const isMin = p.isMinister || p.minister;
      return `
      <tr>
        <td>
          <b>${escapeHtml(p.studentName || p.fullName || '-')}</b>
          ${isMin ? '<span class="tag tag-purple" style="font-size:10px; margin-left:6px;">Parlament</span>' : ''}
        </td>
        <td><span class="tag tag-blue">${escapeHtml(p.classCode || '-')}</span></td>
        <td>
          <select id="epAtt_${p.id}" class="filter-select" style="padding:4px 8px; font-size:12px;" onchange="updateParticipantRow(${eventId}, ${p.id})">
            <option value="QATNASHDI" ${p.attendance === 'QATNASHDI' ? 'selected' : ''}>Qatnashdi</option>
            <option value="KELMADI" ${p.attendance === 'KELMADI' ? 'selected' : ''}>Kelmadi</option>
            <option value="SABABLI" ${p.attendance === 'SABABLI' ? 'selected' : ''}>Sababli</option>
          </select>
        </td>
        <td>
          <input id="epRole_${p.id}" type="text" class="form-control" style="padding:4px 8px; font-size:12px;" value="${escapeHtml(p.roleOrResult || '')}" onblur="updateParticipantRow(${eventId}, ${p.id})" placeholder="Tashkilotchi / Boshlovchi...">
        </td>
        <td>
          <button class="btn small danger" onclick="deleteParticipant(${eventId}, ${p.id})">O'chirish</button>
        </td>
      </tr>
    `;
    }).join('');
  } catch (err) {
    console.error(err);
  }
}

async function updateParticipantRow(eventId, partId) {
  const attEl = document.getElementById(`epAtt_${partId}`);
  const roleEl = document.getElementById(`epRole_${partId}`);
  const attendance = attEl ? attEl.value : 'QATNASHDI';
  const roleOrResult = roleEl ? roleEl.value.trim() : '';
  return updateParticipantAttendance(eventId, partId, attendance, roleOrResult);
}

async function updateParticipantAttendance(eventId, partId, attendance, roleOrResult) {
  try {
    const res = await fetch(`/api/events/${eventId}/participants`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: partId, attendance, roleOrResult })
    });
    if (res.ok) {
      showToast('✅ Davomat yangilandi');
    } else {
      showToast('⚠️ Davomatni yangilashda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function addMinisterParticipant() {
  const eventId = document.getElementById('editEventId').value;
  const ministerId = document.getElementById('addParticipantMinisterSelect').value;
  if (!eventId || !ministerId) {
    showToast('⚠️ Iltimos, vazirni tanlang.');
    return;
  }
  const mem = (state.cabinet || []).find(m => m.id === Number(ministerId));
  if (!mem) return;

  try {
    const res = await fetch(`/api/events/${eventId}/participants`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        studentName: mem.fullName,
        classCode: mem.classCode || 'Parlament',
        attendance: 'QATNASHDI',
        roleOrResult: mem.roleDisplayName || 'Tashkilotchi',
        isMinister: true
      })
    });
    if (res.ok) {
      loadEventParticipants(eventId);
      fetchAllData();
      showToast('✅ Parlament a\'zosi qo\'shildi');
    } else {
      showToast('⚠️ Qo\'shishda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Xatolik');
  }
}

async function addAllMinistersToEvent() {
  const eventId = document.getElementById('editEventId').value;
  if (!eventId) return;
  if (!confirm('Barcha maktab parlamenti va vazirlar davomat ro\'yxatiga kiritilsinmi?')) return;

  try {
    for (const mem of (state.cabinet || [])) {
      await fetch(`/api/events/${eventId}/participants`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          studentName: mem.fullName,
          classCode: mem.classCode || 'Parlament',
          attendance: 'QATNASHDI',
          roleOrResult: mem.roleDisplayName || 'Tashkilotchi',
          isMinister: true
        })
      });
    }
    loadEventParticipants(eventId);
    fetchAllData();
    showToast('✅ Barcha vazirlar davomatga qo\'shildi');
  } catch (err) {
    showToast('⚠️ Xatolik');
  }
}

async function deleteParticipant(eventId, partId) {
  try {
    await fetch(`/api/events/participants/${partId}`, { method: 'DELETE' });
    loadEventParticipants(eventId);
    showToast('O\'chirildi');
  } catch (err) {
    showToast('Xatolik');
  }
}

async function saveEventFromModal() {
  const id = document.getElementById('editEventId').value;
  const title = document.getElementById('editEventTitle').value.trim();
  const category = document.getElementById('editEventCategory').value;
  const date = document.getElementById('editEventDate').value;
  const location = document.getElementById('editEventLocation').value.trim();
  const status = document.getElementById('editEventStatus').value;
  const desc = document.getElementById('editEventDesc').value.trim();

  if (!title) {
    showToast('⚠️ Iltimos, tadbir nomini kiriting.');
    return;
  }

  const participatingClasses = Array.from(document.querySelectorAll('.ev-class-cb:checked'))
    .map(cb => cb.value)
    .join(', ');
  const hasWinners = document.getElementById('editEventHasWinners') ? document.getElementById('editEventHasWinners').checked : false;
  const winnerFirst = document.getElementById('editEventWinner1') ? document.getElementById('editEventWinner1').value : '';
  const winnerSecond = document.getElementById('editEventWinner2') ? document.getElementById('editEventWinner2').value : '';
  const winnerThird = document.getElementById('editEventWinner3') ? document.getElementById('editEventWinner3').value : '';

  const payload = {
    id: id ? Number(id) : null,
    title,
    category,
    eventDate: date,
    location,
    status,
    description: desc,
    participatingClasses,
    hasWinners,
    winnerFirst,
    winnerSecond,
    winnerThird
  };

  try {
    await fetch('/api/events', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    closeModal('eventModal');
    showToast('✅ Tadbir saqlandi!');
    fetchAllData();
  } catch (err) {
    showToast('⚠️ Tadbirni saqlashda xatolik');
  }
}

async function deleteEvent(id) {
  if (!confirm('Tadbirni butunlay o\'chirmoqchimisiz?')) return;
  try {
    await fetch(`/api/events/${id}`, { method: 'DELETE' });
    showToast('✅ Tadbir o\'chirildi');
    fetchAllData();
  } catch (err) {
    showToast('⚠️ Xatolik');
  }
}

// ================= ROLES & PERMISSIONS (RBAC) =================
function renderRoleSelector() {
  const sel = document.getElementById('roleSwitchSelect');
  if (!sel || !state.roles) return;

  sel.innerHTML = state.roles.map(r => `
    <option value="${r.id}" ${state.currentRole && state.currentRole.id === r.id ? 'selected' : ''}>
      ${escapeHtml(r.displayName)}
    </option>
  `).join('');

  updateRolePillBadge();
}

function updateRolePillBadge() {
  const dot = document.querySelector('.role-dot');
  if (!dot || !state.currentRole) return;
  const name = state.currentRole.name || '';
  if (name.includes('PREZIDENT')) {
    dot.style.background = '#ffd700';
    dot.style.boxShadow = '0 0 6px #ffd700';
  } else if (name.includes('ANALITIK') || name.includes('IT')) {
    dot.style.background = '#af52de';
    dot.style.boxShadow = '0 0 6px #af52de';
  } else if (name.includes('VAZIR')) {
    dot.style.background = '#0071e3';
    dot.style.boxShadow = '0 0 6px #0071e3';
  } else if (name.includes('SARDOR')) {
    dot.style.background = '#30d158';
    dot.style.boxShadow = '0 0 6px #30d158';
  } else {
    dot.style.background = '#ff9500';
    dot.style.boxShadow = '0 0 6px #ff9500';
  }
}

async function onRoleSwitchChange(roleId) {
  try {
    const res = await fetch(`/api/roles/current/${roleId}`, { method: 'POST' });
    if (res.ok) {
      state.currentRole = await res.json();
      updateRolePillBadge();
      applyRolePermissions();
      renderRolesMatrix();
      renderSystemUsersTable();
      showToast(`👤 Faol rol almashtirildi: ${state.currentRole.displayName}`);
    }
  } catch (err) {
    showToast('⚠️ Rolni almashtirishda xatolik');
  }
}

function applyRolePermissions() {
  if (!state.currentRole) return;
  const r = state.currentRole;

  // 1. Students & Classes edit
  const btnAddStudent = document.querySelector('button[onclick*="openStudentModalForEdit"]');
  if (btnAddStudent) {
    btnAddStudent.style.display = r.permStudentsEdit ? 'inline-flex' : 'none';
  }
  const btnAddClass = document.querySelector('button[onclick*="openClassModal"]');
  if (btnAddClass) {
    btnAddClass.style.display = r.permStudentsEdit ? 'inline-flex' : 'none';
  }

  // 2. Grades edit
  const btnAddBsb = document.querySelector('button[onclick*="openBsbModal"]');
  if (btnAddBsb) {
    btnAddBsb.style.display = r.permGradesEdit ? 'inline-flex' : 'none';
  }

  // 3. Certificates edit
  const btnAddCert = document.querySelector('button[onclick*="openCertModal"]');
  if (btnAddCert) {
    btnAddCert.style.display = r.permCertsEdit ? 'inline-flex' : 'none';
  }

  // 4. Events edit
  const btnAddEvent = document.querySelector('button[onclick*="openEventModalForEdit"]');
  if (btnAddEvent) {
    btnAddEvent.style.display = r.permEventsEdit ? 'inline-flex' : 'none';
  }

  // 5. Reports download
  const btnReport = document.getElementById('btnOpenReportModal');
  if (btnReport) {
    btnReport.disabled = !r.permReportsDownload;
    btnReport.title = r.permReportsDownload ? 'Hisobot yuklab olish' : 'Hisobot olish huquqi yo\'q';
  }

  // 6. Roles & Council management
  const btnAddCouncil = document.getElementById('btnAddCouncilUser');
  if (btnAddCouncil) {
    btnAddCouncil.style.display = r.permRolesManage ? 'inline-flex' : 'none';
  }
}

function renderRolesMatrix() {
  const tbody = document.getElementById('rolesMatrixTableBody');
  if (!tbody || !state.roles) return;

  const canManage = state.currentRole && state.currentRole.permRolesManage;

  tbody.innerHTML = state.roles.map(r => `
    <tr>
      <td>
        <div style="display:flex; flex-direction:column; gap:2px;">
          <b>${escapeHtml(r.displayName)}</b>
          <span style="font-size:11.5px; color:var(--muted);">${escapeHtml(r.description || '')}</span>
        </div>
      </td>
      <td>
        <span class="perm-scope-badge ${r.classScope === 'CLASS_ONLY' ? 'scope-class' : 'scope-all'}">
          ${r.classScope === 'CLASS_ONLY' ? 'Sinf doirasida' : 'Butun maktab'}
        </span>
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="O'quvchilarni tahrirlash" ${r.permStudentsEdit ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permStudentsEdit', this.checked)">
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="Baholash (CHSB) kiritish" ${r.permGradesEdit ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permGradesEdit', this.checked)">
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="Sertifikatlar boshqaruvi" ${r.permCertsEdit ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permCertsEdit', this.checked)">
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="Tadbirlar va Davomat" ${r.permEventsEdit ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permEventsEdit', this.checked)">
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="Hisobotlarni yuklab olish" ${r.permReportsDownload ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permReportsDownload', this.checked)">
      </td>
      <td class="perm-cell">
        <input type="checkbox" class="perm-checkbox" title="Rollar sozlamasi" ${r.permRolesManage ? 'checked' : ''} ${!canManage ? 'disabled' : ''} onchange="toggleRolePerm(${r.id}, 'permRolesManage', this.checked)">
      </td>
      <td>
        ${canManage ? `<button class="btn small" onclick="openRoleEditModal(${r.id})">Tahrirlash</button>` : '<span style="color:var(--muted); font-size:12px;">Cheklangan</span>'}
      </td>
    </tr>
  `).join('');
}

async function toggleRolePerm(roleId, permKey, isChecked) {
  const role = state.roles.find(r => r.id === roleId);
  if (!role) return;

  role[permKey] = isChecked;

  try {
    const res = await fetch(`/api/roles/${roleId}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(role)
    });
    if (res.ok) {
      showToast(`✅ "${role.displayName}" uchun ruxsat yangilandi!`);
      if (state.currentRole && state.currentRole.id === roleId) {
        state.currentRole = role;
        applyRolePermissions();
      }
    } else {
      showToast('⚠️ Ruxsatni saqlashda xatolik');
      role[permKey] = !isChecked;
      renderRolesMatrix();
    }
  } catch (err) {
    showToast('⚠️ Server bilan bog\'lanishda xatolik');
    role[permKey] = !isChecked;
    renderRolesMatrix();
  }
}

function openRoleEditModal(roleId) {
  const role = state.roles.find(r => r.id === roleId);
  if (!role) return;

  document.getElementById('editRoleId').value = role.id;
  document.getElementById('editRoleDisplayName').value = role.displayName || '';
  document.getElementById('editRoleDescription').value = role.description || '';
  document.getElementById('editRoleClassScope').value = role.classScope || 'ALL';

  openModal('roleEditModal');
}

async function saveRoleDetailsFromModal() {
  const id = document.getElementById('editRoleId').value;
  const role = state.roles.find(r => r.id === Number(id));
  if (!role) return;

  role.displayName = document.getElementById('editRoleDisplayName').value.trim();
  role.description = document.getElementById('editRoleDescription').value.trim();
  role.classScope = document.getElementById('editRoleClassScope').value;

  try {
    const res = await fetch(`/api/roles/${id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(role)
    });
    if (res.ok) {
      closeModal('roleEditModal');
      showToast('✅ Lavozim ma\'lumotlari saqlandi');
      fetchAllData();
    } else {
      showToast('⚠️ Saqlashda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Xatolik');
  }
}

// ================= SYSTEM USERS MANAGEMENT =================
function getRoleTagClass(roleName) {
  if (!roleName) return 'tag-blue';
  if (roleName.includes('ANALITIK')) return 'tag-analitik';
  if (roleName.includes('VAZIR')) return 'tag-vazir';
  if (roleName.includes('SARDOR')) return 'tag-sardor';
  return 'tag-ustoz';
}

function renderSystemUsersTable() {
  const tbody = document.getElementById('systemUsersTableBody');
  if (!tbody || !state.systemUsers) return;

  const canManage = state.currentRole && state.currentRole.permRolesManage;

  if (state.systemUsers.length === 0) {
    tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:24px; color:var(--muted);">A\'zolar mavjud emas.</td></tr>';
    return;
  }

  tbody.innerHTML = state.systemUsers.map(u => `
    <tr>
      <td><b>#${u.id}</b></td>
      <td><b>${escapeHtml(u.fullName)}</b></td>
      <td><code>${escapeHtml(u.username)}</code></td>
      <td>
        <span class="tag ${getRoleTagClass(u.roleName)}">${escapeHtml(u.roleDisplayName || u.roleName)}</span>
      </td>
      <td>${u.classCode ? `<b>${escapeHtml(u.classCode)}</b>` : '<span style="color:var(--muted);">Butun maktab</span>'}</td>
      <td>${u.phone ? `<a href="tel:${escapeHtml(u.phone)}" style="color:var(--text); text-decoration:none;"><b>${escapeHtml(u.phone)}</b></a>` : '<span style="color:var(--muted);">-</span>'}</td>
      <td>${escapeHtml(u.telegramContact || '-')}</td>
      <td><span class="tag ${u.active ? 'tag-green' : 'tag-red'}">${u.active ? 'Faol' : 'Nofaol'}</span></td>
      <td>
        ${canManage ? `
          <div style="display:flex; gap:6px;">
            <button class="btn small" onclick="openUserModalForEdit(${u.id})">Tahrirlash</button>
            <button class="btn small danger" onclick="deleteSystemUser(${u.id})">O'chirish</button>
          </div>
        ` : '<span style="color:var(--muted); font-size:12px;">Cheklangan</span>'}
      </td>
    </tr>
  `).join('');
}

function openUserModalForEdit(userId) {
  const title = document.getElementById('userModalTitle');
  const roleSel = document.getElementById('editUserRoleId');
  const classSel = document.getElementById('editUserClassCode');

  // Populate roles dropdown
  roleSel.innerHTML = state.roles.map(r => `
    <option value="${r.id}">${escapeHtml(r.displayName)}</option>
  `).join('');

  // Populate classes dropdown
  classSel.innerHTML = '<option value="">Biriktirilmagan (Butun maktab)</option>' +
    state.classes.map(c => `<option value="${c.code}">${c.code} (${c.legacyCode})</option>`).join('');

  if (userId) {
    const user = state.systemUsers.find(u => u.id === userId);
    if (!user) return;
    title.textContent = "Kengash a'zosini tahrirlash";
    document.getElementById('editUserId').value = user.id;
    document.getElementById('editUserFullName').value = user.fullName || '';
    document.getElementById('editUserUsername').value = user.username || '';
    document.getElementById('editUserRoleId').value = user.roleId || '';
    document.getElementById('editUserClassCode').value = user.classCode || '';
    document.getElementById('editUserPhone').value = user.phone || '';
    document.getElementById('editUserTelegram').value = user.telegramContact || '';
    onUserRoleSelectChange(user.roleId);
  } else {
    title.textContent = "Yangi a'zo biriktirish";
    document.getElementById('editUserId').value = '';
    document.getElementById('editUserFullName').value = '';
    document.getElementById('editUserUsername').value = '';
    document.getElementById('editUserPhone').value = '';
    document.getElementById('editUserTelegram').value = '';
    if (state.roles.length) {
      document.getElementById('editUserRoleId').value = state.roles[0].id;
      onUserRoleSelectChange(state.roles[0].id);
    }
  }

  openModal('userModal');
}

function onUserRoleSelectChange(roleId) {
  const role = state.roles.find(r => r.id === Number(roleId));
  const classGroup = document.getElementById('userClassGroup');
  if (!role || !classGroup) return;

  if (role.name === 'SARDOR' || role.classScope === 'CLASS_ONLY') {
    classGroup.style.display = 'block';
  } else {
    classGroup.style.display = 'block';
  }
}

async function saveUserFromModal() {
  const id = document.getElementById('editUserId').value;
  const fullName = document.getElementById('editUserFullName').value.trim();
  const username = document.getElementById('editUserUsername').value.trim();
  const roleId = Number(document.getElementById('editUserRoleId').value);
  const classCode = document.getElementById('editUserClassCode').value;
  const phone = document.getElementById('editUserPhone') ? document.getElementById('editUserPhone').value.trim() : null;
  const telegram = document.getElementById('editUserTelegram').value.trim();

  if (!fullName || !username) {
    showToast('⚠️ Iltimos, ism va username maydonlarini to\'ldiring');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    fullName: fullName,
    username: username,
    roleId: roleId,
    classCode: classCode || null,
    phone: phone || null,
    telegramContact: telegram || null,
    active: true
  };

  try {
    const res = await fetch('/api/roles/users', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    if (res.ok) {
      closeModal('userModal');
      showToast('✅ A\'zo muvaffaqiyatli saqlandi');
      fetchAllData();
    } else {
      showToast('⚠️ Saqlashda xatolik yuz berdi');
    }
  } catch (err) {
    showToast('⚠️ Xatolik yuz berdi');
  }
}

async function deleteSystemUser(id) {
  if (!confirm('Haqiqatan ham ushbu a\'zoni o\'chirmoqchimisiz?')) return;
  try {
    const res = await fetch(`/api/roles/users/${id}`, { method: 'DELETE' });
    if (res.ok) {
      showToast('✅ A\'zo o\'chirildi');
      fetchAllData();
    } else {
      showToast('⚠️ O\'chirishda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Xatolik');
  }
}

// ================= CABINET & MINISTRIES =================
function getCabinetBadgeClass(roleName) {
  if (roleName === 'PREZIDENT') return 'badge-gold';
  if (roleName === 'BOSH_VAZIR') return 'badge-purple';
  if (roleName === 'VAZIR_IT') return 'badge-purple';
  if (roleName === 'VAZIR_EKOLOGIYA') return 'badge-green';
  if (roleName === 'VAZIR_SPORT') return 'badge-orange';
  return '';
}

function getMinistryCatalogCategory(roleName) {
  if (roleName === 'VAZIR_TALIM') return 'CHSB';
  if (roleName === 'VAZIR_IT' || roleName === 'ANALITIK') return 'SERTIFIKAT';
  if (roleName === 'VAZIR_SPORT') return 'SPORT';
  if (roleName === 'VAZIR_INNOVATSIYA') return 'ZAKOVAT';
  if (roleName === 'VAZIR_ICHKI_TASHQI' || roleName === 'VAZIR_EKOLOGIYA' || roleName === 'VAZIR_QIZLAR') return 'TADBIR';
  if (roleName === 'PREZIDENT' || roleName === 'BOSH_VAZIR' || roleName === 'MASLAXATCHI_STRATEGIYA') return 'VAZIRLIK';
  return 'ALL';
}

function renderCabinetGrid() {
  const grid = document.getElementById('cabinetCardsGrid');
  if (!grid || !state.cabinet) return;

  if (state.cabinet.length === 0) {
    grid.innerHTML = '<div style="grid-column:1/-1; text-align:center; padding:30px; color:var(--muted);">Prezidentlik tarkibi bo\'sh. Yuqoridagi tugma orqali vazir qo\'shing.</div>';
    return;
  }

  grid.innerHTML = state.cabinet.map(mem => {
    const badgeClass = getCabinetBadgeClass(mem.roleName);
    const cat = getMinistryCatalogCategory(mem.roleName);
    const tgLink = mem.telegramContact && mem.telegramContact.startsWith('@') 
      ? `https://t.me/${mem.telegramContact.substring(1)}` 
      : null;
    const isActive = mem.active !== false;

    return `
      <div class="cabinet-card">
        <div>
          <div class="cabinet-card-head">
            <span class="minister-title-badge ${badgeClass}">${escapeHtml(mem.roleDisplayName || mem.roleName)}</span>
            <span class="tag ${isActive ? 'tag-green' : 'tag-red'}" style="font-size:11px;">${isActive ? 'Faol' : 'Nofaol'}</span>
          </div>

          <h3 class="minister-name">${escapeHtml(mem.fullName)}</h3>
          <div style="font-size:12.5px; font-weight:600; color:var(--text); margin-bottom:4px;">
            ${escapeHtml(mem.ministryTitle || '')}
          </div>
          <p class="minister-role-desc">${escapeHtml(mem.responsibilities || '')}</p>

          <div class="minister-contacts">
            <div class="minister-contact-item">
              <b>Telefon:</b>
              <a href="tel:${escapeHtml(mem.phone || '')}">${escapeHtml(mem.phone || '-')}</a>
            </div>
            <div class="minister-contact-item">
              <b>Telegram:</b>
              ${tgLink ? `<a href="${tgLink}" target="_blank">${escapeHtml(mem.telegramContact)}</a>` : `<span>${escapeHtml(mem.telegramContact || '-')}</span>`}
            </div>
            <div class="minister-contact-item">
              <b>Biriktirilgan sinf:</b>
              <span>${mem.classCode ? `<b>${escapeHtml(mem.classCode)}</b>` : 'Butun maktab'}</span>
            </div>
          </div>
        </div>

        <div class="minister-actions">
          <button class="btn small primary" style="flex:1; min-width:140px;" onclick="openMinistryReports('${cat}')">
            Tahliliy hisobotlar
          </button>
          <button class="btn small" onclick="openEditCabinetModal(${mem.id})">✏️ Tahrir</button>
          ${mem.id !== 1 ? `<button class="btn small danger" title="O'chirish" onclick="deleteCabinetMember(${mem.id})">🗑 O'chirish</button>` : ''}
          ${tgLink ? `<a class="btn small" href="${tgLink}" target="_blank" style="text-decoration:none;">Bog'lanish</a>` : ''}
        </div>
      </div>
    `;
  }).join('');
}

function openMinistryReports(category) {
  // Switch to catalog tab
  const catBtn = document.querySelector('.tb-pills button[data-tab="catalog"]');
  if (catBtn) catBtn.click();
  setCatalogFilter(category);
}

// Removed legacy 21-card spotlight catalog in favor of 1-screen Live Report Studio (v2.3.0)

// ================= CLEAN 1-SCREEN LIVE REPORT STUDIO =================
let reportStudioState = {
  tab: 'zakovat',
  zakovatLeague: 'ALL',
  eventId: '',
  classFilter: ''
};

function selectReportStudioTab(tab) {
  reportStudioState.tab = tab;
  const searchEl = document.getElementById('rsSearchInput');
  if (searchEl) searchEl.value = '';
  document.querySelectorAll('#reportStudioTabs .rs-tab').forEach(b => {
    b.classList.toggle('active', b.dataset.rtype === tab);
  });
  renderReportStudioSubFilters();
  renderReportStudio();
}

function renderReportCatalog() {
  renderReportStudioSubFilters();
  renderReportStudio();
}

function renderReportStudioSubFilters() {
  const box = document.getElementById('rsSubFilters');
  if (!box) return;
  const tab = reportStudioState.tab;

  if (tab === 'zakovat') {
    box.innerHTML = `
      <select class="filter-select" onchange="reportStudioState.zakovatLeague=this.value; renderReportStudio();">
        <option value="ALL" ${reportStudioState.zakovatLeague === 'ALL' ? 'selected' : ''}>Barcha ligalar (Katta + Kichik)</option>
        <option value="KATTA" ${reportStudioState.zakovatLeague === 'KATTA' ? 'selected' : ''}>Katta liga (8–11 sinflar)</option>
        <option value="KICHIK" ${reportStudioState.zakovatLeague === 'KICHIK' ? 'selected' : ''}>Kichik liga (5–7 sinflar)</option>
      </select>
    `;
  } else if (tab === 'events') {
    const evOpts = (state.events || []).map(ev =>
      `<option value="${ev.id}" ${String(reportStudioState.eventId) === String(ev.id) ? 'selected' : ''}>${escapeHtml(ev.eventDate || '')} — ${escapeHtml(ev.title || '')}</option>`
    ).join('');
    box.innerHTML = `
      <select class="filter-select" style="max-width:340px;" onchange="reportStudioState.eventId=this.value; renderReportStudio();">
        <option value="">Barcha tadbirlar (${(state.events || []).length} ta)</option>
        ${evOpts}
      </select>
    `;
  } else if (tab === 'certs' || tab === 'chsb') {
    const clsOpts = (state.classes || []).map(c =>
      `<option value="${escapeAttr(c.code)}" ${reportStudioState.classFilter === c.code ? 'selected' : ''}>${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`
    ).join('');
    box.innerHTML = `
      <select class="filter-select" onchange="reportStudioState.classFilter=this.value; renderReportStudio();">
        <option value="">Barcha sinflar</option>
        ${clsOpts}
      </select>
    `;
  } else {
    box.innerHTML = `<span style="font-size:13px; color:var(--muted); font-weight:600;">Tayyor rasmiy hisobot jadvali</span>`;
  }
}

function getLiveStudioReportModel() {
  const tab = reportStudioState.tab;
  const q = (document.getElementById('rsSearchInput')?.value || '').toLowerCase().trim();
  const matchQ = (arr) => !q || arr.join(' ').toLowerCase().includes(q);

  if (tab === 'zakovat') {
    const teams = (state.zakovatTeams || []).filter(t => {
      const cls = (t.classCode || '').trim();
      const name = (t.teamName || '').toLowerCase();
      const isKichik = name.includes('kichik') || cls.startsWith('5-') || cls.startsWith('6-') || cls.startsWith('7-');
      if (reportStudioState.zakovatLeague === 'KICHIK') return isKichik;
      if (reportStudioState.zakovatLeague === 'KATTA') return !isKichik;
      return true;
    });
    const rows = teams.map((t, i) => [
      String(t.rankPosition || (i + 1)),
      t.teamName || '-',
      t.classCode || '-',
      t.captainName || '-',
      String(t.roundsPlayed || 0),
      String(t.score || 0)
    ]).filter(matchQ);
    const title = reportStudioState.zakovatLeague === 'KICHIK'
      ? 'Zakovat Kichik Ligasi (5–7 sinflar)'
      : (reportStudioState.zakovatLeague === 'KATTA' ? 'Zakovat Katta Ligasi (8–11 sinflar)' : 'Zakovat Ligalari — Umumiy Jadval');
    const code = reportStudioState.zakovatLeague === 'KICHIK' ? 'ZAK-01' : (reportStudioState.zakovatLeague === 'KATTA' ? 'ZAK-02' : 'ZAK-00');
    return {
      title, code,
      kpis: [
        { label: 'Jamoalar', value: `${rows.length} ta` },
        { label: 'Peshqadam', value: rows[0] ? `${rows[0][1]} (${rows[0][5]} ball)` : '-' }
      ],
      headers: ["O'rin", 'Jamoa nomi', 'Sinf', 'Sardor / Tarkib', 'Turlar', 'Ochko'],
      rows
    };
  }

  if (tab === 'events') {
    let evs = state.events || [];
    if (reportStudioState.eventId) {
      evs = evs.filter(e => String(e.id) === String(reportStudioState.eventId));
    }
    const rows = evs.map((e, i) => [
      String(i + 1),
      e.eventDate || '-',
      e.title || '-',
      e.category || '-',
      e.location || '-',
      e.hasWinners && e.winnerFirst ? `1: ${e.winnerFirst}${e.winnerSecond ? ' | 2: ' + e.winnerSecond : ''}` : '-',
      e.status || '-'
    ]).filter(matchQ);
    return {
      title: reportStudioState.eventId && evs[0] ? `Tadbir hisoboti: ${evs[0].title}` : "Maktab tadbirlari to'liq reyestri",
      code: 'EV-01',
      eventId: reportStudioState.eventId || null,
      kpis: [
        { label: 'Tadbirlar', value: `${rows.length} ta` },
        { label: "O'tkazilgan", value: `${evs.filter(e => e.status === 'OTKAZILGAN').length} ta` }
      ],
      headers: ['№', 'Sana', 'Tadbir nomi', "Yo'nalish", 'Joy', "G'oliblar", 'Holat'],
      rows
    };
  }

  if (tab === 'sport') {
    const sportEvs = (state.events || []).filter(e =>
      (e.category || '').toLowerCase().includes('sport') ||
      (e.title || '').toLowerCase().match(/futbol|kubok|shaxmat|voleybol|sport|taekvondo|quvnoq|chempionat/)
    );
    const rows = sportEvs.map((e, i) => [
      String(i + 1),
      e.eventDate || '-',
      e.title || '-',
      e.location || '-',
      e.winnerFirst || '-',
      e.winnerSecond || '-',
      e.winnerThird || '-',
      e.status || '-'
    ]).filter(matchQ);
    return {
      title: 'Sport musobaqalari va Chempionatlar hisoboti',
      code: 'SPORT-01',
      kpis: [
        { label: 'Musobaqalar', value: `${rows.length} ta` },
        { label: 'Chempion', value: rows[0] && rows[0][4] !== '-' ? rows[0][4] : '-' }
      ],
      headers: ['№', 'Sana', 'Turnir / Musobaqa', 'Joy', "1-o'rin", "2-o'rin", "3-o'rin", 'Holat'],
      rows
    };
  }

  if (tab === 'certs') {
    const certs = (state.certificates || []).filter(c => {
      if (getCertStatus(c) !== 'TASDIQLANGAN') return false;
      if (reportStudioState.classFilter && c.classCode !== reportStudioState.classFilter) return false;
      return true;
    });
    const rows = certs.map((c, i) => [
      String(i + 1),
      c.studentName || '-',
      c.classCode || '-',
      c.category || '-',
      c.title || '-',
      c.score || '-',
      c.issuer || '-',
      c.issueDate || '-'
    ]).filter(matchQ);
    return {
      title: "Tasdiqlangan sertifikatlar reyestri",
      code: 'CERT-01',
      kpis: [
        { label: 'Tasdiqlangan sertifikatlar', value: `${rows.length} ta` },
        { label: 'IELTS / CEFR / SAT', value: `${certs.filter(c => ['IELTS', 'CEFR', 'SAT'].includes((c.category || '').toUpperCase())).length} ta` }
      ],
      headers: ['№', "O'quvchi", 'Sinf', "Yo'nalish", 'Sertifikat', 'Ball', 'Tashkilot', 'Sana'],
      rows
    };
  }

  if (tab === 'chsb') {
    const bsbs = (state.bsbList || []).filter(b =>
      !reportStudioState.classFilter || b.classCode === reportStudioState.classFilter
    );
    const rows = bsbs.map((b, i) => [
      String(i + 1),
      b.studentName || '-',
      b.classCode || '-',
      b.subject || '-',
      `${b.quarter}-chorak`,
      `${b.chsbScore} / 40`,
      `${b.finalScore || b.totalScore} / 100`
    ]).filter(matchQ);
    const avgFin = bsbs.length ? (bsbs.reduce((s, b) => s + Number(b.finalScore || b.totalScore || 0), 0) / bsbs.length).toFixed(1) : '0.0';
    return {
      title: 'CHSB va Yakuniy baholar hisoboti',
      code: 'CHSB-01',
      kpis: [
        { label: 'Baholar soni', value: `${rows.length} ta` },
        { label: "O'rtacha yakuniy", value: `${avgFin} / 100` }
      ],
      headers: ['№', "O'quvchi", 'Sinf', 'Fan', 'Chorak', 'CHSB (40)', 'Yakuniy (100)'],
      rows
    };
  }

  if (tab === 'cabinet') {
    const cab = state.cabinet || [];
    const rows = cab.map((u, i) => [
      String(i + 1),
      u.ministryTitle || u.roleDisplayName || '-',
      u.fullName || '-',
      u.classCode || 'Maktab',
      u.phone || '-',
      u.telegramContact || '-',
      u.active ? 'Faol' : 'Nofaol'
    ]).filter(matchQ);
    return {
      title: 'Maktab Parlamenti va Vazirlar Mahkamasi hisoboti',
      code: 'CAB-01',
      kpis: [
        { label: "A'zolar soni", value: `${rows.length} nafar` }
      ],
      headers: ['№', 'Vazirlik / Lavozim', 'F.I.SH.', 'Sinf', 'Telefon', 'Telegram', 'Holat'],
      rows
    };
  }

  // fullsite summary
  const rows = [
    ['1', 'Sinflar soni', `${(state.classes || []).length} ta sinf (5–11 sinflar)`],
    ['2', "O'quvchilar bazasi", `${(state.students || []).length} nafar`],
    ['3', 'Tasdiqlangan sertifikatlar', `${(state.certificates || []).filter(c => getCertStatus(c) === 'TASDIQLANGAN').length} ta`],
    ['4', 'Tadbirlar (sergelitim.uz)', `${(state.events || []).length} ta tadbir`],
    ['5', 'Zakovat jamoalari (FULL)', `${(state.zakovatTeams || []).length} ta jamoa (Katta + Kichik liga)`],
    ['6', 'Maktab Parlamenti va Vazirlar', `${(state.cabinet || []).length} nafar`]
  ].filter(matchQ);
  return {
    title: "Sergeli TIM (sergelitim.uz) — Barcha sahifalar bo'yicha to'liq hisobot",
    code: 'FULLSITE',
    kpis: [
      { label: 'Tadbirlar', value: `${(state.events || []).length} ta` },
      { label: 'Zakovat jamoalari', value: `${(state.zakovatTeams || []).length} ta` },
      { label: 'Sinflar', value: `${(state.classes || []).length} ta` }
    ],
    headers: ['№', "Bo'lim", "Joriy ko'rsatkich"],
    rows
  };
}

function renderReportStudio() {
  const thead = document.getElementById('rsTableHead');
  const tbody = document.getElementById('rsTableBody');
  const kpiStrip = document.getElementById('rsKpiStrip');
  if (!thead || !tbody) return;

  const model = getLiveStudioReportModel();
  if (kpiStrip) {
    kpiStrip.innerHTML = model.kpis.map(k =>
      `<div class="rs-kpi-pill"><span>${escapeHtml(k.label)}:</span> <b>${escapeHtml(k.value)}</b></div>`
    ).join('');
  }
  thead.innerHTML = `<tr>${model.headers.map(h => `<th>${escapeHtml(h)}</th>`).join('')}</tr>`;
  if (model.rows.length === 0) {
    tbody.innerHTML = `<tr><td colspan="${model.headers.length}" style="text-align:center; padding:32px; color:var(--muted);">Ushbu bo'lim bo'yicha ma'lumot topilmadi.</td></tr>`;
  } else {
    tbody.innerHTML = model.rows.map(r =>
      `<tr>${r.map((cell, idx) => {
        const s = String(cell ?? '');
        const isShortCode = idx === 0 || /^(\d{4}-\d{2}-\d{2}|\d{1,2}-\d{2}-[A-Z]|\d{1,2}-[A-Z]|\+998[\d\s\-]+|\d+(\.\d+)?\s*\/\s*\d+)$/i.test(s.trim());
        const cls = idx === 0 ? 'mono-num nowrap-cell' : (isShortCode ? 'nowrap-cell' : '');
        const style = idx === 0 ? ' style="font-weight:700;"' : '';
        return `<td${cls ? ` class="${cls}"` : ''}${style}>${escapeHtml(cell)}</td>`;
      }).join('')}</tr>`
    ).join('');
  }
}

function printLiveReportStudio() {
  const model = getLiveStudioReportModel();
  const win = window.open('', '_blank', 'width=1100,height=780');
  if (!win) {
    showToast("⚠️ Brauzer yangi oynani blokladi — ruxsat bering yoki PDF tugmasini bosing.");
    return;
  }
  const nowStr = new Date().toLocaleString('uz-UZ');
  const kpiLine = model.kpis.map(k => `<span class="kp"><b>${escapeHtml(k.label)}:</b> ${escapeHtml(k.value)}</span>`).join('');
  const ths = model.headers.map(h => `<th>${escapeHtml(h)}</th>`).join('');
  const trs = model.rows.map(r => `<tr>${r.map(c => `<td>${escapeHtml(c)}</td>`).join('')}</tr>`).join('');
  win.document.write(`<!DOCTYPE html><html lang="uz"><head><meta charset="UTF-8"><title>${escapeHtml(model.title)}</title>
  <style>
    @page { size: A4 landscape; margin: 14mm; }
    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; color: #0f172a; background: #fff; margin: 0; padding: 18px; }
    .hdr { text-align: center; border-bottom: 2px solid #0f294a; padding-bottom: 10px; margin-bottom: 14px; }
    .hdr .org { font-size: 11px; font-weight: 700; color: #475569; letter-spacing: 0.4px; }
    .hdr h1 { font-size: 18px; margin: 6px 0 4px; color: #0f294a; }
    .hdr .dt { font-size: 11px; color: #64748b; }
    .kpis { display: flex; gap: 14px; flex-wrap: wrap; margin-bottom: 14px; }
    .kp { font-size: 12px; background: #f1f5f9; border: 1px solid #cbd5e1; padding: 5px 11px; border-radius: 6px; }
    table { width: 100%; border-collapse: collapse; font-size: 12px; }
    th { background: #0f294a; color: #fff; text-align: left; padding: 8px 10px; border: 1px solid #0f294a; }
    td { padding: 7px 10px; border: 1px solid #cbd5e1; color: #1e293b; }
    tr:nth-child(even) td { background: #f8fafc; }
    .sign { margin-top: 24px; display: flex; justify-content: space-between; font-size: 12px; color: #334155; }
  </style></head><body>
    <div class="hdr">
      <div class="org">SERGELI TUMAN IXTISOSLASHTIRILGAN MAKTABI (SERGELI TIM)</div>
      <h1>${escapeHtml(model.title)}</h1>
      <div class="dt">Shakllantirildi: ${escapeHtml(nowStr)}</div>
    </div>
    <div class="kpis">${kpiLine}</div>
    <table><thead><tr>${ths}</tr></thead><tbody>${trs}</tbody></table>
    <div class="sign"><span>Maktab direktori: _______________________</span><span>Bosh tahlilchi (J. To'xtayev): _______________________</span></div>
    <script>window.onload = () => { setTimeout(() => window.print(), 250); };<\/script>
  </body></html>`);
  win.document.close();
}

function downloadLiveStudioReport(fmt) {
  const model = getLiveStudioReportModel();
  if (fmt === 'png') {
    const a = document.createElement('a');
    a.href = '/uploads/00_Sergeli_TIM_Poster_Oct_Dec_2026.png';
    a.download = 'Sergeli_TIM_Infografika_Poster_2026.png';
    document.body.appendChild(a);
    a.click();
    a.remove();
    showToast('✅ PNG Infografika posteri yuklab olindi!');
    return;
  }
  if (model.code === 'FULLSITE') {
    const a = document.createElement('a');
    a.href = `/uploads/Sergeli_TIM_Full_Site_Report_2026.${fmt}`;
    a.download = `Sergeli_TIM_Full_Report_Oct_Dec_2026.${fmt}`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    showToast(`✅ To'liq hisobot (${fmt.toUpperCase()}) yuklab olindi!`);
    return;
  }
  if (model.eventId) {
    downloadSelectedEventById(model.eventId, fmt);
    return;
  }
  const extraOpts = {};
  if ((reportStudioState.tab === 'certs' || reportStudioState.tab === 'chsb') && reportStudioState.classFilter) {
    extraOpts.scope = 'class';
    extraOpts.targetId = reportStudioState.classFilter;
    extraOpts.title = `${model.title} — ${reportStudioState.classFilter}`;
  } else {
    extraOpts.title = model.title;
  }
  downloadCatalogReport(model.code, fmt, extraOpts);
}

async function downloadSelectedEventById(evId, fmt) {
  const ev = (state.events || []).find(e => String(e.id) === String(evId));
  const title = ev ? ev.title : 'Tadbir hisoboti';
  showToast(`Yuklab olinmoqda: ${title} (${fmt.toUpperCase()})...`);
  try {
    const res = await fetch('/api/reports/download', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        reportCode: 'EV-01',
        reportTitle: title,
        scope: 'event',
        targetId: String(evId),
        format: fmt,
        incEvents: true,
        incOfficialHeader: true,
        incStarastaInfo: true
      })
    });
    if (!res.ok) throw new Error('Failed');
    const blob = await res.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `Tadbir_${evId}.${fmt}`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.URL.revokeObjectURL(url);
    showToast(`✅ Yuklab olindi: Tadbir_${evId}.${fmt}`);
  } catch (err) {
    showToast('⚠️ Yuklab olishda xatolik');
  }
}

function filterReportCatalog() {
  const input = document.getElementById('catalogSearchInput');
  state.catalogSearch = input ? input.value : '';
  renderReportCatalog();
}

function setCatalogFilter(cat) {
  const map = { ZAKOVAT: 'zakovat', TADBIRLAR: 'events', SPORT: 'sport', SERTIFIKATLAR: 'certs', CHSB: 'chsb', PARLAMENT: 'cabinet', KABINET: 'cabinet' };
  selectReportStudioTab(map[(cat || '').toUpperCase()] || 'zakovat');
}

async function downloadCatalogReport(code, fmt, extraOpts = {}) {
  const rep = (state.reportCatalog || []).find(r => r.code === code);
  const upperCode = (code || '').toUpperCase();
  const title = extraOpts.title || (rep ? rep.title : 'hisobot');
  const cat = rep ? (rep.category || '').toUpperCase() : '';
  showToast(`Yuklab olinmoqda: ${code} (${fmt.toUpperCase()})...`);

  // Tailor flags strictly based on code prefix and category so tables NEVER mix up even before catalog loads
  let incStudents = false;
  let incCerts = false;
  let incBsb = false;
  let incChsb = false;
  let incEvents = false;

  if (upperCode.startsWith('CHSB') || cat === 'CHSB') {
    incBsb = true;
    incChsb = true;
  } else if (upperCode.startsWith('CERT') || cat === 'SERTIFIKAT') {
    incCerts = true;
  } else if (upperCode.startsWith('EV') || upperCode.startsWith('SPORT') || upperCode.startsWith('ZAK')
      || cat === 'TADBIR' || cat === 'SPORT' || cat === 'ZAKOVAT' || (rep && rep.targetScope === 'event')) {
    incEvents = true;
  } else if (upperCode.startsWith('CAB') || upperCode.startsWith('VAZ') || cat === 'VAZIRLIK') {
    // Cabinet specialized export handled by CAB/VAZ code prefix
  } else {
    incStudents = true;
  }

  try {
    const res = await fetch('/api/reports/download', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        reportCode: code,
        reportTitle: title,
        format: fmt,
        scope: extraOpts.scope || (rep ? rep.targetScope : 'school'),
        targetId: extraOpts.targetId || '',
        incStudentList: incStudents,
        incCertificates: incCerts,
        incBsb: incBsb,
        incChsb: incChsb,
        incEvents: incEvents,
        incOfficialHeader: true,
        incStarastaInfo: true
      })
    });
    if (!res.ok) throw new Error('Eksport xatosi');

    const blob = await res.blob();
    const disposition = res.headers.get('Content-Disposition') || '';
    let filename = `${code}_${title.replace(/[^a-zA-Z0-9_\u0400-\u04FF]/g, '_')}.${fmt}`;
    const match = disposition.match(/filename="?([^";]+)"?/);
    if (match && match[1]) filename = match[1];

    const url = window.URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    window.URL.revokeObjectURL(url);
    showToast(`✅ ${code} muvaffaqiyatli yuklab olindi!`);
  } catch (err) {
    showToast('⚠️ Hisobotni yuklab olishda xatolik yuz berdi');
  }
}

async function openReportPreview(code) {
  try {
    const res = await fetch(`/api/reports/preview/${code}`);
    if (!res.ok) throw new Error();
    const data = await res.json();

    document.getElementById('prevModalCode').textContent = data.code || code;
    document.getElementById('prevModalTitle').textContent = data.title || '';
    document.getElementById('prevModalDesc').textContent = data.description || '';
    document.getElementById('prevModalSignatory').textContent = `Mas'ul: ${data.responsible || 'Rahbariyat'}`;

    // Stats & Table tailored strictly to previewType
    const statsGrid = document.getElementById('prevModalStatsGrid');
    const s = data.stats || {};
    const thead = document.getElementById('prevModalTableHead');
    const tbody = document.getElementById('prevModalTableBody');
    const rows = data.previewRows || [];
    const pType = s.previewType || (s.isEvent ? 'EVENTS_LIST' : 'CHSB');

    if (pType === 'ZAKOVAT') {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalTeams || 0}</span><span class="lbl">Jamoalar soni</span></div>
        <div class="preview-stat-box"><span class="val">${escapeHtml(s.leaderTeam || '-')}</span><span class="lbl">Peshqadam</span></div>
        <div class="preview-stat-box"><span class="val">${s.maxScore || 0}</span><span class="lbl">Eng yuqori ball</span></div>
        <div class="preview-stat-box"><span class="val">${s.totalRounds || 0}</span><span class="lbl">Turlar soni</span></div>
      `;
      if (thead) thead.innerHTML = '<th>O\'rin</th><th>Jamoa nomi</th><th>Sinf</th><th>Sardor va tarkib</th><th>Ball</th><th>Turlar</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">Zakovat jamoalari mavjud emas</td></tr>'
        : rows.map(r => `
          <tr>
            <td><b>#${r.rank || '-'}</b></td>
            <td><b>${escapeHtml(r.teamName || '-')}</b></td>
            <td><span class="tag tag-blue">${escapeHtml(r.classCode || '-')}</span></td>
            <td style="font-size:12px;">${escapeHtml(r.captainName || '-')}</td>
            <td><span class="tag tag-green">${r.score ?? 0}</span></td>
            <td>${r.roundsPlayed ?? 0}</td>
          </tr>`).join('');
    } else if (pType === 'SPORT') {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalSportEvents || 0}</span><span class="lbl">Sport musobaqalari</span></div>
        <div class="preview-stat-box"><span class="val">${s.completedCount || 0}</span><span class="lbl">Yakunlangan</span></div>
        <div class="preview-stat-box"><span class="val">${escapeHtml(s.championClass || '-')}</span><span class="lbl">Chempion sinf</span></div>
      `;
      if (thead) thead.innerHTML = '<th>№</th><th>Musobaqa nomi</th><th>Sana</th><th>1-o\'rin</th><th>2-o\'rin</th><th>3-o\'rin</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">Sport musobaqalari mavjud emas</td></tr>'
        : rows.map((r, i) => `
          <tr>
            <td>${i + 1}</td>
            <td><b>${escapeHtml(r.title || '-')}</b></td>
            <td>${escapeHtml(r.eventDate || '-')}</td>
            <td><span class="tag tag-green">${escapeHtml(r.winnerFirst || '-')}</span></td>
            <td><span class="tag tag-blue">${escapeHtml(r.winnerSecond || '-')}</span></td>
            <td><span class="tag tag-orange">${escapeHtml(r.winnerThird || '-')}</span></td>
          </tr>`).join('');
    } else if (pType === 'EVENTS_LIST') {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalEvents || 0}</span><span class="lbl">Jami tadbirlar</span></div>
        <div class="preview-stat-box"><span class="val">${s.completedEvents || 0}</span><span class="lbl">O'tkazilgan</span></div>
        <div class="preview-stat-box"><span class="val">${s.plannedEvents || 0}</span><span class="lbl">Rejalashtirilgan</span></div>
        <div class="preview-stat-box"><span class="val">${s.withWinners || 0}</span><span class="lbl">G'oliblar bilan</span></div>
      `;
      if (thead) thead.innerHTML = '<th>№</th><th>Tadbir nomi</th><th>Yo\'nalish</th><th>Sana</th><th>G\'olib</th><th>Holat</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">Tadbirlar mavjud emas</td></tr>'
        : rows.map((r, i) => `
          <tr>
            <td>${i + 1}</td>
            <td><b>${escapeHtml(r.title || '-')}</b></td>
            <td><span class="tag tag-purple">${escapeHtml(r.category || '-')}</span></td>
            <td>${escapeHtml(r.eventDate || '-')}</td>
            <td><span class="tag tag-green">${escapeHtml(r.winnerFirst || '-')}</span></td>
            <td>${escapeHtml(r.status || '-')}</td>
          </tr>`).join('');
    } else if (pType === 'CABINET') {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalMinisters || 0}</span><span class="lbl">Vazirlar soni</span></div>
        <div class="preview-stat-box"><span class="val">${s.activeMinisters || 0}</span><span class="lbl">Faol a'zolar</span></div>
        <div class="preview-stat-box"><span class="val">${s.totalClasses || 0}</span><span class="lbl">Sinflar</span></div>
      `;
      if (thead) thead.innerHTML = '<th>№</th><th>Lavozim</th><th>F.I.SH.</th><th>Sinf</th><th>Telefon</th><th>Holat</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">Parlament a\'zolari mavjud emas</td></tr>'
        : rows.map((r, i) => `
          <tr>
            <td>${i + 1}</td>
            <td><span class="tag tag-blue">${escapeHtml(r.roleDisplayName || '-')}</span></td>
            <td><b>${escapeHtml(r.fullName || '-')}</b></td>
            <td>${escapeHtml(r.classCode || '-')}</td>
            <td>${escapeHtml(r.phone || '-')}</td>
            <td><span class="tag tag-green">${escapeHtml(r.status || '-')}</span></td>
          </tr>`).join('');
    } else if (pType === 'CERT') {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalCerts || 0}</span><span class="lbl">Jami sertifikatlar</span></div>
        <div class="preview-stat-box"><span class="val">${s.ieltsCount || 0}</span><span class="lbl">IELTS</span></div>
        <div class="preview-stat-box"><span class="val">${s.satCount || 0}</span><span class="lbl">SAT</span></div>
        <div class="preview-stat-box"><span class="val">${s.cefrCount || 0}</span><span class="lbl">CEFR / Milliy</span></div>
      `;
      if (thead) thead.innerHTML = '<th>O\'quvchi</th><th>Sinf</th><th>Yo\'nalish</th><th>Sertifikat</th><th>Ball</th><th>Sana</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">Sertifikatlar mavjud emas</td></tr>'
        : rows.map(r => `
          <tr>
            <td><b>${escapeHtml(r.studentName || '-')}</b></td>
            <td><span class="tag tag-blue">${escapeHtml(r.classCode || '-')}</span></td>
            <td><span class="tag tag-purple">${escapeHtml(r.category || '-')}</span></td>
            <td><b>${escapeHtml(r.title || '-')}</b></td>
            <td><span class="tag tag-green">${escapeHtml(r.score || '-')}</span></td>
            <td>${escapeHtml(r.issueDate || '-')}</td>
          </tr>`).join('');
    } else {
      statsGrid.innerHTML = `
        <div class="preview-stat-box"><span class="val">${s.totalRecords || 0}</span><span class="lbl">Baholar soni</span></div>
        <div class="preview-stat-box"><span class="val">${s.avgChsb || '0.0'}</span><span class="lbl">O'rtacha CHSB</span></div>
        <div class="preview-stat-box"><span class="val">${s.avgFinal || '0.0'}</span><span class="lbl">Yakuniy ball</span></div>
        <div class="preview-stat-box"><span class="val">${s.honorsCount || 0}</span><span class="lbl">A'lochilar (86+)</span></div>
        <div class="preview-stat-box"><span class="val">${s.atRiskCount || 0}</span><span class="lbl">Qarzdorlar (&lt;60)</span></div>
      `;
      if (thead) thead.innerHTML = '<th>O\'quvchi</th><th>Sinf</th><th>Fan</th><th>Chorak</th><th>CHSB (40)</th><th>Yakuniy (100)</th>';
      tbody.innerHTML = rows.length === 0
        ? '<tr><td colspan="6" style="text-align:center; padding:18px; color:var(--muted);">CHSB baholari hali kiritilmagan</td></tr>'
        : rows.map(r => `
          <tr>
            <td><b>${escapeHtml(r.studentName || '-')}</b></td>
            <td><span class="tag tag-blue">${escapeHtml(r.classCode || '-')}</span></td>
            <td>${escapeHtml(r.subject || '-')}</td>
            <td>${escapeHtml(r.quarter || '-')}</td>
            <td><b>${r.chsbScore ?? 0}</b></td>
            <td><b>${r.finalScore ?? 0}</b></td>
          </tr>`).join('');
    }

    // Indicators
    const indWrap = document.getElementById('prevModalIndicators');
    const indicators = data.indicators || [];
    indWrap.innerHTML = indicators.map(ind => `
      <span class="tag" style="background:rgba(0,113,227,0.12); color:#0071e3; border:1px solid rgba(0,113,227,0.25);">${escapeHtml(ind)}</span>
    `).join('');

    // Export btns
    const btns = document.getElementById('prevModalExportBtns');
    btns.innerHTML = ['xlsx', 'docx', 'pdf', 'csv', 'json'].map(fmt => `
      <button class="fmt-badge-btn" onclick="downloadCatalogReport('${code}', '${fmt}')">${fmt.toUpperCase()}</button>
    `).join('');

    openModal('reportPreviewModal');
  } catch (err) {
    showToast('⚠️ Dastlabki ko\'rish ma\'lumotlarini yuklashda xatolik');
  }
}

// ================= MODAL HELPERS =================
function openModal(id) {
  const el = document.getElementById(id);
  if (el) el.classList.add('open');
}

function closeModal(id) {
  const el = document.getElementById(id);
  if (el) el.classList.remove('open');
}

// Close modals on Escape key or backdrop click + Ctrl+K / Cmd+K Global Search
document.addEventListener('keydown', (e) => {
  if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault();
    openGlobalSearch();
    return;
  }
  if (e.key === 'Escape') {
    document.querySelectorAll('.modal-overlay.open').forEach(m => m.classList.remove('open'));
  }
});
document.addEventListener('click', (e) => {
  if (e.target && e.target.classList && e.target.classList.contains('modal-overlay')) {
    e.target.classList.remove('open');
  }
});

function escapeAttr(str) {
  if (str === null || str === undefined) return '';
  return String(str)
    .replace(/\\/g, '\\\\')
    .replace(/'/g, "\\'")
    .replace(/"/g, '&quot;')
    .replace(/\r?\n/g, ' ');
}

// ================= LIGHTBOX VIEWER =================
function openLightbox(url, title = 'Sertifikat hujjati', subtitle = '') {
  if (!url) return;
  const titleEl = document.getElementById('lightboxTitle');
  const subEl = document.getElementById('lightboxSub');
  const bodyEl = document.getElementById('lightboxBody');
  const dlLink = document.getElementById('lightboxDownloadLink');
  const openLink = document.getElementById('lightboxOpenLink');

  if (titleEl) titleEl.textContent = title || 'Sertifikat hujjati';
  if (subEl) subEl.textContent = subtitle || '';
  if (dlLink) dlLink.href = url;
  if (openLink) openLink.href = url;

  const isPdf = url.toLowerCase().endsWith('.pdf');
  if (bodyEl) {
    bodyEl.innerHTML = isPdf
      ? `<iframe src="${escapeHtml(url)}"></iframe>`
      : `<img src="${escapeHtml(url)}" alt="${escapeHtml(title)}">`;
  }
  openModal('lightboxModal');
}

// ================= BULK STUDENT IMPORT =================
function openBulkStudentModal() {
  const sel = document.getElementById('bulkStudentClassSelect');
  if (sel) {
    sel.innerHTML = (state.classes || []).map(c => `<option value="${c.id}">${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`).join('');
  }
  const ta = document.getElementById('bulkStudentLinesInput');
  if (ta) ta.value = '';
  const rb = document.getElementById('bulkStudentResultBox');
  if (rb) { rb.style.display = 'none'; rb.innerHTML = ''; }
  openModal('bulkStudentModal');
}

async function saveBulkStudentsFromModal() {
  const btn = document.getElementById('btnSaveBulkStudents');
  const classId = document.getElementById('bulkStudentClassSelect')?.value;
  const defaultGender = document.getElementById('bulkStudentGender')?.value || 'ERKAK';
  const linesText = (document.getElementById('bulkStudentLinesInput')?.value || '').trim();
  const resBox = document.getElementById('bulkStudentResultBox');

  if (!classId) { showToast('⚠️ Sinfni tanlang'); return; }
  if (!linesText) { showToast('⚠️ O\'quvchilar ro\'yxatini kiriting'); return; }

  if (btn) { btn.disabled = true; btn.textContent = '⏳ Saqlanmoqda...'; }
  try {
    const res = await fetch('/api/students/bulk', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ classId: Number(classId), defaultGender, linesText })
    });
    const data = await res.json();
    if (res.ok && data.addedCount > 0) {
      showToast(`✅ ${data.addedCount} nafar o'quvchi qo'shildi!`);
      fetchAllData();
      if (data.skippedCount > 0 && resBox) {
        resBox.style.display = 'block';
        resBox.style.background = 'rgba(255,149,0,0.12)';
        resBox.style.border = '1px solid rgba(255,149,0,0.35)';
        resBox.innerHTML = `<b>✅ Qo'shildi: ${data.addedCount} nafar</b><br><b>⚠️ O'tkazib yuborildi (${data.skippedCount}):</b><ul style="margin:6px 0 0 18px;">${(data.skipped || []).map(s => `<li>${escapeHtml(s)}</li>`).join('')}</ul>`;
      } else {
        closeModal('bulkStudentModal');
      }
    } else {
      if (resBox) {
        resBox.style.display = 'block';
        resBox.style.background = 'rgba(255,59,48,0.12)';
        resBox.style.border = '1px solid rgba(255,59,48,0.35)';
        resBox.innerHTML = `<b>⚠️ Hech kim qo'shilmadi.</b>${(data.skipped || []).length ? `<ul style="margin:6px 0 0 18px;">${data.skipped.map(s => `<li>${escapeHtml(s)}</li>`).join('')}</ul>` : ''}`;
      }
      showToast('⚠️ Ro\'yxatni tekshiring');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  } finally {
    if (btn) { btn.disabled = false; btn.textContent = 'Ro\'yxatni saqlash'; }
  }
}

// ================= BULK CLASS CHSB / FINAL MATRIX =================
function openBulkBsbModal() {
  const sel = document.getElementById('bulkBsbClassSelect');
  if (sel) {
    sel.innerHTML = (state.classes || []).map(c => `<option value="${c.id}">${escapeHtml(c.code)} (${escapeHtml(c.legacyCode)})</option>`).join('');
  }
  renderBulkBsbMatrix();
  openModal('bulkBsbModal');
}

function renderBulkBsbMatrix() {
  const tbody = document.getElementById('bulkBsbMatrixBody');
  const classId = document.getElementById('bulkBsbClassSelect')?.value;
  const subject = document.getElementById('bulkBsbSubjectSelect')?.value;
  const quarter = Number(document.getElementById('bulkBsbQuarterSelect')?.value || 1);
  if (!tbody) return;

  const classStudents = (state.students || []).filter(s => String(s.classId) === String(classId));
  if (classStudents.length === 0) {
    tbody.innerHTML = '<tr><td colspan="4" style="text-align:center; padding:24px; color:var(--muted);">Ushbu sinfda hozircha o\'quvchilar yo\'q.</td></tr>';
    return;
  }

  tbody.innerHTML = classStudents.map((s, idx) => {
    const existing = (state.bsbList || []).find(b => b.studentId === s.id && b.subject === subject && Number(b.quarter) === quarter);
    const chsbVal = existing ? existing.chsbScore : '';
    const finalVal = existing ? (existing.finalScore || existing.totalScore) : '';
    return `
      <tr data-student-id="${s.id}">
        <td>${idx + 1}</td>
        <td><b>${escapeHtml(s.fullName)}</b></td>
        <td><input type="number" step="0.5" min="0" max="40" class="matrix-input bulk-chsb-in" value="${chsbVal}" placeholder="0-40"></td>
        <td><input type="number" step="0.5" min="0" max="100" class="matrix-input bulk-final-in" value="${finalVal}" placeholder="0-100"></td>
      </tr>
    `;
  }).join('');
}

async function saveBulkBsbFromModal() {
  const btn = document.getElementById('btnSaveBulkBsb');
  const subject = document.getElementById('bulkBsbSubjectSelect')?.value;
  const quarter = Number(document.getElementById('bulkBsbQuarterSelect')?.value || 1);
  const rows = document.querySelectorAll('#bulkBsbMatrixBody tr[data-student-id]');

  const entries = [];
  rows.forEach(tr => {
    const studentId = Number(tr.dataset.studentId);
    const chsbRaw = tr.querySelector('.bulk-chsb-in')?.value;
    const finalRaw = tr.querySelector('.bulk-final-in')?.value;
    if ((chsbRaw !== '' && chsbRaw != null) || (finalRaw !== '' && finalRaw != null)) {
      entries.push({
        studentId,
        chsbScore: parseFloat(chsbRaw) || 0,
        finalScore: parseFloat(finalRaw) || 0
      });
    }
  });

  if (entries.length === 0) {
    showToast('⚠️ Kamida bitta o\'quvchiga ball kiriting');
    return;
  }

  if (btn) { btn.disabled = true; btn.textContent = '⏳ Saqlanmoqda...'; }
  try {
    const res = await fetch('/api/bsb/bulk', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ subject, quarter, entries })
    });
    const data = await res.json();
    if (res.ok && data.savedCount > 0) {
      closeModal('bulkBsbModal');
      showToast(`✅ ${data.savedCount} nafar o'quvchining baholari saqlandi!`);
      fetchAllData();
    } else {
      showToast('⚠️ Baholarni saqlashda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  } finally {
    if (btn) { btn.disabled = false; btn.textContent = 'Barcha baholarni saqlash'; }
  }
}

// ================= GLOBAL QUICK SEARCH (CTRL+K / CMD+K) =================
function openGlobalSearch() {
  const inp = document.getElementById('globalSearchInput');
  if (inp) inp.value = '';
  renderGlobalSearchResults();
  openModal('globalSearchModal');
  setTimeout(() => inp && inp.focus(), 60);
}

function renderGlobalSearchResults() {
  const container = document.getElementById('globalSearchResults');
  const q = (document.getElementById('globalSearchInput')?.value || '').toLowerCase().trim();
  if (!container) return;

  if (!q) {
    container.innerHTML = `
      <div class="cmd-group-title">Tezkor amallar</div>
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openCertModal()"><span>📜 Yangi sertifikat kiritish</span><span class="tag tag-blue">Amal</span></div>
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openBulkCertModal()"><span>👥 Ommaviy sertifikat yuklash</span><span class="tag tag-green">Ommaviy</span></div>
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openBulkStudentModal()"><span>🎓 Sinf o'quvchilarini ommaviy qo'shish</span><span class="tag tag-blue">Ommaviy</span></div>
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openBulkBsbModal()"><span>📊 Sinf bo'yicha CHSB baholash</span><span class="tag tag-purple">Baholash</span></div>
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openReportModal('school', '')"><span>📥 Maktab hisobotini yuklab olish</span><span class="tag tag-orange">Hisobot</span></div>
    `;
    return;
  }

  const matchedStudents = (state.students || []).filter(s =>
    (s.fullName || '').toLowerCase().includes(q) || (s.classCode || '').toLowerCase().includes(q)
  ).slice(0, 6);

  const matchedClasses = (state.classes || []).filter(c =>
    (c.code || '').toLowerCase().includes(q) || (c.legacyCode || '').toLowerCase().includes(q) || (c.starastaContact || '').toLowerCase().includes(q)
  ).slice(0, 5);

  const matchedCerts = (state.certificates || []).filter(c =>
    (c.title || '').toLowerCase().includes(q) || (c.studentName || '').toLowerCase().includes(q) || (c.score || '').toLowerCase().includes(q)
  ).slice(0, 5);

  const matchedReports = (state.reportCatalog || []).filter(r =>
    (r.code || '').toLowerCase().includes(q) || (r.title || '').toLowerCase().includes(q)
  ).slice(0, 4);

  let html = '';
  if (matchedStudents.length) {
    html += `<div class="cmd-group-title">O'quvchilar (${matchedStudents.length})</div>`;
    html += matchedStudents.map(s => `
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openStudentDetail(${s.id})">
        <div><b>${escapeHtml(s.fullName)}</b> <span class="tag tag-blue" style="margin-left:6px;">${escapeHtml(s.classCode)}</span></div>
        <span class="tag tag-green">${s.certCount} sert</span>
      </div>
    `).join('');
  }
  if (matchedClasses.length) {
    html += `<div class="cmd-group-title">Sinflar (${matchedClasses.length})</div>`;
    html += matchedClasses.map(c => `
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); jumpToClassStudents(${c.id})">
        <div><b>${escapeHtml(c.code)}</b> (${escapeHtml(c.legacyCode)})</div>
        <span style="font-size:12px; color:var(--muted);">${c.studentCount} nafar</span>
      </div>
    `).join('');
  }
  if (matchedCerts.length) {
    html += `<div class="cmd-group-title">Sertifikatlar (${matchedCerts.length})</div>`;
    html += matchedCerts.map(c => `
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); ${c.fileUrl ? `openLightbox('${escapeAttr(c.fileUrl)}', '${escapeAttr(c.studentName)}', '${escapeAttr(c.title)}')` : `openCertModalForEdit(${c.id})`}">
        <div><b>${escapeHtml(c.title)}</b> — ${escapeHtml(c.studentName)}</div>
        <span class="tag tag-green">${escapeHtml(c.score || '-')}</span>
      </div>
    `).join('');
  }
  if (matchedReports.length) {
    html += `<div class="cmd-group-title">Tahliliy Hisobotlar (${matchedReports.length})</div>`;
    html += matchedReports.map(r => `
      <div class="cmd-item" onclick="closeModal('globalSearchModal'); openReportPreview('${escapeAttr(r.code)}')">
        <div><span class="rep-code-tag" style="margin-right:6px;">${escapeHtml(r.code)}</span> ${escapeHtml(r.title)}</div>
        <span style="font-size:11.5px; color:var(--muted);">Ko'rish →</span>
      </div>
    `).join('');
  }

  container.innerHTML = html || '<div style="text-align:center; padding:32px; color:var(--muted);">Hech narsa topilmadi</div>';
}

function showToast(msg) {
  const t = document.getElementById('toastMessage');
  if (!t) return;
  t.textContent = msg;
  t.classList.add('show');
  setTimeout(() => t.classList.remove('show'), 3500);
}

function escapeHtml(str) {
  if (str === null || str === undefined) return '';
  return String(str)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#039;');
}

// ==============================================
// ADMIN PANEL (CHIEF ANALYST USER MANAGEMENT)
// ==============================================
state.adminUsers = [];

async function loadAdminAiStatus() {
  const badge = document.getElementById('adminAiStatusBadge');
  if (!badge) return;
  try {
    const res = await fetch('/api/admin/settings/ai');
    if (!res.ok) return;
    const data = await res.json();
    if (data.configured) {
      badge.className = 'tag tag-green';
      badge.textContent = `✅ Ulangan (${data.maskedKey || 'OK'})`;
    } else {
      badge.className = 'tag tag-gray';
      badge.textContent = 'Ulanmagan';
    }
  } catch (e) {}
}

async function saveAdminAiKey() {
  const inp = document.getElementById('adminGeminiKeyInput');
  const key = inp ? inp.value.trim() : '';
  try {
    const res = await fetch('/api/admin/settings/ai', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ geminiApiKey: key })
    });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      if (inp) inp.value = '';
      showToast('✅ ' + (data.message || 'Saqlandi'));
      loadAdminAiStatus();
    } else {
      showToast('⚠️ ' + (data.error || 'Saqlashda xatolik'));
    }
  } catch (e) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function loadAdminUsers() {
  const tbody = document.getElementById('adminUsersTableBody');
  if (!tbody) return;
  tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:20px;">Yuklanmoqda...</td></tr>';

  try {
    const res = await fetch('/api/admin/users');
    if (!res.ok) {
      if (res.status === 403) {
        tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:20px; color:#ef4444;">Kirish taqiqlangan! Faqat Bosh analitik uchun ruxsat etilgan.</td></tr>';
        return;
      }
      throw new Error();
    }
    const users = await res.json();
    state.adminUsers = users;

    // Update KPIs
    const kpiTotal = document.getElementById('adminKpiTotalUsers');
    if (kpiTotal) kpiTotal.textContent = users.length;
    const kpiActive = document.getElementById('adminKpiActiveUsers');
    if (kpiActive) kpiActive.textContent = users.filter(u => u.active).length;

    renderAdminUsersTable();
  } catch (err) {
    tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:20px; color:#ef4444;">Foydalanuvchilarni yuklashda xatolik yuz berdi.</td></tr>';
  }
}

function renderAdminUsersTable() {
  const tbody = document.getElementById('adminUsersTableBody');
  if (!tbody) return;

  const query = (document.getElementById('adminUserSearchInput')?.value || '').toLowerCase().trim();
  const filtered = state.adminUsers.filter(u => {
    if (!query) return true;
    return (u.fullName || '').toLowerCase().includes(query) ||
           (u.username || '').toLowerCase().includes(query) ||
           (u.classCode || '').toLowerCase().includes(query) ||
           (u.roleName || '').toLowerCase().includes(query);
  });

  if (filtered.length === 0) {
    tbody.innerHTML = '<tr><td colspan="9" style="text-align:center; padding:20px; color:var(--text-muted);">Hech qanday foydalanuvchi topilmadi</td></tr>';
    return;
  }

  tbody.innerHTML = filtered.map((u, idx) => {
    const isMaster = u.id === 1;
    const matchedRole = (state.roles || []).find(r => r.id === u.roleId);
    const roleTitle = u.roleDisplayName || (matchedRole ? matchedRole.displayName : null) || u.roleName || `Rol #${u.roleId}`;
    const statusBadge = u.active
      ? '<span class="badge" style="background:rgba(34,197,94,0.15); color:#22c55e; border:1px solid rgba(34,197,94,0.3);">Faol</span>'
      : '<span class="badge" style="background:rgba(239,68,68,0.15); color:#ef4444; border:1px solid rgba(239,68,68,0.3);">Bloklangan</span>';

    return `
      <tr>
        <td>${idx + 1}</td>
        <td>
          <b>${escapeHtml(u.fullName)}</b>
          ${isMaster ? '<span style="margin-left:6px; font-size:11px; background:#0284c7; color:#fff; padding:2px 6px; border-radius:4px;">Asosiy</span>' : ''}
        </td>
        <td><code>${escapeHtml(u.username)}</code></td>
        <td><span class="badge" style="background:rgba(56,189,248,0.1); color:#38bdf8;">${escapeHtml(roleTitle)}</span></td>
        <td class="nowrap-cell">${escapeHtml(u.classCode || '-')}</td>
        <td class="nowrap-cell">${(u.telegramContact && u.telegramContact.trim() !== '-' && u.telegramContact.replace('@','').trim().length > 1) ? `<a href="https://t.me/${encodeURIComponent(u.telegramContact.replace('@','').trim())}" target="_blank">${escapeHtml(u.telegramContact)}</a>` : '-'}</td>
        <td class="nowrap-cell">${escapeHtml(u.phone || '-')}</td>
        <td>${statusBadge}</td>
        <td style="text-align:right; white-space:nowrap;">
          <button class="btn small" onclick="openResetPasswordModal(${u.id}, '${escapeHtml(u.username)}')" title="Parolni yangilash" style="padding:4px 8px; font-size:12px; margin-right:4px;">
            🔑 Parol
          </button>
          ${!isMaster ? `
            <button class="btn small" onclick="toggleUserStatus(${u.id})" title="${u.active ? 'Bloklash' : 'Faollashtirish'}" style="padding:4px 8px; font-size:12px; margin-right:4px; ${u.active ? 'color:#f59e0b;' : 'color:#22c55e;'}">
              ${u.active ? 'Bloklash' : 'Faollashtirish'}
            </button>
            <button class="btn small" onclick="deleteAdminUser(${u.id}, '${escapeHtml(u.username)}')" title="O'chirish" style="padding:4px 8px; font-size:12px; color:#ef4444;">
              🗑
            </button>
          ` : ''}
        </td>
      </tr>
    `;
  }).join('');
}

function filterAdminUsers() {
  renderAdminUsersTable();
}

function openCreateUserModal() {
  document.getElementById('adminCreateUserForm').reset();
  const roleSel = document.getElementById('adminNewRoleId');
  if (roleSel && state.roles && state.roles.length > 0) {
    roleSel.innerHTML = state.roles.map(r => `<option value="${r.id}">${escapeHtml(r.displayName)}</option>`).join('');
    const sardor = state.roles.find(r => r.name === 'SARDOR');
    if (sardor) roleSel.value = String(sardor.id);
  }
  openModal('adminCreateUserModal');
}

async function submitCreateUser(e) {
  if (e) e.preventDefault();
  const fullName = document.getElementById('adminNewFullName').value.trim();
  const username = document.getElementById('adminNewUsername').value.trim();
  const password = document.getElementById('adminNewPassword').value;
  const roleId = parseInt(document.getElementById('adminNewRoleId').value, 10);
  const classCode = document.getElementById('adminNewClassCode').value.trim();
  const telegram = document.getElementById('adminNewTelegram').value.trim();
  const phone = document.getElementById('adminNewPhone').value.trim();

  try {
    const res = await fetch('/api/admin/users', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        fullName,
        username,
        password,
        roleId,
        classCode,
        telegramContact: telegram,
        phone,
        active: true
      })
    });
    const data = await res.json();
    if (!res.ok || data.error) {
      showToast('⚠️ ' + (data.error || 'Akkount yaratishda xatolik!'));
      return;
    }
    closeModal('adminCreateUserModal');
    showToast(`✅ "${username}" akkounti muvaffaqiyatli yaratildi!`);
    loadAdminUsers();
  } catch (err) {
    showToast('⚠️ Server bilan aloqa uzildi');
  }
}

function openResetPasswordModal(userId, username) {
  document.getElementById('adminResetPasswordForm').reset();
  document.getElementById('adminResetUserId').value = userId;
  document.getElementById('adminResetTargetDesc').innerHTML = `Foydalanuvchi: <b>${escapeHtml(username)}</b> (ID: ${userId})`;
  openModal('adminResetPasswordModal');
}

async function submitResetPassword(e) {
  if (e) e.preventDefault();
  const userId = document.getElementById('adminResetUserId').value;
  const newPassword = document.getElementById('adminResetNewPassword').value;

  try {
    const res = await fetch(`/api/admin/users/${userId}/password`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ newPassword })
    });
    const data = await res.json();
    if (!res.ok || data.error) {
      showToast('⚠️ ' + (data.error || 'Parolni yangilashda xatolik!'));
      return;
    }
    closeModal('adminResetPasswordModal');
    showToast('✅ Parol muvaffaqiyatli yangilandi!');
    loadAdminUsers();
  } catch (err) {
    showToast('⚠️ Server bilan aloqa uzildi');
  }
}

async function toggleUserStatus(userId) {
  try {
    const res = await fetch(`/api/admin/users/${userId}/toggle`, {
      method: 'POST'
    });
    const data = await res.json();
    if (!res.ok || data.error) {
      showToast('⚠️ ' + (data.error || 'Holatni o\'zgartirishda xatolik!'));
      return;
    }
    showToast('✅ Akkount holati o\'zgartirildi');
    loadAdminUsers();
  } catch (err) {
    showToast('⚠️ Server bilan aloqa uzildi');
  }
}

async function deleteAdminUser(userId, username) {
  if (!confirm(`Haqiqatan ham "${username}" akkountini o'chirmoqchimisiz?`)) {
    return;
  }
  try {
    const res = await fetch(`/api/admin/users/${userId}`, {
      method: 'DELETE'
    });
    const data = await res.json();
    if (!res.ok || data.error) {
      showToast('⚠️ ' + (data.error || 'Akkountni o\'chirishda xatolik!'));
      return;
    }
    showToast(`✅ "${username}" akkounti o'chirildi`);
    loadAdminUsers();
  } catch (err) {
    showToast('⚠️ Server bilan aloqa uzildi');
  }
}

function openMasterPasswordModal() {
  document.getElementById('adminMasterPasswordForm').reset();
  openModal('adminMasterPasswordModal');
}

async function submitMasterPassword(e) {
  if (e) e.preventDefault();
  const newPassword = document.getElementById('adminMasterNewPassword').value;

  try {
    const res = await fetch('/api/admin/users/1/password', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ newPassword })
    });
    const data = await res.json();
    if (!res.ok || data.error) {
      showToast('⚠️ ' + (data.error || 'Asosiy parolni yangilashda xatolik!'));
      return;
    }
    closeModal('adminMasterPasswordModal');
    showToast('🎉 Bosh analitik (Mr_Life) maxfiy paroli yangilandi!');
  } catch (err) {
    showToast('⚠️ Server bilan aloqa uzildi');
  }
}

// ================= CABINET & MINISTERS MANAGEMENT =================
function populateCabinetRoleSelect(selectedRoleId = null) {
  const sel = document.getElementById('editCabinetRoleId');
  if (!sel) return;
  const cabinetRoleNames = [
    'PREZIDENT', 'BOSH_VAZIR', 'VAZIR_TALIM', 'VAZIR_IT', 'VAZIR_SPORT',
    'VAZIR_EKOLOGIYA', 'VAZIR_ICHKI_TASHQI', 'VAZIR_QIZLAR', 'MASLAXATCHI_STRATEGIYA', 'VAZIR_INNOVATSIYA'
  ];
  const cabRoles = (state.roles || []).filter(r => cabinetRoleNames.includes(r.name));
  const optionsList = cabRoles.length > 0 ? cabRoles : (state.roles || []);
  sel.innerHTML = optionsList.map(r => `<option value="${r.id}">${escapeHtml(r.displayName)}</option>`).join('');
  if (selectedRoleId) {
    sel.value = String(selectedRoleId);
  }
}

function openEditCabinetModal(id) {
  const mem = (state.cabinet || []).find(m => m.id === id);
  if (!mem) return;
  document.getElementById('cabinetEditModalTitle').textContent = 'Vazir / Parlament a\'zosini tahrirlash';
  document.getElementById('editCabinetId').value = mem.id || '';
  document.getElementById('editCabinetFullName').value = mem.fullName || '';
  populateCabinetRoleSelect(mem.roleId || null);
  document.getElementById('editCabinetPhone').value = mem.phone === '-' ? '' : (mem.phone || '');
  document.getElementById('editCabinetTelegram').value = mem.telegramContact === '-' ? '' : (mem.telegramContact || '');
  document.getElementById('editCabinetClassCode').value = mem.classCode || '';
  document.getElementById('editCabinetActive').value = mem.active !== false ? 'true' : 'false';
  openModal('cabinetEditModal');
}

function openAddMinisterModal() {
  document.getElementById('cabinetEditModalTitle').textContent = 'Yangi Vazir / Parlament a\'zosi qo\'shish';
  document.getElementById('editCabinetId').value = '';
  document.getElementById('editCabinetFullName').value = '';
  populateCabinetRoleSelect(null);
  document.getElementById('editCabinetPhone').value = '';
  document.getElementById('editCabinetTelegram').value = '';
  document.getElementById('editCabinetClassCode').value = '';
  document.getElementById('editCabinetActive').value = 'true';
  openModal('cabinetEditModal');
}

async function saveCabinetMember(e) {
  if (e) e.preventDefault();
  const id = document.getElementById('editCabinetId').value;
  const fullName = document.getElementById('editCabinetFullName').value.trim();
  const roleIdEl = document.getElementById('editCabinetRoleId');
  const roleId = roleIdEl && roleIdEl.value ? Number(roleIdEl.value) : null;
  const phone = document.getElementById('editCabinetPhone').value.trim();
  const telegramContact = document.getElementById('editCabinetTelegram').value.trim();
  const classCode = document.getElementById('editCabinetClassCode').value.trim();
  const active = document.getElementById('editCabinetActive').value === 'true';

  if (!fullName) {
    showToast('⚠️ F.I.SH. majburiy!');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    fullName,
    roleId,
    phone,
    telegramContact,
    classCode,
    active
  };

  try {
    const res = await fetch('/api/council/cabinet/member', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      closeModal('cabinetEditModal');
      showToast(id ? '✅ Parlament a\'zosi yangilandi!' : '✅ Yangi Vazir / Parlament a\'zosi qo\'shildi!');
      fetchAllData();
    } else {
      showToast('⚠️ ' + (data.error || 'Saqlashda xatolik yuz berdi'));
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function deleteCabinetMember(id) {
  if (!confirm('Haqiqatan ham ushbu parlament a\'zosini o\'chirmoqchimisiz?')) return;
  try {
    const res = await fetch(`/api/council/cabinet/member/${id}`, { method: 'DELETE' });
    const data = await res.json().catch(() => ({}));
    if (res.ok) {
      showToast('✅ Parlament a\'zosi o\'chirildi');
      fetchAllData();
    } else {
      showToast('⚠️ ' + (data.error || 'O\'chirishda xatolik'));
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

// ================= ZAKOVAT TEAMS MANAGEMENT =================
let zakovatTeams = [];

async function loadZakovatTeams() {
  const tbody = document.getElementById('zakovatTeamsTableBody');
  if (!tbody) return;
  try {
    const res = await fetch('/api/zakovat/teams');
    zakovatTeams = await res.json();
    state.zakovatTeams = Array.isArray(zakovatTeams) ? zakovatTeams : [];
    renderZakovatTeamsTable();
    renderReportStudio();
  } catch (err) {
    console.error('Zakovat teams load error', err);
  }
}

function renderZakovatTeamsTable() {
  const tbody = document.getElementById('zakovatTeamsTableBody');
  if (!tbody) return;
  if (!zakovatTeams || zakovatTeams.length === 0) {
    tbody.innerHTML = '<tr><td colspan="7" style="text-align:center; padding:24px; color:var(--muted);">Zakovat jamoalari hali kiritilmagan. Yuqoridagi "➕ Yangi jamoa qo\'shish" tugmasini bosing.</td></tr>';
    return;
  }

  tbody.innerHTML = zakovatTeams.map((t, idx) => `
    <tr>
      <td><b>#${t.rankPosition || (idx + 1)}</b></td>
      <td><span style="font-weight:700; color:var(--primary); font-size:14px;">🧠 ${escapeHtml(t.teamName)}</span></td>
      <td><span class="tag tag-blue">${escapeHtml(t.classCode || '-')}</span></td>
      <td><b>${escapeHtml(t.captainName || '-')}</b></td>
      <td><span class="tag tag-green" style="font-size:13px; font-weight:700;">${t.score} ball</span></td>
      <td>${t.roundsPlayed || 1} ta tur</td>
      <td>
        <div style="display:flex; gap:6px;">
          <button class="btn small" onclick="openZakovatTeamModal(${t.id})">✏️ Tahrir</button>
          <button class="btn small danger" onclick="deleteZakovatTeam(${t.id})">O'chirish</button>
        </div>
      </td>
    </tr>
  `).join('');
}

function openZakovatTeamModal(teamId) {
  const sel = document.getElementById('editZakovatClassSelect');
  if (sel) {
    sel.innerHTML = '<option value="">-- Sinfni tanlang --</option>' + (state.classes || []).map(c =>
      `<option value="${escapeHtml(c.legacyCode || c.code)}">${escapeHtml(c.legacyCode || c.code)}</option>`
    ).join('');
  }

  if (teamId) {
    const team = zakovatTeams.find(t => t.id === teamId);
    if (!team) return;
    document.getElementById('zakovatTeamModalTitle').textContent = 'Zakovat Jamoasini tahrirlash';
    document.getElementById('editZakovatTeamId').value = team.id;
    document.getElementById('editZakovatTeamName').value = team.teamName || '';
    document.getElementById('editZakovatClassSelect').value = team.classCode || '';
    document.getElementById('editZakovatCaptain').value = team.captainName || '';
    document.getElementById('editZakovatScore').value = team.score || 0;
    document.getElementById('editZakovatRounds').value = team.roundsPlayed || 1;
    document.getElementById('editZakovatRank').value = team.rankPosition || 1;
  } else {
    document.getElementById('zakovatTeamModalTitle').textContent = 'Yangi Zakovat Jamoasini kiritish';
    document.getElementById('editZakovatTeamId').value = '';
    document.getElementById('editZakovatTeamName').value = '';
    document.getElementById('editZakovatClassSelect').value = '';
    document.getElementById('editZakovatCaptain').value = '';
    document.getElementById('editZakovatScore').value = 0;
    document.getElementById('editZakovatRounds').value = 1;
    document.getElementById('editZakovatRank').value = zakovatTeams.length + 1;
  }
  openModal('zakovatTeamModal');
}

async function saveZakovatTeam(e) {
  if (e) e.preventDefault();
  const id = document.getElementById('editZakovatTeamId').value;
  const teamName = document.getElementById('editZakovatTeamName').value.trim();
  const classCode = document.getElementById('editZakovatClassSelect').value;
  const captainName = document.getElementById('editZakovatCaptain').value.trim();
  const score = parseFloat(document.getElementById('editZakovatScore').value) || 0;
  const roundsPlayed = parseInt(document.getElementById('editZakovatRounds').value) || 1;
  const rankPosition = parseInt(document.getElementById('editZakovatRank').value) || 1;

  if (!teamName || !classCode) {
    showToast('⚠️ Jamoa nomi va sinf tanlanishi shart!');
    return;
  }

  const payload = {
    id: id ? Number(id) : null,
    teamName,
    classCode,
    captainName,
    score,
    roundsPlayed,
    rankPosition
  };

  try {
    const res = await fetch('/api/zakovat/teams', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });
    if (res.ok) {
      closeModal('zakovatTeamModal');
      showToast('✅ Zakovat jamoasi saqlandi!');
      loadZakovatTeams();
    } else {
      showToast('⚠️ Saqlashda xatolik');
    }
  } catch (err) {
    showToast('⚠️ Tarmoq xatosi');
  }
}

async function deleteZakovatTeam(teamId) {
  if (!confirm('Haqiqatan ham ushbu Zakovat jamoasini o\'chirmoqchimisiz?')) return;
  try {
    const res = await fetch(`/api/zakovat/teams/${teamId}`, { method: 'DELETE' });
    if (res.ok) {
      showToast('O\'chirildi');
      loadZakovatTeams();
    } else {
      showToast('Xatolik');
    }
  } catch (err) {
    showToast('Xatolik');
  }
}
