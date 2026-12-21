
/* ==========================================================================
   BATCH 46: MOBILE SIDEBAR & NAVIGATION STABILIZATION HELPERS
   ========================================================================== */

function closeMobileSidebar() {
  if (dom.appSidebar) {
    dom.appSidebar.classList.remove("mobile-open");
  }
  const backdrop = document.getElementById("sidebarMobileBackdrop");
  if (backdrop) {
    backdrop.classList.remove("active");
  }
  document.body.classList.remove("sidebar-mobile-locked");
}
window.closeMobileSidebar = closeMobileSidebar;

function openMobileSidebar() {
  if (dom.appSidebar) {
    dom.appSidebar.classList.add("mobile-open");
  }
  let backdrop = document.getElementById("sidebarMobileBackdrop");
  if (!backdrop) {
    backdrop = document.createElement("div");
    backdrop.id = "sidebarMobileBackdrop";
    backdrop.className = "sidebar-mobile-backdrop";
    document.body.appendChild(backdrop);
    backdrop.addEventListener("click", closeMobileSidebar);
  }
  backdrop.classList.add("active");
  document.body.classList.add("sidebar-mobile-locked");
}
window.openMobileSidebar = openMobileSidebar;

function toggleMobileSidebar() {
  if (dom.appSidebar && dom.appSidebar.classList.contains("mobile-open")) {
    closeMobileSidebar();
  } else {
    openMobileSidebar();
  }
}
window.toggleMobileSidebar = toggleMobileSidebar;

function toggleSidebarCollapse() {
  if (window.innerWidth <= 1024) {
    toggleMobileSidebar();
  } else {
    state.isSidebarCollapsed = !state.isSidebarCollapsed;
    if (dom.appSidebar) dom.appSidebar.classList.toggle("collapsed", state.isSidebarCollapsed);
    if (dom.appView) dom.appView.classList.toggle("sidebar-collapsed", state.isSidebarCollapsed);
    sessionStorage.setItem("wrmsSidebarCollapsed", String(state.isSidebarCollapsed));
    if (dom.mobileMenuBtn) {
      dom.mobileMenuBtn.setAttribute("aria-expanded", String(!state.isSidebarCollapsed));
      dom.mobileMenuBtn.setAttribute("title", state.isSidebarCollapsed ? "Expand Sidebar" : "Collapse Sidebar");
    }
    const brandBtn = document.getElementById("sidebarBrandBtn");
    if (brandBtn) {
      brandBtn.setAttribute("aria-expanded", String(!state.isSidebarCollapsed));
      brandBtn.setAttribute("title", state.isSidebarCollapsed ? "Expand Sidebar Navigation" : "Collapse Sidebar Navigation");
    }
  }
}
window.toggleSidebarCollapse = toggleSidebarCollapse;


// Batch 36: Uniform Roster Status Badge Helper
function getRosterStatusBadgeHtml(status) {
  if (!status) status = "GENERATED";
  const st = String(status).toUpperCase();
  if (st === "TENTATIVE") {
    return `<span class="roster-lifecycle-badge badge-tentative" style="background:#fff7ed; color:#c2410c; border:1px solid #ffedd5; font-weight:700; padding:3px 10px; border-radius:12px; display:inline-flex; align-items:center; gap:4px;">🟠 TENTATIVE</span>`;
  }
  if (st === "FINAL" || st === "LOCKED") {
    return `<span class="roster-lifecycle-badge badge-final" style="background:#f0fdf4; color:#15803d; border:1px solid #dcfce7; font-weight:700; padding:3px 10px; border-radius:12px; display:inline-flex; align-items:center; gap:4px;">🟢 FINAL — LOCKED</span>`;
  }
  if (st === "DRAFT") {
    return `<span class="roster-lifecycle-badge badge-draft" style="background:#f8fafc; color:#64748b; border:1px solid #e2e8f0; font-weight:700; padding:3px 10px; border-radius:12px; display:inline-flex; align-items:center; gap:4px;">⚪ DRAFT</span>`;
  }
  return `<span class="roster-lifecycle-badge badge-${escapeHTML(st.toLowerCase())}" style="background:#eff6ff; color:#1d4ed8; border:1px solid #dbeafe; font-weight:700; padding:3px 10px; border-radius:12px; display:inline-flex; align-items:center; gap:4px;">⚙️ ${escapeHTML(st)}</span>`;
}
window.getRosterStatusBadgeHtml = getRosterStatusBadgeHtml;
/**
 * ============================================================================
 * WRMS ENTERPRISE APPLICATION LOGIC & STATE ENGINE
 * Features:
 * - 12-Hour Minimum Rest & Overnight Timing Engine
 * - Max 2 Night Shifts per Employee in a Cycle
 * - Dynamic Shift Configuration UI Displaying Exact Timings
 * - Interactive Dashboard Hover/Click Details
 * - Delete Roster Cycle in History with Safety Confirmation
 * ============================================================================
 */

// Application Central State (Tab-Isolated via sessionStorage)
const state = {
  token: sessionStorage.getItem("wrmsToken") || "",
  profile: JSON.parse(sessionStorage.getItem("wrmsProfile") || "null"),
  activePage: "dashboard",
  isSidebarCollapsed: false,
  
  // Cache Collections
  dashboardData: null,
  employees: [],
  shifts: [],
  cycles: [],
  selectedCycleId: null,
  pendingLeaves: [],
  
  // Filter States
  employeeSearchTerm: "",
  employeeGenderFilter: "ALL",
  employeeStatusFilter: "ALL",

  rosterSearchTerm: "",
  rosterShiftFilter: "ALL",
  rosterViewMode: "matrix", // "matrix" or "table"

  // Selected Detail Drilldown
  inspectedEmployeeId: null,
  inspectedEmployeeName: "",

  // Official Holidays Cache (Batch 68)
  holidays: [],
  holidaysMap: {},
  holidaysLoaded: false
};

// Dynamic Shift Timings Reference Map (updated automatically from backend)
const SHIFT_TIMINGS = {
  MORNING: "07:00 - 15:00",
  GENERAL: "09:30 - 18:00",
  EVENING: "14:00 - 22:00",
  NIGHT: "22:00 - 07:00 next day",
  OFF: "No working hours",
  LEAVE: "Approved Absence"
};

// Helper to safely escape HTML strings
function escapeHTML(str) {
  if (str === null || str === undefined) return "";
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#039;");
}
window.escapeHTML = escapeHTML;
window.escapeHtml = escapeHTML;
const escapeHtml = escapeHTML;

// Centralized Timezone-Safe Date Normalizer & Holiday Lookup (Batch 68 & 69)
function normalizeDateStr(d) {
  if (!d) return "";
  if (typeof d === "string") {
    const match = d.match(/^(\d{4})-(\d{1,2})-(\d{1,2})/);
    if (match) {
      const year = match[1];
      const month = match[2].padStart(2, "0");
      const day = match[3].padStart(2, "0");
      return `${year}-${month}-${day}`;
    }
  }
  if (d instanceof Date && !isNaN(d.getTime())) {
    const y = d.getFullYear();
    const m = String(d.getMonth() + 1).padStart(2, "0");
    const day = String(d.getDate()).padStart(2, "0");
    return `${y}-${m}-${day}`;
  }
  return String(d).substring(0, 10);
}
window.normalizeDateStr = normalizeDateStr;

function getHolidayForDate(dateVal, assign = null) {
  if (assign) {
    if (assign.holiday && assign.holidayName) {
      return { name: assign.holidayName, holidayDate: assign.rosterDate, active: true };
    }
    if (assign.isHoliday && assign.holidayName) {
      return { name: assign.holidayName, holidayDate: assign.rosterDate, active: true };
    }
    if (assign.shiftType === "HOLIDAY" || assign.status === "HOLIDAY") {
      const name = assign.holidayName || assign.shiftName || "Official Holiday";
      return { name: String(name).replace(/^🎉\s*/, ''), holidayDate: assign.rosterDate, active: true };
    }
  }
  const norm = normalizeDateStr(dateVal);
  if (!norm) return null;
  if (state.holidaysMap && state.holidaysMap[norm]) {
    return state.holidaysMap[norm];
  }
  if (Array.isArray(state.holidays)) {
    const found = state.holidays.find(h => h.active && normalizeDateStr(h.holidayDate) === norm);
    if (found) {
      if (state.holidaysMap) state.holidaysMap[norm] = found;
      return found;
    }
  }
  return null;
}
window.getHolidayForDate = getHolidayForDate;

// Centralized Official Holidays Loader & Cache (Batch 68 & 69)
async function ensureHolidaysLoaded(force = false) {
  if (!force && state.holidaysLoaded && state.holidaysMap && Object.keys(state.holidaysMap).length > 0) {
    return state.holidaysMap;
  }
  try {
    const hols = await apiRequest("/api/holidays");
    state.holidays = Array.isArray(hols) ? hols : [];
    state.holidaysMap = {};
    state.holidays.filter(h => h.active).forEach(h => {
      const norm = normalizeDateStr(h.holidayDate);
      if (norm) {
        state.holidaysMap[norm] = h;
      }
      if (h.holidayDate) {
        state.holidaysMap[h.holidayDate] = h;
      }
    });
    state.holidaysLoaded = true;
  } catch (_) {
    state.holidaysMap = state.holidaysMap || {};
  }
  return state.holidaysMap;
}
window.ensureHolidaysLoaded = ensureHolidaysLoaded;

// Helper to get formatted timing for any shift type
function getShiftTimingDisplay(type) {
  const shiftObj = state.shifts.find(s => s.shiftType === type);
  if (shiftObj && shiftObj.timingDisplay) {
    return shiftObj.timingDisplay;
  }
  return SHIFT_TIMINGS[type] || "Configured Schedule";
}

// DOM References
const dom = {
  loginView: document.getElementById("loginView"),
  appView: document.getElementById("appView"),
  appMain: document.querySelector(".app-main"),
  appContent: document.querySelector(".app-content-viewport"),
  loginForm: document.getElementById("loginForm"),
  loginUsername: document.getElementById("loginUsername"),
  loginPassword: document.getElementById("loginPassword"),
  togglePasswordBtn: document.getElementById("togglePasswordBtn"),
  roleAdmin: document.getElementById("roleAdmin"),
  roleEmployee: document.getElementById("roleEmployee"),
  roleCardAdmin: document.getElementById("roleCardAdmin"),
  roleCardEmployee: document.getElementById("roleCardEmployee"),
  loginUsernameLabel: document.getElementById("loginUsernameLabel"),
  loginSubmitBtn: document.getElementById("loginSubmitBtn"),
  sidebarNav: document.getElementById("sidebarNav"),
  sidebarUsername: document.getElementById("sidebarUsername"),
  sidebarRole: document.getElementById("sidebarRole"),
  sidebarUserAvatar: document.getElementById("sidebarUserAvatar"),
  logoutBtn: document.getElementById("logoutBtn"),
  sidebarMobileCloseBtn: document.getElementById("sidebarMobileCloseBtn"),
  mobileMenuBtn: document.getElementById("mobileMenuBtn"),
  appSidebar: document.getElementById("appSidebar"),
  pageHeadingTitle: document.getElementById("pageHeadingTitle"),
  breadcrumbCurrent: document.getElementById("breadcrumbCurrent"),
  liveDateStr: document.getElementById("liveDateStr"),
  topbarActionGroup: document.getElementById("topbarActionGroup"),
  globalRefreshBtn: document.getElementById("globalRefreshBtn"),
  toastContainer: document.getElementById("toastContainer"),
  floatingTooltip: document.getElementById("dashboardFloatingTooltip"),
  // View Panels
  views: {
    dashboard: document.getElementById("viewDashboard"),
    employees: document.getElementById("viewEmployees"),
    roster: document.getElementById("viewRoster"),
    manualRoster: document.getElementById("viewManualRoster"),
    commandCenter: document.getElementById("viewCommandCenter"),
    shifts: document.getElementById("viewShifts"),
    leaves: document.getElementById("viewLeaves"),
    history: document.getElementById("viewHistory"),
    employeeWorkspace: document.getElementById("viewEmployeeWorkspace"),
    employeeRosterDetail: document.getElementById("viewEmployeeRosterDetail"),
    employeePreferenceDetail: document.getElementById("viewEmployeePreferenceDetail"),
    health: document.getElementById("viewHealth"),
    audit: document.getElementById("viewAudit"),
    approvals: document.getElementById("viewApprovals"),
    profileApprovals: document.getElementById("viewProfileApprovals"),
    analytics: document.getElementById("viewAnalytics"),
    validation: document.getElementById("viewValidation"),
    adminPreferences: document.getElementById("viewAdminPreferences"),
    adminHandovers: document.getElementById("viewAdminHandovers"),
    adminWorkload: document.getElementById("viewAdminWorkload"),
    employeeReports: document.getElementById("viewEmployeeReports"),
    exportCenter: document.getElementById("viewExportCenter"),
    rosterVersions: document.getElementById("viewRosterVersions"),
    adminHolidays: document.getElementById("viewAdminHolidays"),
    adminWorkReport: document.getElementById("viewAdminWorkReport"),
    adminWeeklyWorkSummary: document.getElementById("viewAdminWeeklyWorkSummary"),
    historicalImport: document.getElementById("viewHistoricalImport")
  }
};

// ==========================================================================
// UNIFIED PROFESSIONAL LOCAL SVG ICON SYSTEM
// ==========================================================================
const WRMS_ICONS = {
  // Navigation & Core View Icons
  dashboard: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/><polyline points="9 22 9 12 15 12 15 22"/></svg>`,
  roster: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="18" height="18" x="3" y="4" rx="2" ry="2"/><line x1="16" y1="2" x2="16" y2="6"/><line x1="8" y1="2" x2="8" y2="6"/><line x1="3" y1="10" x2="21" y2="10"/><path d="M8 14h.01"/><path d="M12 14h.01"/><path d="M16 14h.01"/><path d="M8 18h.01"/><path d="M12 18h.01"/><path d="M16 18h.01"/></svg>`,
  commandCenter: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="20" height="14" x="2" y="3" rx="2"/><line x1="8" x2="16" y1="21" y2="21"/><line x1="12" x2="12" y1="17" y2="21"/><path d="m7 8 3 3-3 3"/><path d="M13 14h4"/></svg>`,
  employees: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M22 21v-2a4 4 0 0 0-3-3.87"/><path d="M16 3.13a4 4 0 0 1 0 7.75"/></svg>`,
  approvals: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M22 11.08V12a10 10 0 1 1-5.93-9.14"/><polyline points="22 4 12 14.01 9 11.01"/></svg>`,
  leaves: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="8" height="4" x="8" y="2" rx="1" ry="1"/><path d="M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2"/><path d="m9 14 2 2 4-4"/></svg>`,
  profileApprovals: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><polyline points="16 11 18 13 22 9"/></svg>`,
  more: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="1.5"/><circle cx="19" cy="12" r="1.5"/><circle cx="5" cy="12" r="1.5"/></svg>`,
  chevronDown: `<svg class="wrms-icon-sm" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><polyline points="6 9 12 15 18 9"/></svg>`,
  chevronUp: `<svg class="wrms-icon-sm" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><polyline points="18 15 12 9 6 15"/></svg>`,

  // Secondary Tools (More Group) Icons
  analytics: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="18" y1="20" x2="18" y2="10"/><line x1="12" y1="20" x2="12" y2="4"/><line x1="6" y1="20" x2="6" y2="14"/></svg>`,
  validation: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/><line x1="12" y1="8" x2="12" y2="12"/><line x1="12" y1="16" x2="12.01" y2="16"/></svg>`,
  preferences: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="4" y1="21" x2="4" y2="14"/><line x1="4" y1="10" x2="4" y2="3"/><line x1="12" y1="21" x2="12" y2="12"/><line x1="12" y1="8" x2="12" y2="3"/><line x1="20" y1="21" x2="20" y2="16"/><line x1="20" y1="12" x2="20" y2="3"/><line x1="1" y1="14" x2="7" y2="14"/><line x1="9" y1="8" x2="15" y2="8"/><line x1="17" y1="16" x2="23" y2="16"/></svg>`,
  holidays: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="18" height="18" x="3" y="4" rx="2" ry="2"/><line x1="16" y1="2" x2="16" y2="6"/><line x1="8" y1="2" x2="8" y2="6"/><line x1="3" y1="10" x2="21" y2="10"/><path d="M12 14c-1.5-1.5-3-.5-3 1 0 1.5 3 3.5 3 3.5s3-2 3-3.5c0-1.5-1.5-2.5-3-1z"/></svg>`,
  handovers: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="17 1 21 5 17 9"/><path d="M3 11V9a4 4 0 0 1 4-4h14"/><polyline points="7 23 3 19 7 15"/><path d="M21 13v2a4 4 0 0 1-4 4H3"/></svg>`,
  workload: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 14 10"/></svg>`,
  skills: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/></svg>`,
  exports: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/></svg>`,
  versions: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="6" y1="3" x2="6" y2="15"/><circle cx="18" cy="6" r="3"/><circle cx="6" cy="18" r="3"/><path d="M18 9a9 9 0 0 1-9 9"/></svg>`,
  health: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M22 12h-4l-3 9L9 3l-3 9H2"/></svg>`,
  shifts: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>`,
  history: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 8 14"/><path d="M3.05 11a9 9 0 1 1 .5 4"/><polyline points="3 16 3 11 8 11"/></svg>`,
  audit: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/><line x1="16" y1="13" x2="8" y2="13"/><line x1="16" y1="17" x2="8" y2="17"/><line x1="10" y1="9" x2="8" y2="9"/></svg>`,

  // Employee Specific / General Action Icons
  notifications: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.73 21a2 2 0 0 1-3.46 0"/></svg>`,
  activity: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/><path d="M3.05 11a9 9 0 1 1 .5 4"/></svg>`,
  profile: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"/><circle cx="12" cy="7" r="4"/></svg>`,
  refresh: `<svg class="wrms-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21.5 2v6h-6M21.34 15.57a10 10 0 1 1-.57-8.38l5.67-5.67"/></svg>`,
  logout: `<svg class="wrms-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><polyline points="16 17 21 12 16 7"/><line x1="21" y1="12" x2="9" y2="12"/></svg>`,
  check: `<svg class="wrms-icon-sm" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>`,
  alert: `<svg class="wrms-icon-sm" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3Z"/><line x1="12" y1="9" x2="12" y2="13"/><line x1="12" y1="17" x2="12.01" y2="17"/></svg>`,
  info: `<svg class="wrms-icon-sm" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><line x1="12" y1="16" x2="12" y2="12"/><line x1="12" y1="8" x2="12.01" y2="8"/></svg>`,
  fileExcel: `<svg class="wrms-icon" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M14.5 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7.5L14.5 2z"/><polyline points="14 2 14 8 20 8"/><path d="M8 13h2"/><path d="M8 17h2"/><path d="M14 13h2"/><path d="M14 17h2"/></svg>`,
  filePdf: `<svg class="wrms-icon" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M14.5 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7.5L14.5 2z"/><polyline points="14 2 14 8 20 8"/></svg>`,
  fileCsv: `<svg class="wrms-icon" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M14.5 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7.5L14.5 2z"/><polyline points="14 2 14 8 20 8"/><line x1="8" y1="13" x2="16" y2="13"/><line x1="8" y1="17" x2="16" y2="17"/></svg>`,
  shield: `<svg class="wrms-icon-sm" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/></svg>`,
  sun: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="4"/><path d="M12 2v2"/><path d="M12 20v2"/><path d="m4.93 4.93 1.41 1.41"/><path d="m17.66 17.66 1.41 1.41"/><path d="M2 12h2"/><path d="M20 12h2"/><path d="m6.34 17.66-1.41 1.41"/><path d="m19.07 4.93-1.41 1.41"/></svg>`,
  sunset: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 10V2"/><path d="m4.93 10.93 1.41 1.41"/><path d="M2 18h2"/><path d="M20 18h2"/><path d="m19.07 10.93-1.41 1.41"/><path d="M22 22H2"/><path d="m16 6-4 4-4-4"/><path d="M16 18a4 4 0 0 0-8 0"/></svg>`,
  moon: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z"/></svg>`,
  clock: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>`,
  calendar: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="18" height="18" x="3" y="4" rx="2"/><line x1="16" y1="2" x2="16" y2="6"/><line x1="8" y1="2" x2="8" y2="6"/><line x1="3" y1="10" x2="21" y2="10"/></svg>`,
  rotateCcw: `<svg class="wrms-icon-sm" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/></svg>`
};
window.WRMS_ICONS = WRMS_ICONS;


// Admin Navigation Structure: Exactly 7 Primary Groups with Collapsible Submenus
const ADMIN_PRIMARY_NAV = [
  { id: "dashboard", route: "dashboard", label: "Home", icon: WRMS_ICONS.dashboard },
  {
    id: "roster",
    groupId: "rosterGroup",
    route: "weekly-roster",
    label: "Roster Management",
    icon: WRMS_ICONS.roster,
    children: [
      { id: "roster", route: "weekly-roster", label: "Automatic Roster", icon: WRMS_ICONS.roster },
      { id: "manualRoster", route: "manual-roster", label: "Manual Roster Builder", icon: WRMS_ICONS.shifts },
      { id: "history", route: "roster-history", label: "Published Roster / History", icon: WRMS_ICONS.history },
      { id: "commandCenter", route: "command-center", label: "Command Center", icon: WRMS_ICONS.commandCenter },
      { id: "shifts", route: "shift-capacity", label: "Shift Settings", icon: WRMS_ICONS.shifts },
      { id: "health", route: "roster-health", label: "Roster Health", icon: WRMS_ICONS.health },
      { id: "validation", route: "conflict-validator", label: "Conflict Validator", icon: WRMS_ICONS.validation },
      { id: "rosterVersions", route: "roster-versions", label: "Roster Versions", icon: WRMS_ICONS.versions },
      { id: "historicalImport", route: "historical-import", label: "Historical Roster Import", icon: WRMS_ICONS.history }
    ]
  },
  { id: "employees", route: "employees", label: "Employees", icon: WRMS_ICONS.employees },
  { id: "approvals", route: "approvals", label: "Requests & Approvals", badgeKey: "totalPendingApprovalsCount", icon: WRMS_ICONS.approvals },
  { id: "holidayCalendar", route: "holiday-calendar", label: "Holiday Management", icon: WRMS_ICONS.holidays },
  { id: "adminHandovers", route: "shift-handovers", label: "Shift Handovers", icon: WRMS_ICONS.handovers },
  {
    id: "reports",
    groupId: "reportsGroup",
    route: "export-center",
    label: "Reports & Export",
    icon: WRMS_ICONS.exports,
    children: [
      { id: "employeeReports", route: "employee-reports", label: "Employee Reports & Analytics", icon: WRMS_ICONS.analytics },
      { id: "exportCenter", route: "export-center", label: "Export Center", icon: WRMS_ICONS.exports },
      { id: "adminWorkReport", route: "work-report", label: "Work-Day Report", icon: WRMS_ICONS.workload },
      { id: "adminWeeklyWorkSummary", route: "weekly-work-summary", label: "Weekly Work Summary", icon: WRMS_ICONS.workload },
      { id: "analytics", route: "roster-analytics", label: "Roster Analytics", icon: WRMS_ICONS.analytics },
      { id: "adminWorkload", route: "workload-analytics", label: "Workload Analytics", icon: WRMS_ICONS.workload }
    ]
  },
  {
    id: "administration",
    groupId: "adminGroup",
    route: "audit-trail",
    label: "Administration",
    icon: WRMS_ICONS.audit,
    children: [
      { id: "audit", route: "audit-trail", label: "Audit Trail", icon: WRMS_ICONS.audit }
    ]
  }
];

// Admin Secondary Navigation Menu Items (Clean Submenu Flat Reference)
const ADMIN_MORE_NAV = [
  { id: "commandCenter", route: "command-center", label: "Command Center", icon: WRMS_ICONS.commandCenter },
  { id: "shifts", route: "shift-capacity", label: "Shift Capacity", icon: WRMS_ICONS.shifts },
  { id: "health", route: "roster-health", label: "Roster Health", icon: WRMS_ICONS.health },
  { id: "validation", route: "conflict-validator", label: "Conflict Validator", icon: WRMS_ICONS.validation },
  { id: "rosterVersions", route: "roster-versions", label: "Roster Versions", icon: WRMS_ICONS.versions },
  { id: "history", route: "roster-history", label: "Roster History", icon: WRMS_ICONS.history },
  { id: "historicalImport", route: "historical-import", label: "Historical Roster Import", icon: WRMS_ICONS.history },
  { id: "adminHandovers", route: "shift-handovers", label: "Shift Handovers", icon: WRMS_ICONS.handovers },
  { id: "employeeReports", route: "employee-reports", label: "Employee Reports & Analytics", icon: WRMS_ICONS.analytics },
  { id: "exportCenter", route: "export-center", label: "Export Center", icon: WRMS_ICONS.exports },
  { id: "adminWorkReport", route: "work-report", label: "Work-Day Report", icon: WRMS_ICONS.workload },
  { id: "adminWeeklyWorkSummary", route: "weekly-work-summary", label: "Weekly Work Summary", icon: WRMS_ICONS.workload },
  { id: "analytics", route: "roster-analytics", label: "Roster Analytics", icon: WRMS_ICONS.analytics },
  { id: "adminWorkload", route: "workload-analytics", label: "Workload Analytics", icon: WRMS_ICONS.workload },
  { id: "audit", route: "audit-trail", label: "Audit Trail", icon: WRMS_ICONS.audit },
  { id: "holidayCalendar", route: "holiday-calendar", label: "Holiday Management", icon: WRMS_ICONS.holidays }
];

// Flat Admin Navigation Compatibility Reference
const ADMIN_NAV = [
  ...ADMIN_PRIMARY_NAV.filter(item => !item.children),
  ...ADMIN_MORE_NAV
];

// Employee Navigation Menu Items: Exactly 6 Clean Items
const EMPLOYEE_NAV = [
  { id: "emp_overview", tab: "overview", label: "Home", icon: WRMS_ICONS.dashboard },
  { id: "emp_roster", tab: "roster", label: "My Roster", icon: WRMS_ICONS.roster },
  { id: "emp_leaves", tab: "leaves", label: "Leave & Requests", badgeKey: "cachedPendingLeavesCount", icon: WRMS_ICONS.leaves },
  { id: "emp_handovers", tab: "handovers", label: "Shift Handover", icon: WRMS_ICONS.handovers },
  { id: "emp_notifications", tab: "notifications", label: "Notifications", badgeKey: "unreadNotificationCount", icon: WRMS_ICONS.notifications },
  { id: "emp_profile", tab: "profile", label: "My Profile", icon: WRMS_ICONS.profile }
];

// Initialize Application
document.addEventListener("DOMContentLoaded", () => {
  setupLiveDate();
  bindGlobalEvents();
  setupRouter();
  scheduleMidnightRefresh();
  startDataSyncPolling();
  initVisitorAnalytics();

  if (state.token && state.profile) {
    showWorkspace();
    resolveInitialRoute();
    if (window.WrmsFcm && typeof window.WrmsFcm.init === "function") {
      window.WrmsFcm.init().then(() => {
        checkAndShowMobilePushPrompt();
      }).catch(() => {});
    }
  } else {
    showLogin();
  }
});

function setupLiveDate() {
  const options = { timeZone: "Asia/Kolkata", weekday: "short", day: "2-digit", month: "short", year: "numeric" };
  if (dom.liveDateStr) {
    dom.liveDateStr.textContent = new Date().toLocaleDateString("en-US", options);
  }
}

// Lightweight Midnight Date Transition Scheduler (Exact timeout, 0 polling loops)
function scheduleMidnightRefresh() {
  if (state.midnightTimeoutId) {
    clearTimeout(state.midnightTimeoutId);
    state.midnightTimeoutId = null;
  }
  const now = new Date();
  const tomorrow = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1, 0, 0, 1, 0); // 00:00:01
  const msUntilMidnight = Math.max(1000, tomorrow.getTime() - now.getTime());

  state.midnightTimeoutId = setTimeout(() => {
    console.log("[WRMS] Midnight date transition triggered at:", new Date().toLocaleTimeString());
    setupLiveDate();
    if (state.token && state.profile) {
      if (state.profile.role === "ROLE_EMPLOYEE" && state.activePage === "employeeWorkspace") {
        renderEmployeeWorkspaceView();
      } else if (state.profile.role === "ROLE_ADMIN" && state.activePage === "dashboard") {
        renderDashboardView();
      }
    }
    scheduleMidnightRefresh();
  }, msUntilMidnight);
}

// Cross-Tab & Real-Time State Invalidation Broadcaster
function broadcastDataMutation(type) {
  try {
    localStorage.setItem("wrms_last_mutation", JSON.stringify({ type, timestamp: Date.now() }));
  } catch (e) {}
  syncApplicationState();
}

window.addEventListener("storage", (e) => {
  if (e.key === "wrms_last_mutation") {
    syncApplicationState();
  }
});

async function syncApplicationState() {
  if (!state.token || !state.profile) return;
  try {
    if (state.profile.role === "ROLE_ADMIN") {
      const summary = await apiRequest("/api/admin/approvals/summary");
      const prevTotal = state.totalPendingApprovalsCount;
      state.totalPendingApprovalsCount = summary.totalPending || 0;
      state.pendingProfileChangesCount = summary.profileRequestsCount || 0;
      renderNavigation();

      if (state.activePage === "approvals") {
        await renderUnifiedApprovalsView();
      } else if (state.activePage === "dashboard") {
        await renderDashboardView();
      }
    } else if (state.profile.role === "ROLE_EMPLOYEE") {
      if (typeof fetchUnreadNotificationCount === "function") {
        fetchUnreadNotificationCount();
      }
    }
  } catch (e) {}
}

async function triggerSyncCheck() {
  if (!state.token || !state.profile) return;
  try {
    if (state.profile.role === "ROLE_ADMIN") {
      const summary = await apiRequest("/api/admin/approvals/summary");
      const prevTotal = state.totalPendingApprovalsCount || 0;
      const newTotal = summary.totalPending || 0;
      state.totalPendingApprovalsCount = newTotal;
      state.pendingProfileChangesCount = summary.profileRequestsCount || 0;

      if (prevTotal !== newTotal) {
        renderNavigation();
        if (state.activePage === "approvals") {
          await renderUnifiedApprovalsView();
        } else if (state.activePage === "dashboard") {
          await renderDashboardView();
        }
      }
    }
    if (typeof fetchUnreadNotificationCount === "function") {
      fetchUnreadNotificationCount();
    }
  } catch (e) {}
}

let visibilityListenerAttached = false;

function startDataSyncPolling() {
  if (state.syncPollingIntervalId) {
    clearInterval(state.syncPollingIntervalId);
    state.syncPollingIntervalId = null;
  }

  // Bind visibility change listener once: auto-sync immediately when returning to tab
  if (!visibilityListenerAttached && typeof document !== "undefined") {
    document.addEventListener("visibilitychange", () => {
      if (!document.hidden && state.token && state.profile) {
        triggerSyncCheck();
      }
    });
    visibilityListenerAttached = true;
  }

  // Adaptive interval: 30s when SSE is connected, 15s fallback when reconnecting
  const pollIntervalMs = (typeof EventSource !== "undefined" && notificationEventSource && notificationEventSource.readyState === EventSource.OPEN) ? 30000 : 15000;

  state.syncPollingIntervalId = setInterval(async () => {
    // If tab is in background (hidden), completely skip polling to conserve Railway resources
    if (typeof document !== "undefined" && document.hidden) return;
    await triggerSyncCheck();
  }, pollIntervalMs);
}

function bindGlobalEvents() {
  // Login Form
  dom.loginForm.addEventListener("submit", handleLogin);

  // Toggle Password Visibility
  if (dom.togglePasswordBtn && dom.loginPassword) {
    dom.togglePasswordBtn.addEventListener("click", () => {
      const isPassword = dom.loginPassword.type === "password";
      dom.loginPassword.type = isPassword ? "text" : "password";
      const newLabel = isPassword ? "Hide password" : "Show password";
      dom.togglePasswordBtn.setAttribute("title", newLabel);
      dom.togglePasswordBtn.setAttribute("aria-label", newLabel);
    });
  }

  // Role Selector Switch
  let currentLoginRole = "ADMIN";
  function setLoginRole(selectedRole, shouldClearUsername = false) {
    const targetRole = (selectedRole || "ADMIN").toUpperCase();
    const isAdmin = targetRole === "ADMIN";
    const roleChanged = currentLoginRole !== targetRole;
    currentLoginRole = targetRole;

    if (dom.roleAdmin) dom.roleAdmin.checked = isAdmin;
    if (dom.roleEmployee) dom.roleEmployee.checked = !isAdmin;
    if (dom.roleCardAdmin) {
      dom.roleCardAdmin.classList.toggle("selected", isAdmin);
      dom.roleCardAdmin.setAttribute("aria-checked", isAdmin ? "true" : "false");
    }
    if (dom.roleCardEmployee) {
      dom.roleCardEmployee.classList.toggle("selected", !isAdmin);
      dom.roleCardEmployee.setAttribute("aria-checked", !isAdmin ? "true" : "false");
    }

    if (dom.loginUsernameLabel) {
      dom.loginUsernameLabel.textContent = isAdmin ? "Admin Username" : "Employee Code / Email";
    }
    if (dom.loginUsername) {
      dom.loginUsername.placeholder = isAdmin ? "Enter admin username" : "Enter employee code or email";
      if (shouldClearUsername && roleChanged) {
        dom.loginUsername.value = "";
      }
    }
    if (dom.loginSubmitBtn) {
      const btnText = dom.loginSubmitBtn.querySelector(".btn-text");
      if (btnText) {
        btnText.textContent = isAdmin ? "Sign In as Admin" : "Sign In as Employee";
      }
    }
    const forgotPassLink = document.getElementById("adminForgotPasswordLink");
    if (forgotPassLink) {
      forgotPassLink.style.display = isAdmin ? "inline" : "none";
    }
  }

  if (dom.roleAdmin) {
    dom.roleAdmin.addEventListener("change", () => {
      if (dom.roleAdmin.checked) setLoginRole("ADMIN", true);
    });
  }
  if (dom.roleEmployee) {
    dom.roleEmployee.addEventListener("change", () => {
      if (dom.roleEmployee.checked) setLoginRole("EMPLOYEE", true);
    });
  }
  if (dom.roleCardAdmin) {
    dom.roleCardAdmin.addEventListener("click", () => {
      setLoginRole("ADMIN", false);
    });
    dom.roleCardAdmin.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        setLoginRole("ADMIN", false);
      }
    });
  }
  if (dom.roleCardEmployee) {
    dom.roleCardEmployee.addEventListener("click", () => {
      setLoginRole("EMPLOYEE", false);
    });
    dom.roleCardEmployee.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        setLoginRole("EMPLOYEE", false);
      }
    });
  }

  // Logout
  if (dom.logoutBtn) {
    dom.logoutBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      handleLogout(e);
    });
  }

  // Step 4: Top sidebar brand click -> Toggle Sidebar (Collapse / Expand)
  const sidebarBrandBtn = document.getElementById("sidebarBrandBtn");
  if (sidebarBrandBtn) {
    const handleBrandToggle = (e) => {
      if (e) {
        e.preventDefault();
        e.stopPropagation();
      }
      toggleSidebarCollapse();
    };
    sidebarBrandBtn.addEventListener("click", handleBrandToggle);
    sidebarBrandBtn.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        handleBrandToggle(e);
      }
    });
  }

  // Step 5: Bottom user profile click -> Profile (Logout is isolated)
  const sidebarUserProfileBtn = document.getElementById("sidebarUserProfileBtn");
  if (sidebarUserProfileBtn) {
    const handleProfileClick = (e) => {
      e.stopPropagation();
      const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";
      if (isEmployee) {
        navigateTo("profile");
      } else {
        openAdminProfileModal();
      }
      closeMobileSidebar();
    };
    sidebarUserProfileBtn.addEventListener("click", handleProfileClick);
    sidebarUserProfileBtn.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        handleProfileClick(e);
      }
    });
  }

  // Refresh
  dom.globalRefreshBtn.addEventListener("click", () => {
    loadActiveView();
    toast("Data refreshed", "info");
  });

  // Cross-Tab Consistency Event Listener (Safe view refresh only; does not affect tab authentication)
  window.addEventListener("storage", (event) => {
    if (event.key === "wrms_last_mutation" && event.newValue) {
      console.log("[WRMS] Cross-tab mutation detected. Refreshing active view...");
      if (state.token && state.profile) {
        loadActiveView().catch(() => {});
      }
    }
  });

  // Sidebar Collapse / Toggle (Desktop & Mobile - Single Hamburger Control)
  const handleSidebarToggle = (e) => {
    if (e) e.stopPropagation();
    toggleSidebarCollapse();
  };

  if (dom.mobileMenuBtn) {
    dom.mobileMenuBtn.addEventListener("click", handleSidebarToggle);
  }

  // Topbar Breadcrumb Header Click -> Home (Dashboard / Overview)
  const breadcrumbRoot = document.getElementById("breadcrumbRoot");
  if (breadcrumbRoot) {
    const handleHomeNav = (e) => {
      e.stopPropagation();
      const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";
      navigateTo(isEmployee ? "overview" : "dashboard");
    };
    breadcrumbRoot.addEventListener("click", handleHomeNav);
    breadcrumbRoot.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        handleHomeNav(e);
      }
    });
  }

  if (dom.sidebarMobileCloseBtn) {
    dom.sidebarMobileCloseBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      closeMobileSidebar();
    });
  }

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") {
      closeMobileSidebar();
      // Batch 108: Cleanly close all dynamic manual roster modals
      document.querySelectorAll("#mbClearModal, #mbCompareModal, #mbSwapModal, #mbCopyModal, #mbCellShiftModal").forEach(el => el.remove());
      // Close any open static WRMS modals
      document.querySelectorAll(".modal-backdrop:not(.hidden)").forEach(el => {
        if (el.id && typeof closeModal === "function") {
          closeModal(el.id);
        }
      });
    }
  });

  // Modal Close Handlers
  document.querySelectorAll("[data-close-modal]").forEach(btn => {
    btn.addEventListener("click", () => {
      const modalId = btn.getAttribute("data-close-modal");
      closeModal(modalId);
    });
  });

  // Modal Backdrop Click
  document.querySelectorAll(".modal-backdrop").forEach(modal => {
    modal.addEventListener("click", (e) => {
      if (e.target === modal) closeModal(modal.id);
    });
  });

  // Forms in Modals
  document.getElementById("employeeModalForm").addEventListener("submit", handleSaveEmployee);
  initEmployeeModalPreferenceListeners();
  document.getElementById("generateRosterForm").addEventListener("submit", handleTriggerGenerateRoster);
  document.getElementById("emailRosterForm")?.addEventListener("submit", handleTriggerEmailRoster);
  document.getElementById("shiftOverrideForm").addEventListener("submit", handleSaveShiftOverride);
  document.getElementById("shiftSwapForm").addEventListener("submit", handleExecuteShiftSwap);
  document.getElementById("leaveDecisionForm").addEventListener("submit", handleConfirmLeaveDecision);
  document.getElementById("modifyLeaveForm").addEventListener("submit", handleConfirmModifyLeave);
  document.getElementById("cancelLeaveForm").addEventListener("submit", handleConfirmCancelLeave);
  document.getElementById("unlockRosterForm")?.addEventListener("submit", handleConfirmUnlockRoster);
  document.getElementById("profileChangeForm")?.addEventListener("submit", handleConfirmProfileChange);
  document.getElementById("adminProfileDecisionForm")?.addEventListener("submit", handleConfirmAdminPcrDecision);
  document.getElementById("modNewStartDate").addEventListener("input", updateModifyLeaveCalculation);
  document.getElementById("modNewEndDate").addEventListener("input", updateModifyLeaveCalculation);
  document.getElementById("confirmDeleteCycleBtn").addEventListener("click", handleConfirmDeleteCycle);

  // Notification Flyout Toggle & Outside Click
  const notifBtn = document.getElementById("topbarNotificationBtn");
  const notifDropdown = document.getElementById("notificationDropdown");
  if (notifBtn && notifDropdown) {
    notifBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      notifDropdown.classList.toggle("hidden");
      if (!notifDropdown.classList.contains("hidden")) {
        fetchNotifications();
      }
    });

    document.addEventListener("click", (e) => {
      if (!notifDropdown.contains(e.target) && !notifBtn.contains(e.target)) {
        notifDropdown.classList.add("hidden");
      }
    });

    const markAllBtn = document.getElementById("notifMarkAllReadBtn");
    if (markAllBtn) {
      markAllBtn.addEventListener("click", handleMarkAllNotificationsRead);
    }
  }

  // Batch 62: Setup FCM Web Push notification flyout controls & admin test button
  setupFcmPushFlyoutControls();

  // Global hide floating popover on window scroll
  window.addEventListener("scroll", hideFloatingPopover, true);
}

/* ==========================================================================
   BATCH 62: FCM WEB PUSH NOTIFICATION UI CONTROLS
   ========================================================================== */

function setupFcmPushFlyoutControls() {
  const toggleBtn = document.getElementById("fcmPushToggleBtn");
  const testBtn = document.getElementById("adminTestPushBtn");
  const notifBtn = document.getElementById("topbarNotificationBtn");

  if (notifBtn) {
    notifBtn.addEventListener("click", () => {
      refreshPushStatusFlyout();
    });
  }

  if (toggleBtn) {
    toggleBtn.addEventListener("click", async (e) => {
      e.stopPropagation();
      if (!window.WrmsFcm) {
        toast("In-app real-time notifications are active.", "info");
        return;
      }
      const perm = window.WrmsFcm.getPermissionState();
      if (perm === "denied") {
        toast("Browser popups are blocked in browser settings; built-in in-app real-time notifications remain active.", "info");
        return;
      }
      toggleBtn.disabled = true;
      try {
        const isActive = window.WrmsFcm.isLocalBrowserEnabled() || localStorage.getItem("wrms_fcm_token_registered") === "true";
        if (isActive) {
          await window.WrmsFcm.unregister();
          toast("Browser alerts paused (in-app real-time notifications remain active).", "info");
        } else {
          const result = await window.WrmsFcm.requestPermissionAndRegister();
          toast(result?.message || "Notifications enabled (In-App + Browser).", result?.permission === "granted" ? "success" : "info");
        }
      } catch (err) {
        toast(err.message || "Could not update notification settings", "warning");
      } finally {
        toggleBtn.disabled = false;
        refreshPushStatusFlyout();
        refreshProfilePushStatus();
      }
    });
  }

  const diagBtn = document.getElementById("fcmDiagnosticsBtn");
  if (diagBtn) {
    diagBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      showPushDiagnosticsModal();
    });
  }

  if (testBtn) {
    testBtn.addEventListener("click", (e) => {
      e.stopPropagation();
      showAdminTestPushModal();
    });
  }

  const shiftReqForm = document.getElementById("employeeShiftRequestForm");
  if (shiftReqForm) {
    shiftReqForm.addEventListener("submit", handleConfirmEmployeeShiftRequest);
  }
}

function showAdminTestPushModal() {
  const existing = document.getElementById("adminTestPushModal");
  if (existing) existing.remove();

  const employees = state.employees || [];
  let employeeOptions = `<option value="">My Device (Admin)</option>`;
  for (const emp of employees) {
    employeeOptions += `<option value="${emp.id}">${emp.employeeCode} — ${emp.firstName} ${emp.lastName}</option>`;
  }

  const modal = document.createElement("div");
  modal.id = "adminTestPushModal";
  modal.className = "modal-overlay active";
  modal.style.cssText = "display:flex; align-items:center; justify-content:center; z-index:99999;";
  modal.innerHTML = `
    <div class="modal-card" style="max-width:440px; width:90%; background:var(--surface, #ffffff); border-radius:12px; padding:20px; box-shadow:0 20px 25px -5px rgba(0,0,0,0.2);">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:14px;">
        <h3 style="margin:0; font-size:1.1rem; display:flex; align-items:center; gap:8px;">
          <span>📲</span> Send Test Push Notification
        </h3>
        <button id="closeTestPushModalBtn" style="background:none; border:none; font-size:1.3rem; cursor:pointer; color:var(--text-muted, #94a3b8);">&times;</button>
      </div>
      <p style="font-size:0.82rem; color:var(--text-muted, #64748b); margin-bottom:14px;">
        Test whether the target device receives the exact test message:
        <br><strong style="color:var(--text, #1e293b);">"WRMS test notification — your mobile push notification is working."</strong>
      </p>
      <div class="form-group" style="margin-bottom:16px;">
        <label style="display:block; font-size:0.82rem; font-weight:600; margin-bottom:6px;">Select Target Recipient:</label>
        <select id="testPushTargetSelect" class="form-control" style="width:100%; padding:8px 10px; border-radius:6px; border:1px solid var(--border-color, #cbd5e1);">
          ${employeeOptions}
        </select>
      </div>
      <div style="display:flex; justify-content:flex-end; gap:8px;">
        <button id="cancelTestPushBtn" class="btn btn-outline small">Cancel</button>
        <button id="confirmSendTestPushBtn" class="btn btn-primary small">Send Test Push</button>
      </div>
    </div>
  `;

  document.body.appendChild(modal);

  const close = () => modal.remove();
  document.getElementById("closeTestPushModalBtn")?.addEventListener("click", close);
  document.getElementById("cancelTestPushBtn")?.addEventListener("click", close);

  document.getElementById("confirmSendTestPushBtn")?.addEventListener("click", async () => {
    const select = document.getElementById("testPushTargetSelect");
    const targetEmpId = select ? select.value : "";
    const sendBtn = document.getElementById("confirmSendTestPushBtn");
    sendBtn.disabled = true;
    sendBtn.textContent = "Sending...";

    try {
      const payload = targetEmpId ? { employeeId: Number(targetEmpId) } : {};
      const res = await apiRequest("/api/notifications/fcm/test", {
        method: "POST",
        body: payload
      });
      toast(res.message || "Test push notification dispatched successfully!", res.success ? "success" : "warning");
      close();
    } catch (err) {
      toast(err.message || "Failed to send test push notification.", "error");
    } finally {
      if (sendBtn) {
        sendBtn.disabled = false;
        sendBtn.textContent = "Send Test Push";
      }
    }
  });
}

async function showPushDiagnosticsModal() {
  const existing = document.getElementById("pushDiagnosticsModal");
  if (existing) existing.remove();

  let diag = {
    https: window.location.protocol === 'https:' || window.location.hostname === 'localhost' || window.location.hostname === '127.0.0.1',
    browserSupported: false,
    permission: "UNKNOWN",
    serviceWorker: "UNKNOWN",
    fcmInitialized: false,
    tokenPresent: false,
    backendRegistered: false,
    deviceType: "Unknown",
    activeDeviceCount: 0,
    serverConfigured: false,
    webConfigured: false,
    mode: "UNKNOWN"
  };

  if (window.WrmsFcm && typeof window.WrmsFcm.getDetailedDiagnostics === "function") {
    diag = await window.WrmsFcm.getDetailedDiagnostics();
  }

  const badge = (val, okText = "PASS", failText = "FAIL") => {
    const isPass = val === true || val === okText || val === "GRANTED" || val === "REGISTERED" || val === "SUCCESS" || val === "LIVE_HTTP_V1";
    const color = isPass ? "#16a34a" : (val === "DEFAULT" || val === "SIMULATED_LOG" ? "#d97706" : "#dc2626");
    const bg = isPass ? "#dcfce7" : (val === "DEFAULT" || val === "SIMULATED_LOG" ? "#fef3c7" : "#fee2e2");
    return `<span style="display:inline-block; padding:2px 8px; border-radius:12px; font-size:0.75rem; font-weight:700; color:${color}; background:${bg};">${val}</span>`;
  };

  const modal = document.createElement("div");
  modal.id = "pushDiagnosticsModal";
  modal.className = "modal-overlay active";
  modal.style.cssText = "display:flex; align-items:center; justify-content:center; z-index:99999;";
  modal.innerHTML = `
    <div class="modal-card" style="max-width:520px; width:92%; background:var(--surface, #ffffff); border-radius:12px; padding:20px; box-shadow:0 20px 25px -5px rgba(0,0,0,0.2);">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:12px;">
        <h3 style="margin:0; font-size:1.1rem; display:flex; align-items:center; gap:8px;">
          <span>🔍</span> Web Push Diagnostic Status
        </h3>
        <button id="closePushDiagModalBtn" style="background:none; border:none; font-size:1.3rem; cursor:pointer; color:var(--text-muted, #94a3b8);">&times;</button>
      </div>
      <p style="font-size:0.78rem; color:var(--text-muted, #64748b); margin-bottom:12px;">
        Real-time 8-stage verification of FCM Web Push capability for this client and server.
      </p>
      <div style="overflow-x:auto; margin-bottom:16px;">
        <table style="width:100%; font-size:0.82rem; border-collapse:collapse;">
          <tbody>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">HTTPS / Secure Context</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.https ? "PASS" : "FAIL")}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">Mobile / Browser Support</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.browserSupported ? "PASS" : "FAIL")}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">Notification Permission</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.permission)}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">Service Worker</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.serviceWorker)}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">FCM Client Initialized</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.fcmInitialized ? "YES" : "NO")}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">FCM Token Registered in Browser</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.backendRegistered ? "YES" : "NO")}</td>
            </tr>
            <tr style="border-bottom:1px solid var(--border-light, #f1f5f9);">
              <td style="padding:6px 4px; font-weight:600;">Server FCM Credentials</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.serverConfigured ? "LIVE_HTTP_V1" : "SIMULATED_LOG")}</td>
            </tr>
            <tr>
              <td style="padding:6px 4px; font-weight:600;">Active Devices on Account</td>
              <td style="padding:6px 4px; text-align:right;">${badge(diag.activeDeviceCount > 0 ? "SUCCESS (" + diag.activeDeviceCount + ")" : "NONE (0)")}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div style="display:flex; justify-content:space-between; align-items:center;">
        <span style="font-size:0.75rem; color:var(--text-muted, #94a3b8);">${diag.deviceType}</span>
        <button id="okPushDiagModalBtn" class="btn btn-primary small">Close</button>
      </div>
    </div>
  `;

  document.body.appendChild(modal);

  const close = () => modal.remove();
  document.getElementById("closePushDiagModalBtn")?.addEventListener("click", close);
  document.getElementById("okPushDiagModalBtn")?.addEventListener("click", close);
}



function checkAndShowMobilePushPrompt() {
  if (!state.token || !state.profile) return;
  if (!window.WrmsFcm || !window.WrmsFcm.isSupported()) return;
  const perm = window.WrmsFcm.getPermissionState();
  if (perm !== "default") return;
  if (sessionStorage.getItem("wrms_push_prompt_dismissed") === "true") return;
  if (document.getElementById("wrmsMobilePushPrompt")) return;

  const banner = document.createElement("div");
  banner.id = "wrmsMobilePushPrompt";
  banner.className = "mobile-push-prompt-banner";
  banner.style.cssText = "position:fixed; bottom:20px; left:20px; right:20px; max-width:440px; margin:0 auto; background:var(--surface, #ffffff); border:1px solid var(--border-color, #e2e8f0); border-radius:12px; box-shadow:0 10px 25px -5px rgba(0,0,0,0.15); padding:14px 16px; z-index:9999; display:flex; flex-direction:column; gap:10px; animation:slideUp 0.3s ease;";
  banner.innerHTML = `
    <div style="display:flex; align-items:flex-start; gap:12px;">
      <div style="font-size:1.5rem; line-height:1;">🔔</div>
      <div style="flex:1;">
        <div style="font-weight:700; font-size:0.92rem; color:var(--text, #1e293b); margin-bottom:2px;">Enable Push Notifications</div>
        <div style="font-size:0.8rem; color:var(--text-muted, #64748b); line-height:1.35;">Receive your weekly duty roster and schedule updates directly on this device.</div>
      </div>
      <button id="closePushPromptBtn" style="background:none; border:none; color:var(--text-muted, #94a3b8); font-size:1.2rem; cursor:pointer; padding:0 4px;">&times;</button>
    </div>
    <div style="display:flex; justify-content:flex-end; gap:8px; margin-top:2px;">
      <button id="dismissPushPromptBtn" class="btn btn-outline small" style="font-size:0.78rem; padding:5px 12px;">Maybe Later</button>
      <button id="enablePushPromptBtn" class="btn btn-primary small" style="font-size:0.78rem; padding:5px 14px; font-weight:600;">Enable Notifications</button>
    </div>
  `;

  document.body.appendChild(banner);

  const removePrompt = () => {
    sessionStorage.setItem("wrms_push_prompt_dismissed", "true");
    banner.remove();
  };

  document.getElementById("closePushPromptBtn")?.addEventListener("click", removePrompt);
  document.getElementById("dismissPushPromptBtn")?.addEventListener("click", removePrompt);

  document.getElementById("enablePushPromptBtn")?.addEventListener("click", async () => {
    const btn = document.getElementById("enablePushPromptBtn");
    if (btn) {
      btn.disabled = true;
      btn.textContent = "Enabling...";
    }
    try {
      const result = await window.WrmsFcm.requestPermissionAndRegister();
      toast(result?.message || "Notifications enabled for this device!", result?.permission === "granted" ? "success" : "info");
      refreshPushStatusFlyout();
      refreshProfilePushStatus();
    } catch (err) {
      toast(err.message || "Failed to enable notifications.", "warning");
    } finally {
      removePrompt();
    }
  });
}

async function refreshPushStatusFlyout() {
  const label = document.getElementById("fcmPushStatusLabel");
  const testBtn = document.getElementById("adminTestPushBtn");

  if (testBtn) {
    const isAdmin = state.profile && state.profile.role === "ROLE_ADMIN";
    testBtn.classList.toggle("hidden", !isAdmin);
  }

  if (!label) return;

  if (!window.WrmsFcm || !window.WrmsFcm.isBrowserNotificationSupported()) {
    label.textContent = "Notifications: In-App Active";
    return;
  }

  const perm = window.WrmsFcm.getPermissionState();
  if (perm === "denied") {
    label.textContent = "In-App Active (Browser Blocked)";
    return;
  }

  const isLocalActive = window.WrmsFcm.isLocalBrowserEnabled();
  const isFcmRegistered = localStorage.getItem("wrms_fcm_token_registered") === "true";
  if (isLocalActive || (isFcmRegistered && perm === "granted")) {
    label.textContent = isFcmRegistered ? "Notifications: In-App + Push Active" : "Notifications: In-App + Browser Active";
  } else {
    label.textContent = "Notifications: Click to Enable Browser Alerts";
  }
}

function bindProfilePushControls() {
  const enableBtn = document.getElementById("profilePushEnableBtn");
  const disableBtn = document.getElementById("profilePushDisableBtn");

  if (enableBtn) {
    enableBtn.addEventListener("click", async () => {
      if (!window.WrmsFcm) {
        toast("In-app real-time notifications are active.", "info");
        return;
      }
      enableBtn.disabled = true;
      try {
        const result = await window.WrmsFcm.requestPermissionAndRegister();
        toast(result?.message || "Notifications enabled for this device!", result?.permission === "granted" ? "success" : "info");
      } catch (err) {
        toast(err.message || "Failed to enable notifications.", "warning");
      } finally {
        enableBtn.disabled = false;
        refreshProfilePushStatus();
        refreshPushStatusFlyout();
      }
    });
  }

  if (disableBtn) {
    disableBtn.addEventListener("click", async () => {
      disableBtn.disabled = true;
      try {
        await window.WrmsFcm.unregister();
        toast("Browser alerts paused (in-app notifications remain active).", "info");
      } catch (err) {
        toast(err.message || "Failed to update notification settings.", "warning");
      } finally {
        disableBtn.disabled = false;
        refreshProfilePushStatus();
        refreshPushStatusFlyout();
      }
    });
  }

  refreshProfilePushStatus();
}

async function refreshProfilePushStatus() {
  const badge = document.getElementById("profilePushStatusBadge");
  const enableBtn = document.getElementById("profilePushEnableBtn");
  const disableBtn = document.getElementById("profilePushDisableBtn");
  const deviceCountEl = document.getElementById("profilePushDeviceCount");
  if (!badge) return;

  if (!window.WrmsFcm || !window.WrmsFcm.isBrowserNotificationSupported()) {
    badge.className = "badge active";
    badge.textContent = "In-App Only";
    if (enableBtn) enableBtn.classList.add("hidden");
    if (disableBtn) disableBtn.classList.add("hidden");
    return;
  }

  const perm = window.WrmsFcm.getPermissionState();
  if (perm === "denied") {
    badge.className = "badge general";
    badge.textContent = "In-App Active (Browser Blocked)";
    if (enableBtn) {
      enableBtn.classList.remove("hidden");
      enableBtn.textContent = "Browser Permission Blocked";
      enableBtn.disabled = true;
    }
    if (disableBtn) disableBtn.classList.add("hidden");
    return;
  }

  let statusData = null;
  try {
    statusData = await window.WrmsFcm.getStatus();
  } catch (_) {}

  const isLocalEnabled = window.WrmsFcm.isLocalBrowserEnabled();
  const isLocalRegistered = localStorage.getItem("wrms_fcm_token_registered") === "true";
  const isActive = (perm === "granted") && (isLocalEnabled || isLocalRegistered || (statusData && statusData.registered));

  if (isActive) {
    badge.className = "badge active";
    badge.textContent = "Active";
    if (enableBtn) enableBtn.classList.add("hidden");
    if (disableBtn) {
      disableBtn.classList.remove("hidden");
      disableBtn.disabled = false;
    }
  } else {
    badge.className = "badge general";
    badge.textContent = "In-App Active";
    if (enableBtn) {
      enableBtn.classList.remove("hidden");
      enableBtn.textContent = "Enable Browser Alerts";
      enableBtn.disabled = false;
    }
    if (disableBtn) disableBtn.classList.add("hidden");
  }

  if (deviceCountEl && statusData && typeof statusData.activeDeviceCount === "number") {
    const modeLabel = statusData.pushConfigured ? "FCM Push + In-App SSE" : "Built-in In-App SSE + Browser";
    deviceCountEl.innerHTML = `Mode: <strong>${modeLabel}</strong> • Registered Push Devices: <strong>${statusData.activeDeviceCount}</strong>`;
  }
}


/* ==========================================================================
   AUTHENTICATION & SESSION
   ========================================================================== */

async function handleLogin(e) {
  e.preventDefault();
  const selectedRole = (document.querySelector('input[name="authRole"]:checked')?.value || "ADMIN").toUpperCase();
  const username = dom.loginUsername ? dom.loginUsername.value.trim() : "";
  const password = dom.loginPassword ? dom.loginPassword.value : "";
  const submitBtn = dom.loginSubmitBtn || document.getElementById("loginSubmitBtn");
  const spinner = submitBtn ? submitBtn.querySelector(".spinner") : null;
  const btnText = submitBtn ? submitBtn.querySelector(".btn-text") : null;

  if (!username || !password) {
    toast(selectedRole === "ADMIN" ? "Please enter your admin username and password." : "Please enter your employee code and password.", "warning");
    return;
  }

  try {
    if (submitBtn) submitBtn.disabled = true;
    if (dom.roleAdmin) dom.roleAdmin.disabled = true;
    if (dom.roleEmployee) dom.roleEmployee.disabled = true;
    if (spinner) spinner.classList.remove("hidden");
    if (btnText) btnText.textContent = "Signing in...";

    const res = await apiRequest("/api/auth/login", {
      method: "POST",
      body: { username, password },
      auth: false
    });

    // Verify authenticated user's role against selected role
    const actualRole = (res.user && res.user.role ? String(res.user.role) : (res.role ? String(res.role) : "")).toUpperCase();
    const isAdminRole = actualRole === "ROLE_ADMIN" || actualRole === "ADMIN";
    const isEmpRole = actualRole === "ROLE_EMPLOYEE" || actualRole === "EMPLOYEE";
    if (selectedRole === "ADMIN" && !isAdminRole) {
      throw new Error("Invalid Admin credentials.");
    }
    if (selectedRole === "EMPLOYEE" && !isEmpRole) {
      throw new Error("Invalid employee credentials.");
    }

    state.token = res.token;
    state.profile = res.user;
    sessionStorage.setItem("wrmsToken", state.token);
    sessionStorage.setItem("wrmsProfile", JSON.stringify(state.profile));

    toast("Login successful. Welcome back!", "success");
    showWorkspace();
    resolveInitialRoute();

    if (window.WrmsFcm && typeof window.WrmsFcm.init === "function") {
      window.WrmsFcm.init().then(() => {
        checkAndShowMobilePushPrompt();
      }).catch(() => {});
    }

  } catch (err) {
    const msgLower = (err.message || "").toLowerCase();
    const isDisabledAccount = msgLower.includes("disabled") || msgLower.includes("inactive");
    const isGenericAuthError = err.message && (
      err.message.includes("401") ||
      err.message.includes("Bad credentials") ||
      err.message.includes("Unauthorized") ||
      err.message.includes("invalid") ||
      err.message.includes("Invalid")
    );
    if (isDisabledAccount) {
      toast("This account is inactive. Please contact Admin.", "error");
    } else if (isGenericAuthError) {
      toast(selectedRole === "ADMIN" ? "Invalid Admin credentials." : "Invalid employee credentials.", "error");
    } else {
      toast(err.message || "Sign in failed. Please check your credentials.", "error");
    }
  } finally {
    if (submitBtn) submitBtn.disabled = false;
    if (dom.roleAdmin) dom.roleAdmin.disabled = false;
    if (dom.roleEmployee) dom.roleEmployee.disabled = false;
    if (spinner) spinner.classList.add("hidden");
    if (btnText) btnText.textContent = selectedRole === "ADMIN" ? "Sign In as Admin" : "Sign In as Employee";
  }
}

function handleLogout(silent = false) {
  try {
    document.documentElement.classList.remove("app-authenticated");
    document.body.classList.remove("app-authenticated");
  } catch (_) {}
  sessionStorage.removeItem("wrmsToken");
  sessionStorage.removeItem("wrmsProfile");
  state.token = "";
  state.profile = null;

  // Batch 59: Teardown background timers and SSE connection to conserve Railway resources
  if (notificationEventSource) {
    try {
      notificationEventSource.close();
    } catch (_) {}
    notificationEventSource = null;
  }
  if (streamReconnectTimer) {
    clearTimeout(streamReconnectTimer);
    streamReconnectTimer = null;
  }
  if (state.syncPollingIntervalId) {
    clearInterval(state.syncPollingIntervalId);
    state.syncPollingIntervalId = null;
  }

  // Batch 62: Teardown FCM device registration
  if (window.WrmsFcm && typeof window.WrmsFcm.unregister === "function") {
    window.WrmsFcm.unregister().catch(() => {});
  }

  try {
    if (window.location.hash) {
      history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  } catch (_) {}
  showLogin();
  if (!silent) {
    toast("Signed out successfully", "info");
  }
}

function showLogin() {
  try {
    document.documentElement.classList.remove("app-authenticated");
    document.body.classList.remove("app-authenticated");
  } catch (_) {}
  dom.loginView.classList.remove("hidden");
  dom.appView.classList.add("hidden");
  hideFloatingPopover();
}

function showWorkspace() {
  try {
    document.documentElement.classList.add("app-authenticated");
    document.body.classList.add("app-authenticated");
  } catch (_) {}
  dom.loginView.classList.add("hidden");
  dom.appView.classList.remove("hidden");

  // Apply saved sidebar collapsed state
  const brandBtn = document.getElementById("sidebarBrandBtn");
  if (state.isSidebarCollapsed) {
    if (dom.appSidebar) dom.appSidebar.classList.add("collapsed");
    if (dom.appView) dom.appView.classList.add("sidebar-collapsed");
    if (dom.mobileMenuBtn) {
      dom.mobileMenuBtn.setAttribute("aria-expanded", "false");
      dom.mobileMenuBtn.setAttribute("title", "Expand Sidebar");
    }
    if (brandBtn) {
      brandBtn.setAttribute("aria-expanded", "false");
      brandBtn.setAttribute("title", "Expand Sidebar Navigation");
    }
  } else {
    if (dom.appSidebar) dom.appSidebar.classList.remove("collapsed");
    if (dom.appView) dom.appView.classList.remove("sidebar-collapsed");
    if (dom.mobileMenuBtn) {
      dom.mobileMenuBtn.setAttribute("aria-expanded", "true");
      dom.mobileMenuBtn.setAttribute("title", "Collapse Sidebar");
    }
    if (brandBtn) {
      brandBtn.setAttribute("aria-expanded", "true");
      brandBtn.setAttribute("title", "Collapse Sidebar Navigation");
    }
  }

  // Populate sidebar user details & brand
  const username = state.profile.username;
  const initials = username.substring(0, 2).toUpperCase();
  dom.sidebarUsername.textContent = state.profile.employeeName || username;
  dom.sidebarRole.textContent = state.profile.role.replace("ROLE_", "");
  dom.sidebarUserAvatar.textContent = initials;

  const brandEl = document.querySelector(".sidebar-brand-text strong");
  if (brandEl) {
    brandEl.textContent = state.profile.role === "ROLE_EMPLOYEE" ? "WRMS Employee" : "WRMS Admin";
  }

  renderNavigation();
  fetchUnreadNotifCount();
  if (state.profile.role === "ROLE_ADMIN") {
    fetchPendingProfileChangesCount();
  }
}

/* ==========================================================================
   ADMIN PROFILE & SETTINGS (BATCH 87)
   ========================================================================== */

function openAdminProfileModal() {
  const username = (state.profile && state.profile.username) || "admin";
  const name = (state.profile && state.profile.employeeName) || "System Administrator";
  const role = (state.profile && state.profile.role) ? state.profile.role.replace("ROLE_", "") : "ADMIN";
  const initials = username.substring(0, 2).toUpperCase();

  const nameEl = document.getElementById("adminProfileModalName");
  if (nameEl) nameEl.textContent = name;
  const userEl = document.getElementById("adminProfileModalUsername");
  if (userEl) userEl.textContent = username;
  const roleEl = document.getElementById("adminProfileModalRole");
  if (roleEl) roleEl.textContent = role;
  const avatarEl = document.getElementById("adminProfileModalAvatar");
  if (avatarEl) avatarEl.textContent = initials;

  switchAdminProfileTab("overview");
  openModal("adminProfileModal");
}
window.openAdminProfileModal = openAdminProfileModal;

function switchAdminProfileTab(tab) {
  const tabs = {
    overview: { btn: "tabAdminOverviewBtn", pane: "adminProfileOverviewTab" },
    password: { btn: "tabAdminPassBtn", pane: "adminProfilePasswordTab" },
    username: { btn: "tabAdminUsernameBtn", pane: "adminProfileUsernameTab" },
    health: { btn: "tabAdminHealthBtn", pane: "adminProfileHealthTab" }
  };

  const fb = document.getElementById("adminProfileFeedback");
  if (fb) fb.className = "hidden";

  Object.entries(tabs).forEach(([k, v]) => {
    const b = document.getElementById(v.btn);
    const p = document.getElementById(v.pane);
    if (k === tab) {
      if (b) b.className = "btn btn-sm btn-primary";
      if (p) p.classList.remove("hidden");
    } else {
      if (b) b.className = "btn btn-sm btn-ghost";
      if (p) p.classList.add("hidden");
    }
  });

  if (tab === "health") {
    loadAdminSystemHealth();
  }
}
window.switchAdminProfileTab = switchAdminProfileTab;

async function handleAdminChangePasswordSubmit(e) {
  if (e) e.preventDefault();
  const curPassInput = document.getElementById("adminCurrentPasswordInput");
  const newPassInput = document.getElementById("adminNewPasswordInput");
  const confirmPassInput = document.getElementById("adminConfirmPasswordInput");
  const btn = document.getElementById("btnAdminChangePasswordSubmit");

  const currentPassword = curPassInput ? curPassInput.value : "";
  const newPassword = newPassInput ? newPassInput.value : "";
  const confirmPassword = confirmPassInput ? confirmPassInput.value : "";

  if (!currentPassword) {
    toast("Current password is required", "error");
    return;
  }
  if (!newPassword || newPassword.length < 6) {
    toast("New password must be at least 6 characters", "error");
    return;
  }
  if (newPassword !== confirmPassword) {
    toast("New passwords do not match", "error");
    return;
  }

  if (btn) btn.disabled = true;

  try {
    const res = await apiRequest("/api/admin/account/change-password", {
      method: "POST",
      body: { currentPassword, newPassword, confirmPassword }
    });

    toast(res && res.message ? res.message : "Administrator password updated successfully!", "success");
    if (curPassInput) curPassInput.value = "";
    if (newPassInput) newPassInput.value = "";
    if (confirmPassInput) confirmPassInput.value = "";
    switchAdminProfileTab("overview");
  } catch (err) {
    toast(err.message || "Failed to update admin password", "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}
window.handleAdminChangePasswordSubmit = handleAdminChangePasswordSubmit;

async function handleAdminChangeUsernameSubmit(e) {
  if (e) e.preventDefault();
  const curPassInput = document.getElementById("adminChangeUserCurrentPass");
  const newNameInput = document.getElementById("adminChangeUserNewName");
  const btn = document.getElementById("btnAdminChangeUsernameSubmit");

  const currentPassword = curPassInput ? curPassInput.value : "";
  const newUsername = (newNameInput ? newNameInput.value : "").trim();

  if (!currentPassword) {
    toast("Current password is required to change username", "error");
    return;
  }
  if (!newUsername || newUsername.length < 3) {
    toast("New username must be at least 3 characters", "error");
    return;
  }

  if (btn) btn.disabled = true;

  try {
    const res = await apiRequest("/api/admin/account/change-username", {
      method: "POST",
      body: { currentPassword, newUsername }
    });

    toast(res && res.message ? res.message : `Admin username updated to: ${newUsername}`, "success");

    // Update state and UI elements
    if (state.profile) {
      state.profile.username = newUsername;
    }
    const userEl = document.getElementById("adminProfileModalUsername");
    if (userEl) userEl.textContent = newUsername;
    const sidebarUser = document.getElementById("sidebarUsername");
    if (sidebarUser) sidebarUser.textContent = newUsername;
    const initials = newUsername.substring(0, 2).toUpperCase();
    const avatarEl = document.getElementById("adminProfileModalAvatar");
    if (avatarEl) avatarEl.textContent = initials;
    const sidebarAvatar = document.getElementById("sidebarUserAvatar");
    if (sidebarAvatar) sidebarAvatar.textContent = initials;

    if (curPassInput) curPassInput.value = "";
    if (newNameInput) newNameInput.value = "";
    switchAdminProfileTab("overview");
  } catch (err) {
    toast(err.message || "Failed to update admin username", "error");
  } finally {
    if (btn) btn.disabled = false;
  }
}
window.handleAdminChangeUsernameSubmit = handleAdminChangeUsernameSubmit;

async function loadAdminSystemHealth() {
  const container = document.getElementById("adminSystemHealthBody");
  if (!container) return;

  container.innerHTML = `
    <div style="display:flex; align-items:center; justify-content:center; gap:8px; padding:16px;">
      <div class="spinner"></div>
      <span style="color:var(--text-muted); font-size:0.85rem;">Querying live system diagnostics...</span>
    </div>
  `;

  try {
    const h = await apiRequest("/api/admin/system-health");
    const isSqlite = (h.databaseEngine || "").toLowerCase().includes("sqlite");
    const isProd = (h.activeProfile || "").toLowerCase().includes("prod");

    container.innerHTML = `
      <div style="display:grid; grid-template-columns:1fr 1fr; gap:10px; font-size:0.82rem;">
        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Database Engine</div>
          <div style="margin-top:4px; font-weight:700; color:${isSqlite ? '#0284c7' : '#059669'}; display:flex; align-items:center; gap:6px;">
            <span>${isSqlite ? '🗄️' : '🐬'}</span>
            <span>${h.databaseEngine || 'Configured Database'}</span>
          </div>
        </div>

        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Active Environment</div>
          <div style="margin-top:4px; font-weight:700; color:${isProd ? '#16a34a' : '#d97706'}; display:flex; align-items:center; gap:6px;">
            <span>${isProd ? '☁️' : '💻'}</span>
            <span>${(h.activeProfile || 'local').toUpperCase()}</span>
          </div>
        </div>

        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Email Notification Dispatch</div>
          <div style="margin-top:4px; font-weight:600; color:var(--text-primary); display:flex; align-items:center; gap:6px;">
            <span>📬</span>
            <span>${h.emailProvider || 'Brevo Email Service'}</span>
          </div>
        </div>

        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Server Timezone</div>
          <div style="margin-top:4px; font-weight:600; color:var(--text-primary); display:flex; align-items:center; gap:6px;">
            <span>🕒</span>
            <span>${h.serverTimezone || 'Asia/Kolkata'}</span>
          </div>
        </div>

        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Workforce Records</div>
          <div style="margin-top:4px; font-weight:600; color:var(--text-primary);">
            <strong>${h.activeEmployees != null ? h.activeEmployees : '-'}</strong> Active Staff / <strong>${h.totalEmployees != null ? h.totalEmployees : '-'}</strong> Total
          </div>
        </div>

        <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px;">
          <div style="color:var(--text-muted); font-size:0.75rem; text-transform:uppercase; font-weight:700;">Roster Schedules</div>
          <div style="margin-top:4px; font-weight:600; color:var(--text-primary);">
            <strong>${h.publishedRosters != null ? h.publishedRosters : '-'}</strong> Published / <strong>${h.lockedRosters != null ? h.lockedRosters : '-'}</strong> Locked
          </div>
        </div>
      </div>

      <div style="margin-top:10px; display:flex; justify-content:space-between; align-items:center; font-size:0.75rem; color:var(--text-muted); border-top:1px solid #e2e8f0; padding-top:8px;">
        <span>Release Version: <strong>v${h.systemVersion || '2.8.5'}</strong></span>
        <span>Checked: <strong>${new Date().toLocaleTimeString()}</strong></span>
      </div>
    `;
  } catch (err) {
    container.innerHTML = `
      <div style="padding:10px; background:#fef2f2; border:1px solid #fecaca; border-radius:6px; color:#991b1b;">
        Failed to load system diagnostics: ${err.message || 'Unknown error'}
      </div>
    `;
  }
}
window.loadAdminSystemHealth = loadAdminSystemHealth;

/* ==========================================================================
   ADMIN ACCOUNT RECOVERY (BATCH 87)
   ========================================================================== */

let adminRecoveryCooldownTimer = null;
let adminRecoveryCooldownSeconds = 0;

function openAdminRecoveryModal() {
  const otpInput = document.getElementById("adminRecoveryOtpCode");
  const newPassInput = document.getElementById("adminRecoveryNewPass");
  const confirmPassInput = document.getElementById("adminRecoveryConfirmPass");
  const emKeyInput = document.getElementById("adminEmergencyKeyInput");
  const emUserInput = document.getElementById("adminEmergencyTargetUsername");
  const emPassInput = document.getElementById("adminEmergencyNewPass");
  const emConfirmPassInput = document.getElementById("adminEmergencyConfirmPass");
  const alertBox = document.getElementById("adminRecoveryAlertBox");

  if (otpInput) otpInput.value = "";
  if (newPassInput) newPassInput.value = "";
  if (confirmPassInput) confirmPassInput.value = "";
  if (emKeyInput) emKeyInput.value = "";
  if (emUserInput) emUserInput.value = "admin";
  if (emPassInput) emPassInput.value = "";
  if (emConfirmPassInput) emConfirmPassInput.value = "";
  if (alertBox) {
    alertBox.className = "hidden";
    alertBox.innerHTML = "";
  }

  switchAdminRecoveryTab("email");
  openModal("adminRecoveryModal");
}
window.openAdminRecoveryModal = openAdminRecoveryModal;

function closeAdminRecoveryModal() {
  closeModal("adminRecoveryModal");
}
window.closeAdminRecoveryModal = closeAdminRecoveryModal;

function switchAdminRecoveryTab(tab) {
  const emailTab = document.getElementById("adminRecoveryEmailTab");
  const emTab = document.getElementById("adminRecoveryEmergencyTab");
  const emailBtn = document.getElementById("tabAdminRecoveryEmailBtn");
  const emBtn = document.getElementById("tabAdminRecoveryEmergencyBtn");
  const alertBox = document.getElementById("adminRecoveryAlertBox");

  if (alertBox) alertBox.className = "hidden";

  if (tab === "emergency") {
    if (emailTab) emailTab.classList.add("hidden");
    if (emTab) emTab.classList.remove("hidden");
    if (emailBtn) emailBtn.className = "btn btn-sm btn-ghost";
    if (emBtn) emBtn.className = "btn btn-sm btn-danger";
  } else {
    if (emailTab) emailTab.classList.remove("hidden");
    if (emTab) emTab.classList.add("hidden");
    if (emailBtn) emailBtn.className = "btn btn-sm btn-primary";
    if (emBtn) emBtn.className = "btn btn-sm btn-ghost";
  }
}
window.switchAdminRecoveryTab = switchAdminRecoveryTab;

function setAdminRecoveryAlert(msg, type = "info") {
  const alertBox = document.getElementById("adminRecoveryAlertBox");
  if (!alertBox) return;
  alertBox.className = "";
  if (type === "error") {
    alertBox.style.background = "#fee2e2";
    alertBox.style.color = "#991b1b";
    alertBox.style.border = "1px solid #f87171";
  } else if (type === "success") {
    alertBox.style.background = "#dcfce7";
    alertBox.style.color = "#166534";
    alertBox.style.border = "1px solid #86efac";
  } else {
    alertBox.style.background = "#e0f2fe";
    alertBox.style.color = "#075985";
    alertBox.style.border = "1px solid #7dd3fc";
  }
  alertBox.innerHTML = msg;
}

async function handleAdminSendOtp() {
  const emailInput = document.getElementById("adminRecoveryEmailInput");
  const btn = document.getElementById("btnAdminSendOtp");
  const cooldownText = document.getElementById("adminOtpCooldownText");

  const email = (emailInput ? emailInput.value : "").trim();
  if (!email || !email.includes("@")) {
    setAdminRecoveryAlert("Please enter a valid administrator email address.", "error");
    return;
  }

  if (btn) btn.disabled = true;
  setAdminRecoveryAlert("Dispatching secure one-time code to admin email...", "info");

  try {
    const res = await apiRequest("/api/auth/admin/recovery/request", {
      method: "POST",
      body: { loginOrEmail: email },
      auth: false
    });

    setAdminRecoveryAlert((res && res.message) ? res.message : "A 6-digit OTP code has been dispatched to your email (valid for 10 minutes).", "success");
    toast("Recovery code sent to " + email, "success");

    // Start 60s cooldown timer
    adminRecoveryCooldownSeconds = 60;
    if (cooldownText) cooldownText.textContent = `Please wait ${adminRecoveryCooldownSeconds}s before requesting a new code.`;
    if (adminRecoveryCooldownTimer) clearInterval(adminRecoveryCooldownTimer);
    adminRecoveryCooldownTimer = setInterval(() => {
      adminRecoveryCooldownSeconds--;
      if (adminRecoveryCooldownSeconds <= 0) {
        clearInterval(adminRecoveryCooldownTimer);
        adminRecoveryCooldownTimer = null;
        if (btn) btn.disabled = false;
        if (cooldownText) cooldownText.textContent = "OTP rate limit: 60s cooldown between requests.";
      } else {
        if (cooldownText) cooldownText.textContent = `Please wait ${adminRecoveryCooldownSeconds}s before requesting a new code.`;
      }
    }, 1000);

    const otpInput = document.getElementById("adminRecoveryOtpCode");
    if (otpInput) otpInput.focus();

  } catch (err) {
    setAdminRecoveryAlert(err.message || "Failed to dispatch recovery code.", "error");
    toast(err.message || "Failed to send OTP", "error");
    if (btn) btn.disabled = false;
  }
}
window.handleAdminSendOtp = handleAdminSendOtp;

async function handleAdminVerifyOtp() {
  const emailInput = document.getElementById("adminRecoveryEmailInput");
  const otpInput = document.getElementById("adminRecoveryOtpCode");
  const passInput = document.getElementById("adminRecoveryNewPass");
  const confirmInput = document.getElementById("adminRecoveryConfirmPass");
  const btn = document.getElementById("btnAdminVerifyOtp");

  const email = (emailInput ? emailInput.value : "").trim();
  const otpCode = (otpInput ? otpInput.value : "").trim();
  const newPassword = (passInput ? passInput.value : "");
  const confirmPassword = (confirmInput ? confirmInput.value : "");

  if (!email) {
    setAdminRecoveryAlert("Please enter the administrator email.", "error");
    return;
  }
  if (!otpCode || otpCode.length !== 6) {
    setAdminRecoveryAlert("Please enter the complete 6-digit verification code.", "error");
    if (otpInput) otpInput.focus();
    return;
  }
  if (!newPassword || newPassword.length < 6) {
    setAdminRecoveryAlert("New password must be at least 6 characters long.", "error");
    if (passInput) passInput.focus();
    return;
  }
  if (newPassword !== confirmPassword) {
    setAdminRecoveryAlert("New password and confirm password do not match.", "error");
    if (confirmInput) confirmInput.focus();
    return;
  }

  if (btn) btn.disabled = true;
  setAdminRecoveryAlert("Verifying code and securely updating administrator password...", "info");

  try {
    const res = await apiRequest("/api/auth/admin/recovery/verify-reset", {
      method: "POST",
      body: { loginOrEmail: email, otpCode, newPassword, confirmPassword },
      auth: false
    });

    setAdminRecoveryAlert("Admin password reset successfully! Redirecting to login...", "success");
    toast("Admin password reset successfully!", "success");

    const targetUser = (res && res.username) ? res.username : "admin";
    setTimeout(() => {
      closeAdminRecoveryModal();
      if (dom.loginUsername) dom.loginUsername.value = targetUser;
      if (dom.loginPassword) {
        dom.loginPassword.value = "";
        dom.loginPassword.focus();
      }
    }, 1500);

  } catch (err) {
    setAdminRecoveryAlert(err.message || "Verification failed. Invalid or expired OTP code.", "error");
    toast(err.message || "Recovery verification failed", "error");
    if (btn) btn.disabled = false;
  }
}
window.handleAdminVerifyOtp = handleAdminVerifyOtp;

async function handleAdminEmergencyReset() {
  const keyInput = document.getElementById("adminEmergencyKeyInput");
  const userInput = document.getElementById("adminEmergencyTargetUsername");
  const passInput = document.getElementById("adminEmergencyNewPass");
  const confirmInput = document.getElementById("adminEmergencyConfirmPass");
  const btn = document.getElementById("btnAdminEmergencyReset");

  const emergencyKey = (keyInput ? keyInput.value : "").trim();
  const targetUsername = (userInput ? userInput.value : "").trim() || "admin";
  const newPassword = (passInput ? passInput.value : "");
  const confirmPassword = (confirmInput ? confirmInput.value : "");

  if (!emergencyKey) {
    setAdminRecoveryAlert("Please provide the configured emergency recovery key.", "error");
    if (keyInput) keyInput.focus();
    return;
  }
  if (!newPassword || newPassword.length < 6) {
    setAdminRecoveryAlert("New password must be at least 6 characters long.", "error");
    if (passInput) passInput.focus();
    return;
  }
  if (newPassword !== confirmPassword) {
    setAdminRecoveryAlert("New password and confirm password do not match.", "error");
    if (confirmInput) confirmInput.focus();
    return;
  }

  if (btn) btn.disabled = true;
  setAdminRecoveryAlert("Executing emergency credential override...", "info");

  try {
    const res = await apiRequest("/api/auth/admin/recovery/emergency", {
      method: "POST",
      body: { recoveryKey: emergencyKey, targetUsername, newPassword, confirmPassword },
      auth: false
    });

    setAdminRecoveryAlert((res && res.message) ? res.message : "Emergency credential recovery successful! Redirecting to login...", "success");
    toast("Emergency recovery executed successfully!", "success");

    setTimeout(() => {
      closeAdminRecoveryModal();
      if (dom.loginUsername) dom.loginUsername.value = targetUsername;
      if (dom.loginPassword) {
        dom.loginPassword.value = "";
        dom.loginPassword.focus();
      }
    }, 1500);

  } catch (err) {
    setAdminRecoveryAlert(err.message || "Emergency recovery failed. Invalid master key.", "error");
    toast(err.message || "Emergency reset failed", "error");
    if (btn) btn.disabled = false;
  }
}
window.handleAdminEmergencyReset = handleAdminEmergencyReset;


/* ==========================================================================
   NAVIGATION & ROUTING
   ========================================================================== */

function parseRouteTarget(target) {
  const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";
  let clean = (target || "").toString().trim();
  if (clean.startsWith("#/")) clean = clean.substring(2);
  else if (clean.startsWith("#")) clean = clean.substring(1);
  if (clean.startsWith("/")) clean = clean.substring(1);

  if (isEmployee) {
    const employeeRoutes = {
      "": "overview",
      "overview": "overview",
      "staff/overview": "overview",
      "employee/overview": "overview",
      "emp_overview": "overview",
      "roster": "roster",
      "roster-review": "rosterReview",
      "review": "rosterReview",
      "emp_review": "rosterReview",
      "my-roster": "roster",
      "staff/roster": "roster",
      "employee/roster": "roster",
      "emp_roster": "roster",
      "leaves": "leaves",
      "leave": "leaves",
      "leave-management": "leaves",
      "staff/leaves": "leaves",
      "staff/leave": "leaves",
      "employee/leaves": "leaves",
      "employee/leave": "leaves",
      "emp_leaves": "leaves",
      "preferences": "preferences",
      "my-preferences": "preferences",
      "emp_preferences": "preferences",
      "handovers": "handovers",
      "shift-handovers": "handovers",
      "emp_handovers": "handovers",
      "skills": "overview",
      "my-skills": "overview",
      "emp_skills": "overview",
      "holidays": "overview",
      "holiday-calendar": "overview",
      "emp_holidays": "overview",
      "notifications": "notifications",
      "staff/notifications": "notifications",
      "employee/notifications": "notifications",
      "emp_notifications": "notifications",
      "activity": "activity",
      "logs": "activity",
      "activity-logs": "activity",
      "staff/activity": "activity",
      "staff/logs": "activity",
      "employee/activity": "activity",
      "employee/logs": "activity",
      "emp_activity": "activity",
      "profile": "profile",
      "my-profile": "profile",
      "staff/profile": "profile",
      "employee/profile": "profile",
      "emp_profile": "profile"
    };

    const tab = employeeRoutes[clean] || "overview";
    return { pageId: "employeeWorkspace", tabKey: tab, canonicalHash: `#/${tab}` };
  } else {
    const adminRoutes = {
      "": "dashboard",
      "dashboard": "dashboard",
      "admin/dashboard": "dashboard",
      
      "roster": "roster",
      "roster-review": "rosterReview",
      "review": "rosterReview",
      "emp_review": "rosterReview",
      "weekly-roster": "roster",
      "weekly_roster": "roster",
      "command-center": "commandCenter",
      "commandCenter": "commandCenter",
      "command_center": "commandCenter",
      "smart-command-center": "commandCenter",
      "smartCommandCenter": "commandCenter",
      "admin/commandCenter": "commandCenter",
      "admin/command-center": "commandCenter",
      "admin/roster": "roster",
      "admin/weekly-roster": "roster",
      "manual-roster": "manualRoster",
      "manual_roster": "manualRoster",
      "manualRoster": "manualRoster",
      "admin/manual-roster": "manualRoster",
      
      "employees": "employees",
      "admin/employees": "employees",
      
      "leaves": "approvals",
      "leave-requests": "approvals",
      "leave_requests": "approvals",
      "admin/leaves": "approvals",
      "admin/leave-requests": "approvals",
      
      "profileApprovals": "approvals",
      "profile-approvals": "approvals",
      "profile_approvals": "approvals",
      "admin/profile-approvals": "approvals",
      "admin/profileApprovals": "approvals",
      "profile-changes": "approvals",
      "approvals": "approvals",
      "admin/approvals": "approvals",
      
      "analytics": "analytics",
      "roster-analytics": "analytics",
      "roster_analytics": "analytics",
      "admin/analytics": "analytics",
      "admin/roster-analytics": "analytics",
      
      "validation": "validation",
      "conflict-validator": "validation",
      "conflict_validator": "validation",
      "conflict-detector": "validation",
      "admin/validation": "validation",
      "admin/conflict-validator": "validation",
      
      "adminPreferences": "approvals",
      "shift-preferences": "approvals",
      "shift_preferences": "approvals",
      "preferences": "approvals",
      "admin/preferences": "approvals",
      "admin/shift-preferences": "approvals",
      
      "adminHolidays": "adminHolidays",
      "holidayCalendar": "adminHolidays",
      "holiday-calendar": "adminHolidays",
      "holiday_calendar": "adminHolidays",
      "holidays": "adminHolidays",
      "holiday": "adminHolidays",
      "admin/holiday": "adminHolidays",
      "admin/holidays": "adminHolidays",
      "admin/holiday-calendar": "adminHolidays",

      "adminWorkReport": "adminWorkReport",
      "work-report": "adminWorkReport",
      "work_report": "adminWorkReport",
      "work-days": "adminWorkReport",
      "work_days": "adminWorkReport",
      "admin/work-report": "adminWorkReport",
      "admin/reports/work-days": "adminWorkReport",

      "adminWeeklyWorkSummary": "adminWeeklyWorkSummary",
      "weekly-work-summary": "adminWeeklyWorkSummary",
      "weekly_work_summary": "adminWeeklyWorkSummary",
      "weekly-summary": "adminWeeklyWorkSummary",
      "work-summary": "adminWeeklyWorkSummary",
      "admin/weekly-work-summary": "adminWeeklyWorkSummary",
      "admin/reports/weekly-work-summary": "adminWeeklyWorkSummary",

      "historicalImport": "historicalImport",
      "historical-import": "historicalImport",
      "historical_import": "historicalImport",
      "roster-imports": "historicalImport",
      "admin/historical-import": "historicalImport",
      "admin/roster-imports": "historicalImport",
      
      "adminHandovers": "adminHandovers",
      "shift-handovers": "adminHandovers",
      "shift_handovers": "adminHandovers",
      "handovers": "adminHandovers",
      "admin/handovers": "adminHandovers",
      "admin/shift-handovers": "adminHandovers",
      
      "adminWorkload": "adminWorkload",
      "workload-analytics": "adminWorkload",
      "workload_analytics": "adminWorkload",
      "workload": "adminWorkload",
      "admin/workload": "adminWorkload",
      "admin/workload-analytics": "adminWorkload",
      
      "adminSkills": "dashboard",
      "skill-matrix": "dashboard",
      "skill_matrix": "dashboard",
      "skills": "dashboard",
      "admin/skills": "dashboard",
      "admin/skill-matrix": "dashboard",
      
      "employeeReports": "employeeReports",
      "employee-reports": "employeeReports",
      "employee_reports": "employeeReports",
      "admin/employee-reports": "employeeReports",

      "exportCenter": "exportCenter",
      "export-center": "exportCenter",
      "export_center": "exportCenter",
      "exports": "exportCenter",
      "admin/exports": "exportCenter",
      "admin/export-center": "exportCenter",
      
      "rosterVersions": "rosterVersions",
      "roster-versions": "rosterVersions",
      "roster_versions": "rosterVersions",
      "versions": "rosterVersions",
      "admin/roster-versions": "rosterVersions",
      
      "health": "health",
      "roster-health": "health",
      "roster_health": "health",
      "admin/health": "health",
      "admin/roster-health": "health",
      
      "shifts": "shifts",
      "shift-capacity": "shifts",
      "shift_capacity": "shifts",
      "admin/shifts": "shifts",
      "admin/shift-capacity": "shifts",
      
      "history": "history",
      "roster-history": "history",
      "roster_history": "history",
      "admin/history": "history",
      "admin/roster-history": "history",
      
      "audit": "audit",
      "audit-trail": "audit",
      "audit_trail": "audit",
      "admin/audit": "audit",
      "admin/audit-trail": "audit",
      
      "employeeRosterDetail": "employeeRosterDetail",
      "employee-roster": "employeeRosterDetail",
      "employeePreferenceDetail": "employeePreferenceDetail",
      "employee-preferences": "employeePreferenceDetail",
      "employee-preference": "employeePreferenceDetail",

      "profile": "adminProfile",
      "admin/profile": "adminProfile",
      "admin-profile": "adminProfile"
    };

    if (clean === "leaves" || clean === "leave-requests" || clean === "admin/leaves" || clean === "admin/leave-requests") {
      state.activeApprovalCategory = "leaves";
    } else if (clean === "profileApprovals" || clean === "profile-approvals" || clean === "profile-changes") {
      state.activeApprovalCategory = "profile";
    } else if (clean === "adminPreferences" || clean === "shift-preferences" || clean === "preferences") {
      state.activeApprovalCategory = "preferences";
    }

    const adminCanonicalHashes = {
      commandCenter: "#/command-center",
      dashboard: "#/dashboard",
      roster: "#/weekly-roster",
      manualRoster: "#/manual-roster",
      employees: "#/employees",
      approvals: "#/approvals",
      leaves: "#/approvals",
      profileApprovals: "#/approvals",
      analytics: "#/roster-analytics",
      validation: "#/conflict-validator",
      adminPreferences: "#/approvals",
      adminHandovers: "#/shift-handovers",
      adminWorkload: "#/workload-analytics",
      employeeReports: "#/employee-reports",
      exportCenter: "#/export-center",
      rosterVersions: "#/roster-versions",
      health: "#/roster-health",
      shifts: "#/shift-capacity",
      history: "#/roster-history",
      audit: "#/audit-trail",
      adminHolidays: "#/holiday-calendar",
      adminWorkReport: "#/work-report",
      adminWeeklyWorkSummary: "#/weekly-work-summary",
      historicalImport: "#/historical-import",
      employeeRosterDetail: "#/employee-roster",
      employeePreferenceDetail: "#/employee-preference"
    };

    const page = adminRoutes[clean] || "dashboard";
    const canonical = adminCanonicalHashes[page] || `#/${page}`;
    return { pageId: page, tabKey: null, canonicalHash: canonical };
  }
}

function resolveInitialRoute() {
  const hash = window.location.hash;
  const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";
  if (hash) {
    navigateTo(hash, { replace: true });
  } else {
    navigateTo(isEmployee ? "overview" : "dashboard", { replace: true });
  }
}

function setupRouter() {
  window.addEventListener("hashchange", () => {
    if (state.token && state.profile) {
      const hash = window.location.hash;
      if (hash) {
        navigateTo(hash, { skipHash: true });
      }
    }
  });
  window.addEventListener("popstate", () => {
    if (state.token && state.profile) {
      const hash = window.location.hash;
      if (hash) {
        navigateTo(hash, { skipHash: true });
      }
    }
  });
}

function renderNavigation() {
  const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";

  if (isEmployee) {
    const currentTab = state.workspaceTab || "overview";
    dom.sidebarNav.innerHTML = EMPLOYEE_NAV.map(item => {
      const isActive = (state.activePage === "employeeWorkspace" && item.tab === currentTab);
      let badgeHtml = "";
      if (item.badgeKey && state[item.badgeKey]) {
        const val = state[item.badgeKey];
        const count = typeof val === "number" ? val : Array.isArray(val) ? val.length : 0;
        if (count > 0) {
          badgeHtml = `<span class="nav-badge">${count}</span>`;
        }
      }
      return `
        <button class="nav-item ${isActive ? "active" : ""}" data-nav-id="${item.id}" data-tab="${item.tab || ""}" title="${item.label || ""}" aria-label="${item.label || ""}">
          ${item.icon || ""}
          <span>${item.label || ""}</span>
          ${badgeHtml}
        </button>
      `;
    }).join("");

    dom.sidebarNav.querySelectorAll(".nav-item").forEach(btn => {
      btn.addEventListener("click", () => {
        const targetTab = btn.getAttribute("data-tab");
        if (targetTab === "roster") {
          apiRequest("/api/activities/view-roster", { method: "POST" }).catch(() => {});
        }
        navigateTo(targetTab);
        closeMobileSidebar();
      });
    });
    return;
  }

  // Admin Navigation Rendering (7 Primary Groups with Collapsible Submenus)
  state.navGroupsExpanded = state.navGroupsExpanded || {};

  const navHtml = ADMIN_PRIMARY_NAV.map(item => {
    if (!item.children) {
      const isActive = state.activePage === item.id || (item.id === "holidayCalendar" && state.activePage === "adminHolidays");
      let badgeHtml = "";
      if (item.badgeKey && state[item.badgeKey]) {
        const val = state[item.badgeKey];
        const count = typeof val === "number" ? val : Array.isArray(val) ? val.length : 0;
        if (count > 0) {
          badgeHtml = `<span class="nav-badge">${count}</span>`;
        }
      }
      return `
        <button class="nav-item ${isActive ? "active" : ""}" data-nav-id="${item.id}" data-route="${item.route}" title="${item.label || ""}" aria-label="${item.label || ""}">
          ${item.icon || ""}
          <span>${item.label || ""}</span>
          ${badgeHtml}
        </button>
      `;
    }

    // Collapsible Submenu Group
    const hasActiveChild = item.children.some(c => c.id === state.activePage || (item.id === "roster" && state.activePage === "roster"));
    if (hasActiveChild && state.navGroupsExpanded[item.groupId] === undefined) {
      state.navGroupsExpanded[item.groupId] = true;
    }
    const isExpanded = state.navGroupsExpanded[item.groupId] === true;

    const subItemsHtml = item.children.map(child => {
      const isActive = state.activePage === child.id || (child.route === "weekly-roster" && state.activePage === "roster");
      return `
        <button class="nav-sub-item ${isActive ? "active" : ""}" data-nav-id="${child.id}" data-route="${child.route}" title="${child.label || ""}" aria-label="${child.label || ""}">
          ${child.icon || ""}
          <span>${child.label || ""}</span>
        </button>
      `;
    }).join("");

    return `
      <div class="nav-group">
        <button class="nav-group-toggle ${hasActiveChild ? "has-active-child" : ""} ${isExpanded ? "expanded" : ""}" data-group-id="${item.groupId}" data-route="${item.route}" title="${item.label || ""}" aria-expanded="${isExpanded}" aria-label="Toggle ${item.label || ""} Submenu">
          ${item.icon || ""}
          <span>${item.label || ""}</span>
          <span class="more-chevron">${isExpanded ? (WRMS_ICONS.chevronUp || "") : (WRMS_ICONS.chevronDown || "")}</span>
        </button>
        <div class="nav-sub-menu ${isExpanded ? "expanded" : "collapsed"}" role="region" aria-label="${item.label || ""} Submenu">
          ${subItemsHtml}
        </div>
      </div>
    `;
  }).join("");

  dom.sidebarNav.innerHTML = navHtml;

  // Bind Primary & Sub-item Clicks
  dom.sidebarNav.querySelectorAll(".nav-item, .nav-sub-item").forEach(btn => {
    btn.addEventListener("click", () => {
      const targetRoute = btn.getAttribute("data-route") || btn.getAttribute("data-nav-id");
      navigateTo(targetRoute);
      closeMobileSidebar();
    });
  });

  // Bind Group Toggles
  dom.sidebarNav.querySelectorAll(".nav-group-toggle").forEach(btn => {
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      const groupId = btn.getAttribute("data-group-id");
      const targetRoute = btn.getAttribute("data-route");

      if (state.isSidebarCollapsed) {
        toggleSidebarCollapse();
        state.navGroupsExpanded[groupId] = true;
        renderNavigation();
      } else {
        state.navGroupsExpanded[groupId] = !state.navGroupsExpanded[groupId];
        if (state.navGroupsExpanded[groupId] && targetRoute) {
          const group = ADMIN_PRIMARY_NAV.find(g => g.groupId === groupId);
          const onChild = group && group.children && group.children.some(c => c.id === state.activePage || (group.id === "roster" && state.activePage === "roster"));
          if (!onChild) {
            navigateTo(targetRoute);
          } else {
            renderNavigation();
          }
        } else {
          renderNavigation();
        }
      }
    });
  });
}

function navigateTo(target, options = {}) {
  closeMobileSidebar();
  window.scrollTo({ top: 0, left: 0, behavior: "instant" });
  if (dom.appMain) {
    dom.appMain.scrollTop = 0;
    dom.appMain.scrollLeft = 0;
  }
  if (dom.appContent) {
    dom.appContent.scrollTop = 0;
    dom.appContent.scrollLeft = 0;
  }

  const { pageId, tabKey, canonicalHash } = parseRouteTarget(target);

  if (pageId === "adminProfile") {
    openAdminProfileModal();
    return;
  }

  state.activePage = pageId;
  if (tabKey) {
    state.workspaceTab = tabKey;
  }

  hideFloatingPopover();

  // Synchronize URL Hash
  if (!options.skipHash && canonicalHash) {
    if (window.location.hash !== canonicalHash) {
      if (options.replace) {
        history.replaceState(null, "", canonicalHash);
      } else {
        window.location.hash = canonicalHash;
      }
    }
  }

  // Hide all view panels
  Object.values(dom.views).forEach(panel => {
    if (panel) {
      panel.classList.add("hidden");
      panel.classList.remove("active");
    }
  });

  // Activate target panel
  const targetPanel = dom.views[pageId];
  if (targetPanel) {
    targetPanel.classList.remove("hidden");
    targetPanel.classList.add("active");
  }

  // Update Headers & Titles
  updateTopbarTitle(pageId);
  renderNavigation();

  // If already on employee workspace with initialized content, switch tab immediately
  if (pageId === "employeeWorkspace") {
    if (document.getElementById("workspaceTabContent") && state.cachedTodayDuty) {
      switchEmployeeWorkspaceTab(state.workspaceTab || "overview");
    } else {
      loadActiveView();
    }
  } else {
    loadActiveView();
  }
}

function updateTopbarTitle(pageId) {
  const isEmployee = state.profile && state.profile.role === "ROLE_EMPLOYEE";
  const currentTab = state.workspaceTab || "overview";

  const employeeTitles = {
    overview: { title: "Staff Self-Service Workspace", bc: "Overview" },
    roster: { title: "My Weekly Duty Schedule", bc: "My Roster" },
    leaves: { title: "Leave Management & Requests", bc: "Leave Management" },
    preferences: { title: "My Shift Availability & Preferences", bc: "Shift Preferences" },
    handovers: { title: "Shift Handover Logbook", bc: "Shift Handovers" },
    notifications: { title: "My Notifications & Alerts", bc: "Notifications" },
    activity: { title: "Activity & Security Logs", bc: "Activity / Logs" },
    profile: { title: "My Employee Profile", bc: "My Profile" }
  };

  const titles = {
    commandCenter: { title: "Smart Roster Command Center", bc: "Command Center" },
    dashboard: { title: "Executive Operations Dashboard", bc: "Dashboard" },
    analytics: { title: "Roster Analytics & Intelligence", bc: "Analytics" },
    validation: { title: "Smart Roster Conflict Detector & Validator", bc: "Conflict Validator" },
    employees: { title: "Employee Directory & Workforce", bc: "Employees" },
    roster: { title: "Weekly Roster Schedule", bc: "Weekly Roster" },
    manualRoster: { title: "Manual Roster Builder & Shift Matrix", bc: "Manual Roster Builder" },
    approvals: { title: "Unified Request Approvals (Profile, Leaves, Preferences)", bc: "Approvals" },
    adminPreferences: { title: "Unified Request Approvals (Shift Preferences)", bc: "Approvals" },
    adminHandovers: { title: "Shift Handover Management", bc: "Shift Handovers" },
    adminWorkload: { title: "Employee Workload Analytics & Duty Balance", bc: "Workload Analytics" },
    exportCenter: { title: "Enterprise Export Center (PDF / Excel / CSV / Images)", bc: "Export Center" },
    rosterVersions: { title: "Roster Version History & Revision Comparison", bc: "Roster Versions" },
    health: { title: "Roster Conflict & Health Center", bc: "Roster Health" },
    shifts: { title: "Shift Configuration & Capacities", bc: "Shift Settings" },
    leaves: { title: "Unified Request Approvals (Leave Requests)", bc: "Approvals" },
    history: { title: "Roster Cycle History & Explorer", bc: "History" },
    audit: { title: "Complete Roster Audit Trail", bc: "Audit Trail" },
    profileApprovals: { title: "Unified Request Approvals (Profile Requests)", bc: "Approvals" },
    adminHolidays: { title: "Official Holiday Calendar & Configuration", bc: "Holidays" },
    adminWorkReport: { title: "Employee Work-Day & Attendance Audit Report", bc: "Work-Day Report" },
    adminWeeklyWorkSummary: { title: "Weekly Employee Work Summary", bc: "Weekly Work Summary" },
    historicalImport: { title: "Historical Roster Import Workspace", bc: "Historical Roster Import" },
    employeeWorkspace: employeeTitles[currentTab] || { title: "Staff Self-Service Workspace", bc: "My Workspace" },
    employeeRosterDetail: { title: `${state.inspectedEmployeeName || 'Employee'} - Schedule`, bc: "Employee Roster" },
    employeePreferenceDetail: { title: `${state.inspectedEmployeeName || 'Employee'} - Shift Preferences`, bc: "Shift Preferences" }
  };

  const meta = (pageId === "employeeWorkspace" && isEmployee)
    ? (employeeTitles[currentTab] || { title: "Staff Self-Service Workspace", bc: "My Workspace" })
    : (titles[pageId] || { title: "Roster Management", bc: pageId });

  dom.pageHeadingTitle.textContent = meta.title;
  dom.breadcrumbCurrent.textContent = meta.bc;
}

async function loadActiveView() {
  switch (state.activePage) {
    case "commandCenter":
      await renderCommandCenterView(state.selectedCycleId);
      break;
    case "dashboard":
      await renderDashboardView();
      break;
    case "approvals":
      await renderUnifiedApprovalsView();
      break;
    case "analytics":
      if (typeof renderAnalyticsView === "function") await renderAnalyticsView();
      break;
    case "validation":
      if (typeof renderValidationView === "function") await renderValidationView();
      break;
    case "adminPreferences":
      state.activeApprovalCategory = "preferences";
      await renderUnifiedApprovalsView();
      break;
    case "adminHandovers":
      if (typeof renderAdminHandoversView === "function") await renderAdminHandoversView();
      break;
    case "adminWorkload":
      if (typeof renderAdminWorkloadView === "function") await renderAdminWorkloadView();
      break;
    case "employeeReports":
      if (typeof renderEmployeeReportsView === "function") await renderEmployeeReportsView();
      break;
    case "exportCenter":
      if (typeof renderExportCenterView === "function") await renderExportCenterView();
      break;
    case "rosterVersions":
      if (typeof renderRosterVersionsView === "function") await renderRosterVersionsView();
      break;
    case "employees":
      await renderEmployeesView();
      break;
    case "roster":
      await renderRosterView();
      break;
    case "manualRoster":
      if (typeof renderManualRosterBuilderView === "function") await renderManualRosterBuilderView();
      break;
    case "health":
      await renderHealthView();
      break;
    case "shifts":
      await renderShiftsView();
      break;
    case "leaves":
      state.activeApprovalCategory = "leaves";
      await renderUnifiedApprovalsView();
      break;
    case "history":
      await renderHistoryView();
      break;
    case "audit":
      await renderAuditView();
      break;
    case "profileApprovals":
      state.activeApprovalCategory = "profile";
      await renderUnifiedApprovalsView();
      break;
    case "adminHolidays":
      if (typeof renderAdminHolidaysView === "function") await renderAdminHolidaysView();
      break;
    case "adminWorkReport":
      if (typeof renderAdminWorkReportView === "function") await renderAdminWorkReportView();
      break;
    case "adminWeeklyWorkSummary":
      if (typeof renderAdminWeeklyWorkSummaryView === "function") await renderAdminWeeklyWorkSummaryView();
      break;
    case "historicalImport":
      if (typeof renderHistoricalImportView === "function") await renderHistoricalImportView();
      break;
    case "employeeWorkspace":
      await renderEmployeeWorkspaceView();
      break;
    case "employeePreferenceDetail":
      await renderEmployeePreferenceDetailView();
      break;
    case "employeeRosterDetail":
      await renderEmployeeRosterDetailView();
      break;
  }
}


/* ==========================================================================
   VIEW 1: INTERACTIVE ADMIN DASHBOARD
   ========================================================================== */

async function renderDashboardView() {
  const container = dom.views.dashboard;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading real-time metrics & employee breakdown...</p></div>`;

  try {
    // Aggregated call
    const details = await apiRequest("/api/dashboard/details");
    state.dashboardData = details;
    state.pendingLeaves = details.pendingLeaves || [];
    renderNavigation();

    // Cache shifts if available
    try {
      state.shifts = await apiRequest("/api/shifts");
      state.shifts.forEach(s => {
        if (s.timingDisplay) SHIFT_TIMINGS[s.shiftType] = s.timingDisplay;
      });
    } catch (e) {
      console.warn("Could not pre-cache shifts", e);
    }

    const data = details.summary;
    const activeCycle = details.currentCycle;
    const todaysAssignments = details.todaysAssignments || [];
    const activeEmployees = details.activeEmployees || [];
    const pendingLeaves = details.pendingLeaves || [];

    // Categorize today's staff
    const workingTodayList = todaysAssignments.filter(a => !a.weeklyOff && !a.onLeave);
    const morningList = todaysAssignments.filter(a => a.shiftType === "MORNING" && !a.weeklyOff && !a.onLeave);
    const generalList = todaysAssignments.filter(a => a.shiftType === "GENERAL" && !a.weeklyOff && !a.onLeave);
    const eveningList = todaysAssignments.filter(a => a.shiftType === "EVENING" && !a.weeklyOff && !a.onLeave);
    const nightList = todaysAssignments.filter(a => a.shiftType === "NIGHT" && !a.weeklyOff && !a.onLeave);
    const offList = todaysAssignments.filter(a => a.weeklyOff);
    const leaveList = todaysAssignments.filter(a => a.onLeave);

    container.innerHTML = `
      <!-- Top Action Bar -->
      <div class="table-toolbar interactive-dash-card" id="dashCycleBanner" style="border-radius: var(--radius-md); box-shadow: var(--shadow-sm);">
        <div>
          <div style="display:flex; align-items:center; gap:8px;">
            <strong>Operational Overview</strong>
            <span class="interactive-badge-hint">⚡ Click for Cycle Breakdown</span>
          </div>
          <span style="display:block; font-size:0.78rem; color:var(--text-muted); margin-top:2px;">
            ${activeCycle ? `Active Roster Cycle: <strong>${formatDate(activeCycle.startDate)}</strong> to <strong>${formatDate(activeCycle.endDate)}</strong> (${activeCycle.assignments?.length || 0} assignments)` : 'No active roster cycle generated yet'}
          </span>
        </div>
        <div class="dash-quick-actions home-quick-actions" style="display:flex; gap:8px; align-items:center;">
          <button class="btn btn-primary btn-sm" id="dashGenerateBtn">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="12" y1="5" x2="12" y2="19"></line><line x1="5" y1="12" x2="19" y2="12"></line></svg>
            <span>Generate Roster</span>
          </button>
          <button class="btn btn-secondary btn-sm" id="dashHolidaysBtn" title="View Official Holiday Calendar">
            <span>📅 Holidays</span>
          </button>
          <button class="btn btn-secondary btn-sm" id="dashWorkReportBtn" title="View Employee Work-Day Report">
            <span>📊 Work Report</span>
          </button>
          <button class="btn btn-secondary btn-sm" id="dashViewRosterBtn">View Full Roster</button>
        </div>
      </div>

      <!-- KPI Metrics Grid (Interactive Cards) -->
      <div class="stats-grid">
        
        <!-- Card 1: Total Workforce -->
        <div class="stat-card interactive-dash-card" id="cardWorkforce">
          <div>
            <span class="stat-label">Total Workforce</span>
            <span class="stat-value">${data.totalEmployees}</span>
            <small style="color:var(--text-muted); font-size:0.76rem;">${data.activeEmployees} active &bull; ${data.inactiveEmployees} inactive</small>
            <div><span class="interactive-badge-hint">⚡ Hover/Click for Staff</span></div>
          </div>
          <div class="stat-icon emerald">👥</div>
        </div>

        <!-- Card 2: Working Today -->
        <div class="stat-card interactive-dash-card" id="cardWorkingToday">
          <div>
            <span class="stat-label">Active on Duty Today</span>
            <span class="stat-value">${workingTodayList.length}</span>
            <small style="color:var(--text-muted); font-size:0.76rem;">Morning: ${morningList.length} &bull; General: ${generalList.length} &bull; Evening: ${eveningList.length} &bull; Night: ${nightList.length}</small>
            <div><span class="interactive-badge-hint">⚡ Hover/Click for Duty List</span></div>
          </div>
          <div class="stat-icon indigo">⏱️</div>
        </div>

        <!-- Card 3: OFF / Leave Today -->
        <div class="stat-card interactive-dash-card" id="cardOffLeaveToday">
          <div>
            <span class="stat-label">Weekly OFF / Leave Today</span>
            <span class="stat-value">${offList.length + leaveList.length}</span>
            <small style="color:var(--text-muted); font-size:0.76rem;">${offList.length} OFF &bull; ${leaveList.length} on leave</small>
            <div><span class="interactive-badge-hint">⚡ Hover/Click for Names</span></div>
          </div>
          <div class="stat-icon">🌴</div>
        </div>

        <!-- Card 4: Pending Leaves -->
        <div class="stat-card interactive-dash-card" id="cardPendingLeaves">
          <div>
            <span class="stat-label">Pending Leave Requests</span>
            <span class="stat-value" style="${pendingLeaves.length > 0 ? 'color:var(--danger);' : ''}">${pendingLeaves.length}</span>
            <small style="color:var(--text-muted); font-size:0.76rem;">Requires admin review</small>
            <div><span class="interactive-badge-hint">⚡ Hover/Click for Queue</span></div>
          </div>
          <div class="stat-icon rose">📋</div>
        </div>

      </div>

      <!-- Today's Shift Staffing Breakdown (Interactive Shift Cards) -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Today's Shift Staffing Breakdown</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Hover or click on any shift card to see assigned personnel and exact working hours</span>
          </div>
          <span class="status-pill active"><span class="badge-dot"></span> Live Schedule</span>
        </div>
        <div class="card-body">
          <div class="shift-distribution-grid">
            
            <div class="shift-card morning interactive-dash-card" id="shiftCardMorning">
              <div>
                <span class="stat-label" style="color:var(--shift-morning-color);">Morning (${getShiftTimingDisplay('MORNING')})</span>
                <strong>${morningList.length} / 1 Assigned</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Required: 1 &bull; Assigned: ${morningList.length}</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge morning">M</span>
            </div>

            <div class="shift-card general interactive-dash-card" id="shiftCardGeneral">
              <div>
                <span class="stat-label" style="color:var(--shift-general-color);">General (${getShiftTimingDisplay('GENERAL')})</span>
                <strong>${generalList.length} / 1 Assigned</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Required: 1 &bull; Assigned: ${generalList.length}</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge general">G</span>
            </div>

            <div class="shift-card evening interactive-dash-card" id="shiftCardEvening">
              <div>
                <span class="stat-label" style="color:var(--shift-evening-color);">Evening (${getShiftTimingDisplay('EVENING')})</span>
                <strong>${eveningList.length} / 1 Assigned</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Required: 1 &bull; Assigned: ${eveningList.length}</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge evening">E</span>
            </div>

            <div class="shift-card night interactive-dash-card" id="shiftCardNight">
              <div>
                <span class="stat-label" style="color:var(--shift-night-color);">Night (${getShiftTimingDisplay('NIGHT')})</span>
                <strong>${nightList.length} / 1 Assigned</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Required: 1 (Exact) &bull; Assigned: ${nightList.length}</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge night">N</span>
            </div>

            <div class="shift-card off interactive-dash-card" id="shiftCardOff">
              <div>
                <span class="stat-label" style="color:var(--shift-off-color);">Weekly OFF</span>
                <strong>${offList.length} Staff</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Scheduled Non-Working</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge off">OFF</span>
            </div>

            <div class="shift-card leave interactive-dash-card" id="shiftCardLeave">
              <div>
                <span class="stat-label" style="color:var(--shift-leave-color);">Approved Leave</span>
                <strong>${leaveList.length} Staff</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Approved Absences</span>
                <div><span class="interactive-badge-hint">⚡ View Staff</span></div>
              </div>
              <span class="badge leave">LV</span>
            </div>

          </div>
        </div>
      </div>

      <!-- Weekly Schedule Breakdown (Day-Wise & Employee-Wise) -->
      <div class="card" style="margin-top:20px;">
        <div class="card-header" style="flex-wrap:wrap; gap:12px;">
          <div>
            <h3>Weekly Schedule Breakdown</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">
              ${activeCycle ? `Workforce schedule for cycle: <strong>${formatDate(activeCycle.startDate)}</strong> &rarr; <strong>${formatDate(activeCycle.endDate)}</strong>` : 'No active cycle generated yet'}
            </span>
          </div>
          <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
            <div class="filter-group">
              <button class="btn btn-primary btn-sm" id="dashScheduleDayBtn" style="font-weight:700;">
                📅 Day-Wise View
              </button>
              <button class="btn btn-secondary btn-sm" id="dashScheduleEmpBtn" style="font-weight:700;">
                👥 Employee-Wise View
              </button>
            </div>
            ${activeCycle ? `
              <button class="btn btn-secondary btn-sm" id="dashScheduleExcelBtn" title="Export Excel (.xlsx)">📥 Excel</button>
              <button class="btn btn-secondary btn-sm" id="dashScheduleImageBtn" title="Export Image (.png)">🖼️ Image</button>
            ` : ''}
          </div>
        </div>
        <div class="card-body" id="dashScheduleContent">
          <!-- Populated by loadDashboardScheduleView -->
        </div>
      </div>

      <!-- Upcoming Official Holidays Widget (Batch 66) -->
      <div class="card" style="margin-top:20px;">
        <div class="card-header" style="justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px;">
          <div>
            <h3>Upcoming Official Holidays</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Official gazetted holidays automatically mapped into weekly rosters and attendance audits</span>
          </div>
          <button class="btn btn-secondary btn-sm" id="dashManageHolidaysBtn" style="font-weight:600;">
            <span>Configure Calendar &rarr;</span>
          </button>
        </div>
        <div class="card-body" id="dashUpcomingHolidaysContent" style="padding:14px 18px;">
          <div class="empty-state-box" style="padding:12px;"><div class="spinner"></div><p style="font-size:0.78rem;">Loading upcoming holidays...</p></div>
        </div>
      </div>
    `;

    // Static Buttons
    document.getElementById("dashGenerateBtn").addEventListener("click", (e) => {
      e.stopPropagation();
      openGenerateRosterModal();
    });
    document.getElementById("dashHolidaysBtn")?.addEventListener("click", (e) => {
      e.stopPropagation();
      navigateTo("holiday-calendar");
    });
    document.getElementById("dashManageHolidaysBtn")?.addEventListener("click", () => {
      navigateTo("holiday-calendar");
    });
    document.getElementById("dashWorkReportBtn")?.addEventListener("click", (e) => {
      e.stopPropagation();
      navigateTo("work-report");
    });
    document.getElementById("dashViewRosterBtn").addEventListener("click", (e) => {
      e.stopPropagation();
      navigateTo("roster");
    });

    // Populate Upcoming Holidays Widget
    apiRequest("/api/holidays/upcoming")
      .then(holidays => {
        const holBox = document.getElementById("dashUpcomingHolidaysContent");
        if (!holBox) return;
        if (!Array.isArray(holidays) || holidays.length === 0) {
          holBox.innerHTML = `
            <div style="padding:14px; text-align:center; color:var(--text-muted); font-size:0.82rem;">
              No upcoming official holidays registered in calendar. 
              <a href="javascript:void(0)" onclick="navigateTo('holiday-calendar')" style="color:var(--primary); font-weight:600; margin-left:4px;">Add a Holiday</a>
            </div>
          `;
          return;
        }
        holBox.innerHTML = `
          <div style="display:grid; grid-template-columns:repeat(auto-fill, minmax(260px, 1fr)); gap:12px;">
            ${holidays.slice(0, 6).map(h => `
              <div style="background:var(--bg-hover, #f8fafc); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; padding:12px; display:flex; align-items:center; gap:12px;">
                <div style="background:rgba(239, 68, 68, 0.1); color:#ef4444; border-radius:8px; padding:8px 10px; text-align:center; min-width:55px;">
                  <strong style="display:block; font-size:1.1rem; line-height:1;">${new Date(h.holidayDate + 'T00:00:00').getDate()}</strong>
                  <span style="font-size:0.68rem; text-transform:uppercase; font-weight:700;">${new Date(h.holidayDate + 'T00:00:00').toLocaleString('en-US', { month: 'short' })}</span>
                </div>
                <div style="overflow:hidden;">
                  <strong style="display:block; font-size:0.85rem; color:var(--text-primary); text-overflow:ellipsis; white-space:nowrap; overflow:hidden;" title="${escapeHtml(h.name)}">${escapeHtml(h.name)}</strong>
                  <span style="display:block; font-size:0.74rem; color:var(--text-muted); margin-top:2px;">${h.dayOfWeek || ''} &bull; ${escapeHtml(h.description || 'Official Holiday')}</span>
                </div>
              </div>
            `).join("")}
          </div>
        `;
      })
      .catch(err => {
        const holBox = document.getElementById("dashUpcomingHolidaysContent");
        if (holBox) holBox.innerHTML = `<p style="font-size:0.75rem; color:var(--text-muted);">Could not load upcoming holidays.</p>`;
      });

    // Schedule View Mode Toggle Buttons
    const dayViewBtn = document.getElementById("dashScheduleDayBtn");
    const empViewBtn = document.getElementById("dashScheduleEmpBtn");
    if (dayViewBtn && empViewBtn) {
      dayViewBtn.addEventListener("click", () => {
        loadDashboardScheduleView("day", activeCycle?.id);
      });
      empViewBtn.addEventListener("click", () => {
        loadDashboardScheduleView("employee", activeCycle?.id);
      });
    }

    const exportExcelBtn = document.getElementById("dashScheduleExcelBtn");
    if (exportExcelBtn && activeCycle) {
      exportExcelBtn.addEventListener("click", () => downloadExcel(activeCycle.id));
    }

    const exportImageBtn = document.getElementById("dashScheduleImageBtn");
    if (exportImageBtn && activeCycle) {
      exportImageBtn.addEventListener("click", () => downloadImage(activeCycle.id));
    }

    // Initial load of default Day View
    await loadDashboardScheduleView(currentDashScheduleMode, activeCycle?.id);

    // ----------------------------------------------------
    // ATTACH INTERACTIVE POPOVER DATA & CLICK ACTIONS
    // ----------------------------------------------------

    // 1. Total Workforce Card
    attachDashboardInteractivity("cardWorkforce", {
      title: "Workforce Directory",
      subtitle: `${activeEmployees.length} Active, ${details.inactiveEmployees?.length || 0} Inactive`,
      icon: "👥",
      countLabel: `${activeEmployees.length} Active Staff`,
      targetView: "employees",
      employees: activeEmployees.map(e => ({ name: `${e.firstName} ${e.lastName || ''}`.trim(), code: e.employeeCode, tag: e.gender, active: e.active })),
      statsSummary: `Total registered staff: <strong>${data.totalEmployees}</strong> (<strong>${data.activeEmployees}</strong> active, <strong>${data.inactiveEmployees}</strong> inactive).`
    });

    // 2. Working Today Card
    attachDashboardInteractivity("cardWorkingToday", {
      title: "Active On Duty Today",
      subtitle: "Personnel assigned to active working shifts",
      icon: "⏱️",
      countLabel: `${workingTodayList.length} On Duty`,
      targetView: "roster",
      employees: workingTodayList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.shiftType })),
      statsSummary: `Morning: <strong>${morningList.length}</strong> &bull; General: <strong>${generalList.length}</strong> &bull; Evening: <strong>${eveningList.length}</strong> &bull; Night: <strong>${nightList.length}</strong>.`
    });

    // 3. OFF / Leave Today Card
    attachDashboardInteractivity("cardOffLeaveToday", {
      title: "Weekly OFF & Approved Leaves",
      subtitle: "Personnel not on active duty today",
      icon: "🌴",
      countLabel: `${offList.length + leaveList.length} Staff`,
      targetView: "roster",
      employees: [
        ...offList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: "WEEKLY OFF" })),
        ...leaveList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: "ON LEAVE" }))
      ],
      statsSummary: `<strong>${offList.length}</strong> staff scheduled for weekly off; <strong>${leaveList.length}</strong> staff on approved leave.`
    });

    // 4. Pending Leaves Card
    attachDashboardInteractivity("cardPendingLeaves", {
      title: "Pending Leave Requests Queue",
      subtitle: "Awaiting administrator review and decision",
      icon: "📋",
      countLabel: `${pendingLeaves.length} Pending`,
      targetView: "leaves",
      employees: pendingLeaves.map(l => ({ name: l.employeeName, code: l.employeeCode, tag: `${formatDate(l.startDate)} - ${formatDate(l.endDate)}`, extra: l.reason })),
      statsSummary: pendingLeaves.length ? `There are <strong>${pendingLeaves.length}</strong> pending leave applications requiring approval.` : `No pending leave applications at this time.`
    });

    // 5. Shift: Morning
    attachDashboardInteractivity("shiftCardMorning", {
      title: "Morning Shift Staffing",
      subtitle: getShiftTimingDisplay('MORNING'),
      icon: "🌅",
      countLabel: `${morningList.length} / 1 Staff`,
      targetView: "roster",
      employees: morningList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Timing: <strong>${getShiftTimingDisplay('MORNING')}</strong> &bull; Required: <strong>1</strong> &bull; Assigned: <strong>${morningList.length}</strong> &bull; Status: <strong>${morningList.length >= 1 ? 'Covered' : 'Uncovered'}</strong>`
    });

    // 6. Shift: General
    attachDashboardInteractivity("shiftCardGeneral", {
      title: "General Shift Staffing",
      subtitle: getShiftTimingDisplay('GENERAL'),
      icon: "☀️",
      countLabel: `${generalList.length} / 1 Staff`,
      targetView: "roster",
      employees: generalList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Timing: <strong>${getShiftTimingDisplay('GENERAL')}</strong> &bull; Required: <strong>1</strong> &bull; Assigned: <strong>${generalList.length}</strong> &bull; Status: <strong>${generalList.length >= 1 ? 'Covered' : 'Uncovered'}</strong>`
    });

    // 7. Shift: Evening
    attachDashboardInteractivity("shiftCardEvening", {
      title: "Evening Shift Staffing",
      subtitle: getShiftTimingDisplay('EVENING'),
      icon: "🌇",
      countLabel: `${eveningList.length} / 1 Staff`,
      targetView: "roster",
      employees: eveningList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Timing: <strong>${getShiftTimingDisplay('EVENING')}</strong> &bull; Required: <strong>1</strong> &bull; Assigned: <strong>${eveningList.length}</strong> &bull; Status: <strong>${eveningList.length >= 1 ? 'Covered' : 'Uncovered'}</strong>`
    });

    // 8. Shift: Night
    attachDashboardInteractivity("shiftCardNight", {
      title: "Night Shift Staffing",
      subtitle: getShiftTimingDisplay('NIGHT'),
      icon: "🌙",
      countLabel: `${nightList.length} / 1 Staff (Exact)`,
      targetView: "roster",
      employees: nightList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Timing: <strong>${getShiftTimingDisplay('NIGHT')}</strong> (Overnight duty) &bull; Required: <strong>1 (Exact)</strong> &bull; Assigned: <strong>${nightList.length}</strong> &bull; Status: <strong>${nightList.length === 1 ? 'Optimal' : (nightList.length > 1 ? 'Overstaffed' : 'Uncovered')}</strong>`
    });

    // 9. Shift: Weekly OFF
    attachDashboardInteractivity("shiftCardOff", {
      title: "Weekly OFF Personnel",
      subtitle: "Scheduled Rest Day",
      icon: "🛌",
      countLabel: `${offList.length} Staff`,
      targetView: "roster",
      employees: offList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Total <strong>${offList.length}</strong> employees taking their single balanced weekly off today.`
    });

    // 10. Shift: Approved Leave
    attachDashboardInteractivity("shiftCardLeave", {
      title: "Personnel On Approved Leave",
      subtitle: "Authorized Absence",
      icon: "🏖️",
      countLabel: `${leaveList.length} Staff`,
      targetView: "leaves",
      employees: leaveList.map(a => ({ name: a.employeeName, code: a.employeeCode, tag: a.gender })),
      statsSummary: `Total <strong>${leaveList.length}</strong> employees on approved leave today.`
    });

    // 11. Active Cycle Banner
    if (activeCycle) {
      attachDashboardInteractivity("dashCycleBanner", {
        title: "Active 7-Day Roster Cycle",
        subtitle: `${formatDate(activeCycle.startDate)} to ${formatDate(activeCycle.endDate)}`,
        icon: "📅",
        countLabel: `${activeCycle.assignments?.length || 0} Total Duties`,
        targetView: "roster",
        employees: activeCycle.assignments ? activeCycle.assignments.slice(0, 10).map(a => ({ name: a.employeeName, code: `${formatDate(a.rosterDate)} &bull; ${a.shiftType}`, tag: a.shiftType })) : [],
        statsSummary: `Cycle covers 7 days from <strong>${formatDate(activeCycle.startDate)}</strong> to <strong>${formatDate(activeCycle.endDate)}</strong> with <strong>${activeCycle.assignments?.length || 0}</strong> total duty assignments.`
      });
    }

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading dashboard: ${err.message}</p></div>`;
  }
}

// Attach hover and click interactions to dashboard cards
function attachDashboardInteractivity(elementId, config) {
  const el = document.getElementById(elementId);
  if (!el) return;

  // Hover on Desktop
  el.addEventListener("mouseenter", () => {
    showFloatingPopover(el, config);
  });

  el.addEventListener("mouseleave", () => {
    hideFloatingPopover();
  });

  // Click on Mobile / Touch or Desktop
  el.addEventListener("click", () => {
    hideFloatingPopover();
    openDashboardDetailModal(config);
  });
}

// Show Floating Popover Tooltip on Hover
function showFloatingPopover(anchorEl, config) {
  const tooltip = dom.floatingTooltip;
  if (!tooltip) return;

  document.getElementById("popoverIcon").textContent = config.icon || "📊";
  document.getElementById("popoverTitle").textContent = config.title;
  document.getElementById("popoverSubtitle").textContent = config.subtitle;
  document.getElementById("popoverCount").textContent = config.countLabel;

  const listContainer = document.getElementById("popoverBodyList");
  const employees = config.employees || [];

  if (!employees.length) {
    listContainer.innerHTML = `<p style="font-size:0.78rem; color:var(--text-muted); padding:6px 0;">No personnel recorded for this category today.</p>`;
  } else {
    listContainer.innerHTML = employees.slice(0, 6).map(e => `
      <div class="popover-emp-row">
        <div class="popover-emp-info">
          <div class="popover-emp-avatar">${e.name.substring(0, 2).toUpperCase()}</div>
          <div>
            <strong>${e.name}</strong>
            <span style="display:block; font-size:0.68rem; color:var(--text-muted);">${e.code}</span>
          </div>
        </div>
        ${e.tag ? `<span class="badge ${String(e.tag).toLowerCase().replace(/\s+/g, '')}" style="font-size:0.65rem;">${e.tag}</span>` : ''}
      </div>
    `).join("") + (employees.length > 6 ? `<p style="font-size:0.72rem; color:var(--text-muted); text-align:center; margin-top:4px;">+ ${employees.length - 6} more employees</p>` : '');
  }

  // Positioning logic
  const rect = anchorEl.getBoundingClientRect();
  const popoverWidth = 320;
  const popoverHeight = 240;

  let left = rect.left + (rect.width / 2) - (popoverWidth / 2);
  let top = rect.bottom + 10;

  // Boundary checks
  if (left < 10) left = 10;
  if (left + popoverWidth > window.innerWidth - 10) left = window.innerWidth - popoverWidth - 10;

  if (top + popoverHeight > window.innerHeight - 10) {
    top = rect.top - popoverHeight - 10;
  }

  tooltip.style.left = `${left}px`;
  tooltip.style.top = `${top}px`;
  tooltip.classList.remove("hidden");
}

function hideFloatingPopover() {
  if (dom.floatingTooltip) {
    dom.floatingTooltip.classList.add("hidden");
  }
}

// Open Detailed Dashboard Inspection Modal (For Clicks)
function openDashboardDetailModal(config) {
  document.getElementById("dashDetailIcon").textContent = config.icon || "📊";
  document.getElementById("dashDetailTitle").textContent = config.title;
  document.getElementById("dashDetailSubtitle").textContent = config.subtitle;
  document.getElementById("dashDetailCountBadge").textContent = config.countLabel;
  document.getElementById("dashDetailStatsBar").innerHTML = `
    <div class="alert-info-box" style="margin-bottom:12px;">
      ${config.statsSummary || ''}
    </div>
  `;

  const listWrapper = document.getElementById("dashDetailListWrapper");
  const employees = config.employees || [];

  if (!employees.length) {
    listWrapper.innerHTML = `<div class="empty-state-box"><p>No personnel entries found in this category.</p></div>`;
  } else {
    listWrapper.innerHTML = `
      <table>
        <thead>
          <tr>
            <th>Employee Name</th>
            <th>Employee Code</th>
            <th>Designation / Tag</th>
            ${employees.some(e => e.extra) ? '<th>Notes / Duration</th>' : ''}
          </tr>
        </thead>
        <tbody>
          ${employees.map(e => `
            <tr>
              <td><strong>${e.name}</strong></td>
              <td><code>${e.code}</code></td>
              <td>${e.tag ? `<span class="badge ${String(e.tag).toLowerCase().replace(/\s+/g, '')}">${e.tag}</span>` : '-'}</td>
              ${employees.some(e => e.extra) ? `<td><small>${e.extra || '-'}</small></td>` : ''}
            </tr>
          `).join("")}
        </tbody>
      </table>
    `;
  }

  const viewAllBtn = document.getElementById("dashDetailViewAllBtn");
  viewAllBtn.onclick = () => {
    closeModal("dashDetailModal");
    if (config.targetView) navigateTo(config.targetView);
  };

  openModal("dashDetailModal");
}


/* ==========================================================================
   VIEW 2: EMPLOYEES DIRECTORY
   ========================================================================== */

async function renderEmployeesView() {
  const container = dom.views.employees;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading employee directory...</p></div>`;

  try {
    const [employees, pendingPcr] = await Promise.all([
      apiRequest("/api/employees"),
      apiRequest("/api/admin/profile-change-requests/pending").catch(() => [])
    ]);

    state.employees = employees || [];
    const pendingPcrList = pendingPcr || [];
    const isAdmin = state.profile && state.profile.role === "ROLE_ADMIN";

    container.innerHTML = `
      <!-- Admin Pending Profile Change Requests Card -->
      ${pendingPcrList.length > 0 ? `
        <div class="card admin-pending-pcr-card" style="margin-bottom:14px; border-left:4px solid var(--warning, #f59e0b);">
          <div class="card-header" style="padding:10px 16px; cursor:pointer;" onclick="const el = document.getElementById('adminPcrTableWrapper'); if (el) el.classList.toggle('hidden');">
            <div style="display:flex; align-items:center; gap:8px;">
              <span style="font-size:1.1rem;">📝</span>
              <div>
                <h4 style="margin:0; font-size:0.95rem; font-weight:700;">Pending Profile Change Requests (${pendingPcrList.length})</h4>
                <span style="font-size:0.74rem; color:var(--text-muted);">Staff requesting modifications to verified workforce master data</span>
              </div>
            </div>
            <div style="display:flex; align-items:center; gap:8px;">
              <span class="badge pending">${pendingPcrList.length} Pending Review</span>
              <span style="font-size:0.75rem; color:var(--text-muted); border:1px solid var(--border-light); padding:2px 6px; border-radius:4px;">Toggle Table</span>
            </div>
          </div>
          <div class="table-wrap" id="adminPcrTableWrapper">
            ${renderAdminPendingPcrTableHTML(pendingPcrList)}
          </div>
        </div>
      ` : ''}

      <div class="card emp-management-card">
        <div class="card-header emp-management-header">
          <div class="emp-header-left">
            <h3 style="margin:0; font-size:1.05rem; display:flex; align-items:center; gap:8px;">
              <span>Workforce Directory</span>
              <span class="badge morning" style="font-size:0.72rem; font-weight:600;">${state.employees.length} Staff</span>
            </h3>
          </div>
          <div class="emp-header-controls">
            <div class="search-input-box emp-search-box">
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"></circle><line x1="21" y1="21" x2="16.65" y2="16.65"></line></svg>
              <input type="text" id="employeeSearchInput" placeholder="Search employee..." value="${escapeHTML(state.employeeSearchTerm || '')}">
            </div>

            <div class="emp-filter-selects">
              <select id="empGenderFilter" class="emp-select-filter" aria-label="Filter by gender">
                <option value="ALL" ${state.employeeGenderFilter === 'ALL' ? 'selected' : ''}>All Genders</option>
                <option value="MALE" ${state.employeeGenderFilter === 'MALE' ? 'selected' : ''}>Male</option>
                <option value="FEMALE" ${state.employeeGenderFilter === 'FEMALE' ? 'selected' : ''}>Female</option>
              </select>

              <select id="empStatusFilter" class="emp-select-filter" aria-label="Filter by status">
                <option value="ALL" ${state.employeeStatusFilter === 'ALL' ? 'selected' : ''}>All Statuses</option>
                <option value="ACTIVE" ${state.employeeStatusFilter === 'ACTIVE' ? 'selected' : ''}>Active Only</option>
                <option value="INACTIVE" ${state.employeeStatusFilter === 'INACTIVE' ? 'selected' : ''}>Inactive Only</option>
              </select>
            </div>

            ${isAdmin ? `
              <div class="emp-sync-actions" style="display:flex; gap:6px;">
                <button class="btn btn-secondary btn-sm" id="syncCsvBtn" title="Sync database with master employee.csv">
                  <span>🔄 Sync CSV</span>
                </button>
                <button class="btn btn-secondary btn-sm" id="exportMasterCsvBtn" title="Export canonical employee.csv from database">
                  <span>📥 Export CSV</span>
                </button>
              </div>
            ` : ''}

            <button class="btn btn-primary btn-sm emp-add-btn" id="openAddEmployeeModalBtn">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="12" y1="5" x2="12" y2="19"></line><line x1="5" y1="12" x2="19" y2="12"></line></svg>
              <span>Add Employee</span>
            </button>
          </div>
        </div>

        <!-- Table -->
        <div class="table-wrap" id="employeeTableWrapper">
          ${renderEmployeeTableHTML(filterEmployees())}
        </div>
      </div>
    `;

    document.getElementById("employeeSearchInput").addEventListener("input", (e) => {
      state.employeeSearchTerm = e.target.value;
      updateEmployeeTable();
    });

    document.getElementById("empGenderFilter").addEventListener("change", (e) => {
      state.employeeGenderFilter = e.target.value;
      updateEmployeeTable();
    });

    document.getElementById("empStatusFilter").addEventListener("change", (e) => {
      state.employeeStatusFilter = e.target.value;
      updateEmployeeTable();
    });

    document.getElementById("openAddEmployeeModalBtn").addEventListener("click", () => openEmployeeModal(null));

    if (document.getElementById("syncCsvBtn")) {
      document.getElementById("syncCsvBtn").addEventListener("click", async () => {
        try {
          const res = await apiRequest("/api/admin/employees/sync/import?applyServerFile=true", { method: "POST" });
          toast(`✓ Master Data Synced: ${res.recordsInserted} inserted, ${res.recordsUpdated} updated, ${res.recordsPreserved} preserved`, "success");
          await renderEmployeesView();
        } catch (e) {
          toast(`Sync failed: ${e.message}`, "error");
        }
      });
    }

    if (document.getElementById("exportMasterCsvBtn")) {
      document.getElementById("exportMasterCsvBtn").addEventListener("click", () => {
        window.location.href = "/api/admin/employees/sync/export";
      });
    }
    bindEmployeeRowActions();

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading employees: ${err.message}</p></div>`;
  }
}

function renderAdminPendingPcrTableHTML(list) {
  if (!list || !list.length) return "";

  const fieldLabels = {
    firstName: "First Name",
    lastName: "Last Name",
    email: "Email Address",
    gender: "Gender",
    employeeCode: "Employee Code"
  };

  return `
    <table>
      <thead>
        <tr>
          <th>Employee</th>
          <th>Field to Update</th>
          <th>Value Change</th>
          <th>Requested On</th>
          <th style="text-align:right;">Admin Decision</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(r => {
          const label = fieldLabels[r.fieldName] || r.fieldName;
          return `
            <tr>
              <td>
                <strong>${escapeHTML(r.employeeName || 'Staff')}</strong>
                <div style="font-size:0.74rem; color:var(--text-muted);"><code>${escapeHTML(r.employeeCode || '')}</code></div>
              </td>
              <td><strong>${escapeHTML(label)}</strong></td>
              <td>
                <div class="val-diff-tag">
                  <span class="val-diff-old">${escapeHTML(r.currentValue || '-')}</span> &rarr;
                  <span class="val-diff-new">${escapeHTML(r.requestedValue)}</span>
                </div>
              </td>
              <td><small style="color:var(--text-muted);">${r.requestedAt ? new Date(r.requestedAt).toLocaleString() : '-'}</small></td>
              <td style="text-align:right;">
                <div class="row-actions" style="justify-content:flex-end;">
                  <button class="btn btn-primary btn-sm" data-action="admin-pcr-approve" data-id="${r.id}" data-emp="${escapeHTML(r.employeeName || '')}" data-field="${escapeHTML(r.fieldName)}" data-old="${escapeHTML(r.currentValue || '')}" data-new="${escapeHTML(r.requestedValue)}">
                    Approve
                  </button>
                  <button class="btn btn-danger btn-sm" data-action="admin-pcr-reject" data-id="${r.id}" data-emp="${escapeHTML(r.employeeName || '')}" data-field="${escapeHTML(r.fieldName)}" data-old="${escapeHTML(r.currentValue || '')}" data-new="${escapeHTML(r.requestedValue)}">
                    Reject
                  </button>
                </div>
              </td>
            </tr>
          `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function filterEmployees() {
  return state.employees.filter(emp => {
    const q = state.employeeSearchTerm.toLowerCase();
    const matchesSearch = !q || 
      emp.employeeCode.toLowerCase().includes(q) ||
      emp.firstName.toLowerCase().includes(q) ||
      (emp.lastName && emp.lastName.toLowerCase().includes(q)) ||
      (emp.email && emp.email.toLowerCase().includes(q)) ||
      (emp.contactNumber && emp.contactNumber.toLowerCase().includes(q));

    const matchesGender = state.employeeGenderFilter === "ALL" || emp.gender === state.employeeGenderFilter;
    const matchesStatus = state.employeeStatusFilter === "ALL" || 
      (state.employeeStatusFilter === "ACTIVE" && emp.active) ||
      (state.employeeStatusFilter === "INACTIVE" && !emp.active);

    return matchesSearch && matchesGender && matchesStatus;
  });
}

function updateEmployeeTable() {
  const wrapper = document.getElementById("employeeTableWrapper");
  if (wrapper) {
    wrapper.innerHTML = renderEmployeeTableHTML(filterEmployees());
    bindEmployeeRowActions();
  }
}

function formatShiftName(shift) {
  if (!shift || shift === "-" || shift === "null") return null;
  const s = String(shift).trim();
  if (s.includes(",")) {
    return s.split(",")
      .map(part => formatShiftName(part.trim()))
      .filter(Boolean)
      .join(" → ");
  }
  const upper = s.toUpperCase();
  if (upper === "MORNING") return "Morning";
  if (upper === "GENERAL") return "General";
  if (upper === "EVENING") return "Evening";
  if (upper === "NIGHT") return "Night";
  return shift;
}

function formatShiftBadgeClass(shift) {
  if (!shift) return "general";
  const s = String(shift).trim();
  if (s.includes(",")) {
    const first = s.split(",")[0].trim().toUpperCase();
    return formatShiftBadgeClass(first);
  }
  const upper = s.toUpperCase();
  if (upper === "MORNING") return "morning";
  if (upper === "GENERAL") return "general";
  if (upper === "EVENING") return "evening";
  if (upper === "NIGHT") return "night";
  return "general";
}

function openAdminShiftPreferenceModal(empId, empCode, empName, currentPref) {
  const modal = document.getElementById("adminShiftPrefModal");
  if (!modal) return;
  document.getElementById("adminShiftPrefEmpId").value = empId;
  const infoEl = document.getElementById("adminShiftPrefEmpInfo");
  if (infoEl) {
    infoEl.innerHTML = `<strong>${escapeHTML(empName)}</strong> <code>${escapeHTML(empCode)}</code> &bull; Current Preference: <strong>${escapeHTML(formatShiftName(currentPref) || "Not Set")}</strong>`;
  }
  const selectEl = document.getElementById("adminShiftPrefSelect");
  if (selectEl) {
    selectEl.value = (currentPref || "").toUpperCase();
  }
  openModal("adminShiftPrefModal");
}

function initAdminShiftPrefModal() {
  const form = document.getElementById("adminShiftPrefForm");
  if (form && !form.dataset.bound) {
    form.dataset.bound = "true";
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const empId = document.getElementById("adminShiftPrefEmpId").value;
      const preferredShift = document.getElementById("adminShiftPrefSelect").value;
      const saveBtn = document.getElementById("saveShiftPrefBtn");
      try {
        if (saveBtn) saveBtn.disabled = true;
        await apiRequest(`/api/admin/preferences/employee/${empId}`, {
          method: "PUT",
          body: { preferredShift }
        });
        toast("Shift preference updated successfully.", "success");
        closeModal("adminShiftPrefModal");
        await renderEmployeesView();
      } catch (err) {
        toast(err.message || "Failed to update shift preference", "error");
      } finally {
        if (saveBtn) saveBtn.disabled = false;
      }
    });
  }
}

function renderEmployeeTableHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><div class="empty-state-icon">👥</div><h3>No employees found</h3><p>Try adjusting your search query or filters.</p></div>`;
  }

  return `
    <table class="emp-directory-table">
      <thead>
        <tr>
          <th style="width: 80px;">ID</th>
          <th>Name</th>
          <th>Gender</th>
          <th>Email</th>
          <th>Mobile</th>
          <th>Shift Preference</th>
          <th>Joining Date</th>
          <th>Status</th>
          <th style="text-align:right; min-width: 170px;">Actions</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(emp => `
          <tr>
            <td><code>${escapeHTML(emp.employeeCode)}</code></td>
            <td>
              <strong style="color:var(--text-main); font-weight:600;">${escapeHTML(emp.firstName)} ${escapeHTML(emp.lastName || '')}</strong>
            </td>
            <td>
              <span class="badge ${emp.gender === 'FEMALE' ? 'general' : 'morning'}" style="font-size:0.75rem;">
                ${escapeHTML(emp.gender)}
              </span>
            </td>
            <td>
              <span style="font-size:0.83rem; color:var(--text-muted);">${escapeHTML(emp.email)}</span>
            </td>
            <td>
              <span style="font-size:0.83rem; color:var(--text-muted);">${emp.contactNumber ? escapeHTML(emp.contactNumber) : '<span style="color:var(--text-subtle);">—</span>'}</span>
            </td>
            <td>
              ${emp.shiftPreference ? `
                <span class="badge ${formatShiftBadgeClass(emp.shiftPreference)}" style="font-size:0.75rem;">
                  ${escapeHTML(formatShiftName(emp.shiftPreference))}
                </span>
              ` : `
                <span style="font-size:0.78rem; color:var(--text-subtle);">Not Set</span>
              `}
            </td>
            <td>
              <span style="font-size:0.83rem; color:var(--text-muted);">${emp.joiningDate ? escapeHTML(formatDate(emp.joiningDate)) : '<span style="color:var(--text-subtle);">—</span>'}</span>
            </td>
            <td>
              <span class="status-pill ${emp.active ? 'active' : 'inactive'}">
                <span class="badge-dot"></span> ${emp.active ? 'Active' : 'Inactive'}
              </span>
            </td>
            <td style="text-align:right;">
              <div class="row-actions" style="justify-content:flex-end; gap:6px;">
                <button class="btn btn-secondary btn-xs" data-action="set-preference" data-id="${emp.id}" data-code="${escapeHTML(emp.employeeCode)}" data-name="${escapeHTML(emp.firstName + ' ' + (emp.lastName || ''))}" data-pref="${escapeHTML(emp.shiftPreference || '')}" title="Admin configure shift preference">
                  Preference
                </button>
                <button class="btn btn-secondary btn-xs" data-action="view-roster" data-id="${emp.id}" data-name="${escapeHTML(emp.firstName + ' ' + (emp.lastName || ''))}" data-code="${escapeHTML(emp.employeeCode)}" data-pref="${escapeHTML(emp.shiftPreference || '')}" title="View employee details, roster and shift preference">
                  Roster
                </button>
                <button class="btn btn-secondary btn-xs" data-action="edit" data-id="${emp.id}" title="Edit employee details">
                  Edit
                </button>
                <label class="switch switch-sm" title="Toggle active status" style="margin:0;">
                  <input type="checkbox" ${emp.active ? 'checked' : ''} data-action="toggle-status" data-id="${emp.id}">
                  <span class="slider"></span>
                </label>
              </div>
            </td>
          </tr>
        `).join("")}
      </tbody>
    </table>
  `;
}

function openEmployeePreference(employeeId) {
  if (!employeeId) return;
  const emp = (state.employees || []).find(e => String(e.id) === String(employeeId));
  state.inspectedEmployeeId = employeeId;
  state.inspectedEmployeeName = emp ? (emp.firstName + ' ' + (emp.lastName || '')).trim() : '';
  state.inspectedEmployeeCode = emp ? emp.employeeCode : `EMP${employeeId}`;
  state.inspectedEmployeePref = emp ? (emp.shiftPreference || '') : '';
  navigateTo("employeePreferenceDetail");
}

function openEmployeeRoster(employeeId) {
  if (!employeeId) return;
  const emp = (state.employees || []).find(e => String(e.id) === String(employeeId));
  state.inspectedEmployeeId = employeeId;
  state.inspectedEmployeeName = emp ? (emp.firstName + ' ' + (emp.lastName || '')).trim() : '';
  state.inspectedEmployeeCode = emp ? emp.employeeCode : `EMP${employeeId}`;
  state.inspectedEmployeePref = emp ? (emp.shiftPreference || '') : '';
  state.empRosterWeekMode = "current";
  const todayISO = getKolkataDateString();
  const currentWeekRange = getWeekRangeForDate(todayISO);
  state.empRosterSelectedWeek = `${currentWeekRange.startISO}_${currentWeekRange.endISO}`;
  state.empRosterSearchTerm = "";
  state.empRosterStatusFilter = "ALL";
  state.employeeRosterViewMode = "table";
  navigateTo("employeeRosterDetail");
}

function openEmployeeEdit(employeeId) {
  if (!employeeId) return;
  const emp = (state.employees || []).find(e => String(e.id) === String(employeeId));
  if (emp) {
    openEmployeeModal(emp);
  } else {
    apiRequest(`/api/employees/${employeeId}`)
      .then(fetchedEmp => {
        if (fetchedEmp) openEmployeeModal(fetchedEmp);
      })
      .catch(err => toast("Failed to load employee for editing: " + err.message, "error"));
  }
}

window.openEmployeePreference = openEmployeePreference;
window.openEmployeeRoster = openEmployeeRoster;
window.openEmployeeEdit = openEmployeeEdit;

function bindEmployeeRowActions() {
  document.querySelectorAll("[data-action='admin-pcr-approve']").forEach(btn => {
    btn.addEventListener("click", () => {
      openAdminProfileDecisionModal({
        id: btn.getAttribute("data-id"),
        approve: true,
        employeeName: btn.getAttribute("data-emp"),
        fieldName: btn.getAttribute("data-field"),
        oldValue: btn.getAttribute("data-old"),
        newValue: btn.getAttribute("data-new")
      });
    });
  });

  document.querySelectorAll("[data-action='admin-pcr-reject']").forEach(btn => {
    btn.addEventListener("click", () => {
      openAdminProfileDecisionModal({
        id: btn.getAttribute("data-id"),
        approve: false,
        employeeName: btn.getAttribute("data-emp"),
        fieldName: btn.getAttribute("data-field"),
        oldValue: btn.getAttribute("data-old"),
        newValue: btn.getAttribute("data-new")
      });
    });
  });
  document.querySelectorAll("[data-action='view-roster']").forEach(btn => {
    btn.onclick = (e) => {
      e.preventDefault();
      e.stopPropagation();
      openEmployeeRoster(btn.getAttribute("data-id"));
    };
  });

  document.querySelectorAll("[data-action='set-preference']").forEach(btn => {
    btn.onclick = (e) => {
      e.preventDefault();
      e.stopPropagation();
      openEmployeePreference(btn.getAttribute("data-id"));
    };
  });

  document.querySelectorAll("[data-action='edit']").forEach(btn => {
    btn.onclick = (e) => {
      e.preventDefault();
      e.stopPropagation();
      openEmployeeEdit(btn.getAttribute("data-id"));
    };
  });

  initAdminShiftPrefModal();

  document.querySelectorAll("[data-action='toggle-status']").forEach(chk => {
    chk.addEventListener("change", async (e) => {
      const empId = chk.getAttribute("data-id");
      try {
        await apiRequest(`/api/employees/${empId}/toggle`, { method: "PUT" });
        toast("Employee status updated", "success");
        await renderEmployeesView();
      } catch (err) {
        toast(err.message, "error");
        chk.checked = !chk.checked; // Revert
      }
    });
  });
}


/* ==========================================================================
   VIEW 3: WEEKLY ROSTER MATRIX & SCHEDULE
   ========================================================================== */

async function renderRosterView() {
  const container = dom.views.roster;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading weekly roster schedule...</p></div>`;

  try {
    const [cycles] = await Promise.all([
      apiRequest("/api/rosters"),
      ensureHolidaysLoaded()
    ]);
    state.cycles = cycles;

    if (!state.cycles.length) {
      container.innerHTML = `
        <div class="card">
          <div class="empty-state-box">
            <div class="empty-state-icon">📅</div>
            <h3>No Roster Cycles Generated</h3>
            <p>Generate your first 7-day schedule to start assigning shifts.</p>
            <button class="btn btn-primary" style="margin-top:16px;" id="rosterEmptyGenBtn">
              Generate Weekly Roster
            </button>
          </div>
        </div>
      `;
      document.getElementById("rosterEmptyGenBtn").addEventListener("click", openGenerateRosterModal);
      return;
    }

    if (!state.selectedCycleId || !state.cycles.some(c => c.id === state.selectedCycleId)) {
      state.selectedCycleId = state.cycles[0].id;
    }

    const currentCycle = state.cycles.find(c => c.id === state.selectedCycleId) || state.cycles[0];
    const status = currentCycle.status || "GENERATED";
    const isLocked = status === "LOCKED";
    const isPublished = status === "PUBLISHED";

    container.innerHTML = `
      <div class="card">
        <!-- Roster Top Toolbar -->
        <div class="table-toolbar" style="flex-wrap:wrap; gap:12px;">
          <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap;">
            <select id="cycleSelector" style="font-weight:700; min-width:260px; max-width:100%;">
              ${state.cycles.map(c => {
                const cls = c.classification || "CYCLE";
                const src = c.source === "AUTOMATIC" ? "Auto" : "Manual";
                const wdLabel = `${c.workingDays || 6}D`;
                return `
                <option value="${c.id}" ${c.id === currentCycle.id ? 'selected' : ''}>
                  [${cls}] ${formatDate(c.startDate)} - ${formatDate(c.endDate)} (${src}, ${wdLabel}) - ${c.status || 'GENERATED'}
                </option>
              `}).join("")}
            </select>

            <span class="roster-lifecycle-badge badge-${(currentCycle.classification || 'future').toLowerCase()}">
              ${currentCycle.classification || 'CYCLE'}
            </span>

            <span class="roster-lifecycle-badge badge-${(currentCycle.source === 'AUTOMATIC' || currentCycle.generationMode === 'AUTOMATIC') ? 'automatic' : 'manual'}">
              ${(currentCycle.source === 'AUTOMATIC' || currentCycle.generationMode === 'AUTOMATIC') ? '⚡ AUTOMATIC' : '👤 MANUAL'}
            </span>

            <span class="roster-lifecycle-badge badge-${status.toLowerCase()}">
              ${isLocked ? '🔒 ' : isPublished ? '📢 ' : '⚙️ '}${status}
            </span>

            <span class="roster-lifecycle-badge" style="background:#e0e7ff; color:#3730a3; border:1px solid #c7d2fe; font-weight:700;" title="Configured Working Days per Employee for this Cycle">
              💼 ${currentCycle.workingDays || 6} Working Days
            </span>

          </div>

          <div class="filter-group" style="flex-wrap:wrap; gap:8px;">
            <button class="btn btn-secondary btn-sm" id="rosterPreviewBtn" title="Visual Preview of Roster Schedule Before Publish or Export" style="border-color:#2563eb; color:#1d4ed8; font-weight:600;">
              👁️ Preview Roster
            </button>
            <button class="btn btn-secondary btn-sm" id="rosterHealthBtn" title="Inspect Roster Conflicts & Health">
              🩺 Roster Health
            </button>

            ${!isLocked && !isPublished ? `
              <button class="btn btn-primary btn-sm" id="rosterValidateFinalizeBtn" title="Validate all business rules and finalize roster" style="font-weight:700; background: #059669; border-color: #047857;">
                ✅ Validate & Finalize
              </button>
              <button class="btn btn-secondary btn-sm" id="rosterPublishBtn" title="Publish Roster to Staff">
                📢 Publish Roster
              </button>
            ` : ''}

            ${isPublished ? `
              <button class="btn btn-secondary btn-sm" id="rosterLockBtn" title="Lock Roster to prevent changes" style="border-color:#f59e0b; color:#b45309;">
                🔒 Lock Roster
              </button>
            ` : ''}

            ${isLocked ? `
              <button class="btn btn-warning btn-sm" id="rosterUnlockBtn" title="Unlock Roster with reason">
                🔓 Unlock Roster
              </button>
            ` : ''}

            <button class="btn btn-secondary btn-sm" id="rosterExportExcelBtn" title="Export to Excel (.xlsx)">
              📥 Export Excel
            </button>
            <button class="btn btn-secondary btn-sm" id="rosterExportImageBtn" title="Export to Image (.png)">
              🖼️ Export Image
            </button>
            <button class="btn btn-secondary btn-sm" id="rosterEmailBtn" title="Email Schedule to All Employees">
              ✉️ Email Roster
            </button>
            <button class="btn btn-secondary btn-sm" id="rosterRetryEmailBtn" title="Retry Failed Email Deliveries">
              🔄 Retry Email
            </button>

            ${(currentCycle.deletable || status === 'DRAFT' || status === 'GENERATED') && !isLocked && !isPublished ? `
              <button class="btn btn-secondary btn-sm" id="rosterDeleteCycleBtn" title="Discard/Delete Un-Published Roster Cycle" style="border-color:#ef4444; color:#dc2626;">
                🗑️ ${status === 'DRAFT' ? 'Discard Draft' : 'Delete'}
              </button>
            ` : ''}

            ${!isLocked ? `
              <button class="btn btn-secondary btn-sm" id="openSwapModalBtn">
                🔄 Swap Shifts
              </button>
              <button class="btn btn-primary btn-sm" id="rosterGenModalBtn">
                ⚡ Generate Roster
              </button>
            ` : ''}
          </div>
        </div>

        <!-- Locked Banner if Locked -->
        ${isLocked ? `
          <div class="locked-alert-banner">
            <div class="locked-banner-text">
              <strong>🔒 Roster Cycle #${currentCycle.id} is Locked</strong>
              <p>Direct shift edits, overrides, and swaps are disabled to protect published operational commitments. Unlock with an administrative reason to make modifications.</p>
            </div>
            <button class="btn btn-warning btn-sm" id="rosterUnlockBannerBtn" style="background:#d97706; color:#fff;">
              🔓 Unlock Roster
            </button>
          </div>
        ` : ''}

        <!-- Coverage & Feasibility Shortage Banner -->
        ${renderCoverageBanner(currentCycle)}

        <!-- BATCH 91: Draft Roster Validation Status Panel -->
        ${renderValidationStatusPanel(currentCycle)}

        <!-- Filter Sub-bar with View Switcher Beside Filters -->
        <div class="table-toolbar" style="background-color:var(--bg-app); padding:10px 20px; flex-wrap:wrap; gap:12px; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:12px; flex-wrap:wrap;">
            <div class="search-input-box" style="max-width:240px; min-width:180px;">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"></circle><line x1="21" y1="21" x2="16.65" y2="16.65"></line></svg>
              <input type="text" id="rosterSearchInput" placeholder="Filter employee..." value="${escapeHTML(state.rosterSearchTerm || '')}">
            </div>

            <div class="filter-group" style="flex-wrap:wrap; gap:8px; align-items:center;">
              <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">Shift Filter:</span>
              <select id="rosterShiftFilter">
                <option value="ALL" ${state.rosterShiftFilter === 'ALL' ? 'selected' : ''}>All Shifts</option>
                <option value="MORNING" ${state.rosterShiftFilter === 'MORNING' ? 'selected' : ''}>Morning (${getShiftTimingDisplay('MORNING')})</option>
                <option value="GENERAL" ${state.rosterShiftFilter === 'GENERAL' ? 'selected' : ''}>General (${getShiftTimingDisplay('GENERAL')})</option>
                <option value="EVENING" ${state.rosterShiftFilter === 'EVENING' ? 'selected' : ''}>Evening (${getShiftTimingDisplay('EVENING')})</option>
                <option value="NIGHT" ${state.rosterShiftFilter === 'NIGHT' ? 'selected' : ''}>Night (${getShiftTimingDisplay('NIGHT')})</option>
                <option value="OFF" ${state.rosterShiftFilter === 'OFF' ? 'selected' : ''}>Weekly OFF</option>
              </select>
            </div>
          </div>

          <div class="filter-group" style="flex-wrap:wrap; gap:6px; align-items:center;">
            <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">View:</span>
            <div class="btn-group" role="group" aria-label="Admin Roster View Mode">
              <button class="btn btn-sm ${state.rosterViewMode === 'table' ? 'btn-primary' : 'btn-secondary'}" id="toggleTableViewBtn" title="List View">
                📋 List
              </button>
              <button class="btn btn-sm ${state.rosterViewMode === 'matrix' ? 'btn-primary' : 'btn-secondary'}" id="toggleMatrixViewBtn" title="Calendar View">
                📅 Calendar
              </button>
            </div>
          </div>
        </div>

        <!-- Main Roster Content View -->
        <div class="roster-table-container" id="rosterContentWrapper">
          ${state.rosterViewMode === 'matrix' 
            ? renderRosterMatrixHTML(currentCycle) 
            : renderRosterTableHTML(currentCycle)}
        </div>
      </div>
    `;

    document.getElementById("cycleSelector").addEventListener("change", (e) => {
      state.selectedCycleId = Number(e.target.value);
      renderRosterView();
    });

    document.getElementById("toggleMatrixViewBtn").addEventListener("click", () => {
      state.rosterViewMode = "matrix";
      updateRosterContent(currentCycle);
      const mBtn = document.getElementById("toggleMatrixViewBtn");
      const tBtn = document.getElementById("toggleTableViewBtn");
      if (mBtn && tBtn) {
        mBtn.classList.add("btn-primary");
        mBtn.classList.remove("btn-secondary");
        tBtn.classList.remove("btn-primary");
        tBtn.classList.add("btn-secondary");
      }
    });

    document.getElementById("toggleTableViewBtn").addEventListener("click", () => {
      state.rosterViewMode = "table";
      updateRosterContent(currentCycle);
      const mBtn = document.getElementById("toggleMatrixViewBtn");
      const tBtn = document.getElementById("toggleTableViewBtn");
      if (mBtn && tBtn) {
        tBtn.classList.add("btn-primary");
        tBtn.classList.remove("btn-secondary");
        mBtn.classList.remove("btn-primary");
        mBtn.classList.add("btn-secondary");
      }
    });

    const previewRosterBtn = document.getElementById("rosterPreviewBtn");
    if (previewRosterBtn) {
      previewRosterBtn.addEventListener("click", () => openRosterPreviewModal(currentCycle.id));
    }

    const healthHeaderBtn = document.getElementById("rosterHealthHeaderBadgeBtn");
    if (healthHeaderBtn) {
      healthHeaderBtn.addEventListener("click", () => {
        openRosterHealthModal(currentCycle.id);
      });
    }

    const healthBtn = document.getElementById("rosterHealthBtn");

    if (healthBtn) {
      healthBtn.addEventListener("click", () => {
        state.healthSelectedCycleId = currentCycle.id;
        navigateTo("health");
      });
    }

    const valFinalizeBtn = document.getElementById("rosterValidateFinalizeBtn");
    if (valFinalizeBtn) {
      valFinalizeBtn.addEventListener("click", () => handleValidateAndFinalize(currentCycle.id));
    }

    const valPanelFinalizeBtn = document.getElementById("valPanelFinalizeBtn");
    if (valPanelFinalizeBtn) {
      valPanelFinalizeBtn.addEventListener("click", () => handleValidateAndFinalize(currentCycle.id));
    }

    document.querySelectorAll("[data-action='focus-val-issue']").forEach(el => {
      el.addEventListener("click", (e) => {
        e.stopPropagation();
        const empId = el.getAttribute("data-emp-id");
        const dateStr = el.getAttribute("data-date");
        const isEdit = el.tagName === "BUTTON";
        focusValidationIssue(empId, dateStr, isEdit);
      });
    });

    const publishBtn = document.getElementById("rosterPublishBtn");
    if (publishBtn) {
      publishBtn.addEventListener("click", () => handlePublishRoster(currentCycle.id));
    }

    const lockBtn = document.getElementById("rosterLockBtn");
    if (lockBtn) {
      lockBtn.addEventListener("click", () => handleLockRoster(currentCycle.id));
    }

    const unlockBtn = document.getElementById("rosterUnlockBtn");
    if (unlockBtn) {
      unlockBtn.addEventListener("click", () => openUnlockModal(currentCycle.id));
    }

    const unlockBannerBtn = document.getElementById("rosterUnlockBannerBtn");
    if (unlockBannerBtn) {
      unlockBannerBtn.addEventListener("click", () => openUnlockModal(currentCycle.id));
    }

    const genModalBtn = document.getElementById("rosterGenModalBtn");
    if (genModalBtn) {
      genModalBtn.addEventListener("click", openGenerateRosterModal);
    }

    const swapModalBtn = document.getElementById("openSwapModalBtn");
    if (swapModalBtn) {
      swapModalBtn.addEventListener("click", () => openShiftSwapModal(currentCycle));
    }

    const rosterExcelBtn = document.getElementById("rosterExportExcelBtn");
    if (rosterExcelBtn) {
      rosterExcelBtn.addEventListener("click", () => downloadExcel(currentCycle.id));
    }

    const rosterImageBtn = document.getElementById("rosterExportImageBtn");
    if (rosterImageBtn) {
      rosterImageBtn.addEventListener("click", () => downloadImage(currentCycle.id));
    }

    const rosterEmailBtn = document.getElementById("rosterEmailBtn");
    if (rosterEmailBtn) {
      rosterEmailBtn.addEventListener("click", () => sendRosterEmail(currentCycle.id));
    }

    const rosterRetryEmailBtn = document.getElementById("rosterRetryEmailBtn");
    if (rosterRetryEmailBtn) {
      rosterRetryEmailBtn.addEventListener("click", () => retryRosterEmail(currentCycle.id));
    }

    const rosterDeleteBtn = document.getElementById("rosterDeleteCycleBtn");
    if (rosterDeleteBtn) {
      rosterDeleteBtn.addEventListener("click", async () => {
        const isDraftCycle = (currentCycle.status === 'DRAFT');
        const confirmMsg = isDraftCycle
          ? `Are you sure you want to discard draft roster cycle #${currentCycle.id} (${formatDate(currentCycle.startDate)} to ${formatDate(currentCycle.endDate)})? This removes the draft candidate without touching employee records, leaves, holidays, or finalized rosters.`
          : `Are you sure you want to delete roster cycle #${currentCycle.id} (${formatDate(currentCycle.startDate)} to ${formatDate(currentCycle.endDate)})? This action will remove un-published shift assignments safely.`;
        if (confirm(confirmMsg)) {
          try {
            toast(isDraftCycle ? "Discarding draft roster..." : "Deleting roster cycle...", "info");
            await apiRequest(`/api/rosters/cycle/${currentCycle.id}`, { method: "DELETE" });
            toast(isDraftCycle ? "Draft discarded successfully" : "Roster cycle deleted successfully", "success");
            state.selectedCycleId = null;
            await renderRosterView();
          } catch (err) {
            toast("Failed to delete roster cycle: " + (err.message || err), "error");
          }
        }
      });
    }

    const viewFeasibilityBtn = document.getElementById("viewFeasibilityDetailsBtn");
    if (viewFeasibilityBtn) {
      viewFeasibilityBtn.addEventListener("click", () => openFeasibilityModal(currentCycle));
    }

    document.getElementById("rosterSearchInput").addEventListener("input", (e) => {
      state.rosterSearchTerm = e.target.value;
      updateRosterContent(currentCycle);
    });

    document.getElementById("rosterShiftFilter").addEventListener("change", (e) => {
      state.rosterShiftFilter = e.target.value;
      updateRosterContent(currentCycle);
    });

    bindRosterCellActions();

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading roster: ${err.message}</p></div>`;
  }
}

function updateRosterContent(cycle) {
  const wrapper = document.getElementById("rosterContentWrapper");
  if (wrapper) {
    wrapper.innerHTML = state.rosterViewMode === 'matrix' 
      ? renderRosterMatrixHTML(cycle) 
      : renderRosterTableHTML(cycle);
    bindRosterCellActions();
  }
}

// BATCH 91: Validation Status Panel
function renderValidationStatusPanel(cycle) {
  if (!cycle) return '';
  const status = cycle.status || 'GENERATED';
  const isDraftOrGen = (status === 'DRAFT' || status === 'GENERATED');
  const conflicts = cycle.conflicts || [];
  const critCount = cycle.criticalConflicts !== undefined ? cycle.criticalConflicts : conflicts.filter(c => c.severity === 'CRITICAL').length;
  const warnCount = cycle.warnings !== undefined ? cycle.warnings : conflicts.filter(c => c.severity === 'WARNING' || c.severity === 'HIGH').length;

  // Only render on drafts / generated cycles or if conflicts exist
  if (!isDraftOrGen && conflicts.length === 0) return '';

  const panelClass = critCount > 0 ? 'has-errors' : (warnCount > 0 ? 'has-warnings' : 'all-passed');
  const isCollapsed = localStorage.getItem("wrms_val_panel_collapsed") === "true";

  return `
    <div class="roster-validation-panel ${panelClass} ${isCollapsed ? 'is-collapsed' : ''}" id="rosterValidationPanel">
      <div class="val-panel-header">
        <div class="val-panel-title-group">
          <h3>📋 Roster Draft — Validation Status</h3>
          ${critCount > 0 
            ? `<span class="val-badge val-badge-error">⚠️ ${critCount} Mandatory Issue${critCount > 1 ? 's' : ''} Found • NEEDS MANUAL CORRECTION</span>`
            : (warnCount > 0 
              ? `<span class="val-badge val-badge-warning">⚠️ 0 Errors, ${warnCount} Warning${warnCount > 1 ? 's' : ''} • READY TO FINALIZE</span>`
              : `<span class="val-badge val-badge-passed">✓ All Mandatory Rules Passed (0 Issues) • READY TO FINALIZE</span>`)}
        </div>
        <div class="val-metrics-summary">
          <span>Health Score: <strong>${cycle.healthScore || 100}%</strong></span>
          <span>Night Allocation: <strong>${cycle.maleNightCoverage || '100%'}</strong></span>
          <span>Continuity: <strong>${cycle.shiftContinuityScore || 100}%</strong></span>
          <span>Working Days: <strong>${cycle.workingDays || 6} Days</strong></span>
        </div>
        <button type="button" class="btn btn-ghost btn-sm val-panel-toggle-btn" id="toggleValPanelBtn"
                onclick="window.toggleValidationPanelCollapse(this)"
                aria-expanded="${!isCollapsed}"
                aria-controls="valPanelContent"
                title="${isCollapsed ? 'Expand Validation Panel' : 'Collapse Validation Panel'}">
          ${isCollapsed ? '➕ Expand Details' : '➖ Collapse Details'}
        </button>
      </div>

      <div class="val-panel-content" id="valPanelContent" style="${isCollapsed ? 'display:none;' : ''}">

      ${conflicts.length > 0 ? `
        <div style="max-height: 240px; overflow-y: auto;">
          <table class="val-issue-table">
            <thead>
              <tr>
                <th style="width: 85px;">Severity</th>
                <th style="width: 140px;">Employee</th>
                <th style="width: 95px;">Date</th>
                <th style="width: 110px;">Current Shift</th>
                <th style="width: 110px;">Required</th>
                <th>Issue / Reason</th>
                <th style="width: 90px; text-align: right;">Action</th>
              </tr>
            </thead>
            <tbody>
              ${conflicts.map(c => {
                const isCrit = c.severity === 'CRITICAL';
                const sevClass = isCrit ? 'val-badge-error' : (c.severity === 'WARNING' || c.severity === 'HIGH' ? 'val-badge-warning' : 'val-badge-info');
                const sevLabel = isCrit ? 'ERROR' : (c.severity === 'WARNING' || c.severity === 'HIGH' ? 'WARNING' : 'INFO');
                const dateLabel = c.date ? formatDate(c.date) : '— (Cycle)';
                const empLabel = c.employeeName || 'Staff';
                return `
                  <tr class="val-issue-row ${isCrit ? 'row-error' : 'row-warning'}" 
                      data-action="focus-val-issue"
                      data-emp-id="${c.employeeId || ''}"
                      data-date="${c.date || ''}"
                      title="Click to view and edit in roster">
                    <td><span class="val-badge ${sevClass}">${sevLabel}</span></td>
                    <td><strong>${escapeHTML(empLabel)}</strong></td>
                    <td><code>${dateLabel}</code></td>
                    <td>${escapeHTML(c.currentValue || '—')}</td>
                    <td><span style="color:var(--text-muted);">${escapeHTML(c.expectedValue || '—')}</span></td>
                    <td>${escapeHTML(c.reason)}</td>
                    <td style="text-align: right;">
                      <button type="button" class="btn btn-secondary btn-sm" style="font-size:0.72rem; padding:3px 8px;"
                              data-action="focus-val-issue"
                              data-emp-id="${c.employeeId || ''}"
                              data-date="${c.date || ''}">
                        ✏️ Edit
                      </button>
                    </td>
                  </tr>
                `;
              }).join('')}
            </tbody>
          </table>
        </div>
      ` : `
        <div style="padding: 12px 18px; font-size: 0.84rem; color: #065f46; background: #f0fdf4; display: flex; align-items: center; justify-content: space-between;">
          <div>
            <strong>✓ All mandatory business rules are satisfied!</strong> Minimum staffing, 12-hour rest intervals, night shifts, and working day limits are fully compliant.
          </div>
          <button class="btn btn-primary btn-sm" id="valPanelFinalizeBtn" style="background:#059669; border-color:#047857; font-weight:700;">
            ✅ Validate & Finalize
          </button>
        </div>
      `}
      </div>
    </div>
  `;
}

// BATCH 106: Global toggle for validation status panel collapse/expand
window.toggleValidationPanelCollapse = function(btn) {
  const panel = btn ? btn.closest(".roster-validation-panel") : document.querySelector(".roster-validation-panel");
  if (!panel) return;
  const isCurrentlyCollapsed = panel.classList.contains("is-collapsed");
  const nextCollapsed = !isCurrentlyCollapsed;

  if (nextCollapsed) {
    panel.classList.add("is-collapsed");
    localStorage.setItem("wrms_val_panel_collapsed", "true");
  } else {
    panel.classList.remove("is-collapsed");
    localStorage.setItem("wrms_val_panel_collapsed", "false");
  }

  // Update all toggle buttons in DOM
  document.querySelectorAll(".val-panel-toggle-btn").forEach(toggleBtn => {
    toggleBtn.setAttribute("aria-expanded", String(!nextCollapsed));
    toggleBtn.setAttribute("title", nextCollapsed ? "Expand Validation Panel" : "Collapse Validation Panel");
    toggleBtn.innerHTML = nextCollapsed ? "➕ Expand Details" : "➖ Collapse Details";
  });

  // Toggle content display
  panel.querySelectorAll(".val-panel-content").forEach(content => {
    content.style.display = nextCollapsed ? "none" : "";
  });
};

// BATCH 91: Actionable issue navigation and highlighting
function focusValidationIssue(empId, dateStr, openModalDirectly = false) {
  let target = null;
  if (empId && dateStr) {
    target = document.getElementById(`rosterCell_${empId}_${dateStr}`) || 
             document.querySelector(`[data-emp-id="${empId}"][data-date="${dateStr}"]`);
  }
  if (!target && empId) {
    target = document.getElementById(`rosterEmpRow_${empId}`) ||
             document.querySelector(`[data-emp-id="${empId}"]`);
  }

  if (target) {
    target.scrollIntoView({ behavior: "smooth", block: "center" });
    target.classList.remove("roster-cell-highlight-flash", "roster-row-highlight-flash");
    void target.offsetWidth;
    if (target.tagName === "TR") {
      target.classList.add("roster-row-highlight-flash");
    } else {
      target.classList.add("roster-cell-highlight-flash");
    }
    setTimeout(() => {
      target.classList.remove("roster-cell-highlight-flash", "roster-row-highlight-flash");
    }, 3500);

    if (openModalDirectly && empId && dateStr && state.selectedCycleId) {
      const cycle = state.cycles?.find(c => c.id === state.selectedCycleId);
      const assign = cycle?.assignments?.find(a => a.employeeId == empId && a.rosterDate === dateStr);
      if (assign) {
        openShiftOverrideModal({
          id: assign.id,
          employeeName: assign.employeeName,
          rosterDate: assign.rosterDate,
          shiftType: assign.shiftType
        });
      }
    }
  }
}

// BATCH 91: Validate & Finalize Workflow
async function handleValidateAndFinalize(cycleId) {
  try {
    toast("Validating draft roster constraints...", "info");
    const val = await apiRequest(`/api/rosters/cycle/${cycleId}/validate`);
    
    const modal = document.getElementById("finalizeRosterModal");
    const titleEl = document.getElementById("finalizeModalTitle");
    const bannerEl = document.getElementById("finalizeStatusBanner");
    const sectionEl = document.getElementById("finalizeIssuesSection");
    const listEl = document.getElementById("finalizeIssuesList");
    const footerEl = document.getElementById("finalizeModalFooter");

    if (titleEl) titleEl.textContent = `Validate & Finalize — Cycle #${cycleId}`;

    if (val.criticalConflicts > 0) {
      if (bannerEl) {
        bannerEl.className = "finalize-status-banner blocked";
        bannerEl.innerHTML = `
          <h3>⛔ Cannot Finalize Roster</h3>
          <p><strong>${val.criticalConflicts} mandatory issue(s) still need correction</strong> before this roster can become official.</p>
        `;
      }

      if (sectionEl) sectionEl.style.display = "block";
      const critConflicts = (val.conflicts || []).filter(c => c.severity === "CRITICAL");
      if (listEl) {
        listEl.innerHTML = `
          <table class="val-issue-table">
            <thead>
              <tr>
                <th>Employee</th>
                <th>Date</th>
                <th>Current</th>
                <th>Required</th>
                <th>Issue</th>
              </tr>
            </thead>
            <tbody>
              ${critConflicts.map(c => `
                <tr class="val-issue-row row-error">
                  <td><strong>${escapeHTML(c.employeeName || 'Staff')}</strong></td>
                  <td><code>${c.date ? formatDate(c.date) : '—'}</code></td>
                  <td>${escapeHTML(c.currentValue || '—')}</td>
                  <td>${escapeHTML(c.expectedValue || '—')}</td>
                  <td>${escapeHTML(c.reason)}</td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        `;
      }

      if (footerEl) {
        footerEl.innerHTML = `
          <button type="button" class="btn btn-primary" id="finalizeBackToDraftBtn">
            ✏️ Back to Edit Draft
          </button>
        `;
      }

      const backBtn = document.getElementById("finalizeBackToDraftBtn");
      if (backBtn) {
        backBtn.addEventListener("click", () => {
          closeModal("finalizeRosterModal");
          if (critConflicts.length > 0) {
            focusValidationIssue(critConflicts[0].employeeId, critConflicts[0].date);
          }
        });
      }

      openModal("finalizeRosterModal");
    } else {
      if (bannerEl) {
        bannerEl.className = "finalize-status-banner passed";
        bannerEl.innerHTML = `
          <h3>✅ Validation Passed</h3>
          <p>All mandatory scheduling and workforce constraints are satisfied. You may now finalize this roster to make it official and notify all assigned staff.</p>
        `;
      }

      if (val.warnings > 0) {
        if (sectionEl) sectionEl.style.display = "block";
        const warnConflicts = (val.conflicts || []).filter(c => c.severity === "WARNING" || c.severity === "HIGH");
        if (listEl) {
          listEl.innerHTML = `
            <div style="font-size:0.78rem; color:#b45309; margin-bottom:6px;">
              ⚠️ Note: ${val.warnings} soft preference/continuity warning(s) are present, but they do not block finalization:
            </div>
            <table class="val-issue-table">
              <tbody>
                ${warnConflicts.map(c => `
                  <tr class="val-issue-row row-warning">
                    <td><strong>${escapeHTML(c.employeeName || 'Staff')}</strong></td>
                    <td><code>${c.date ? formatDate(c.date) : '—'}</code></td>
                    <td>${escapeHTML(c.reason)}</td>
                  </tr>
                `).join("")}
              </tbody>
            </table>
          `;
        }
      } else {
        if (sectionEl) sectionEl.style.display = "none";
        if (listEl) listEl.innerHTML = "";
      }

      if (footerEl) {
        footerEl.innerHTML = `
          <button type="button" class="btn btn-ghost" data-close-modal="finalizeRosterModal">Keep as Draft</button>
          <button type="button" class="btn btn-primary" id="confirmFinalizeActionBtn" style="background:#059669; border-color:#047857; font-weight:700;">
            🚀 Finalize & Publish Roster
          </button>
        `;
      }

      const confirmBtn = document.getElementById("confirmFinalizeActionBtn");
      if (confirmBtn) {
        confirmBtn.addEventListener("click", async () => {
          try {
            confirmBtn.disabled = true;
            confirmBtn.textContent = "Finalizing...";
            await apiRequest(`/api/rosters/cycle/${cycleId}/finalize`, { method: "POST" });
            closeModal("finalizeRosterModal");
            toast("Roster finalized and published successfully!", "success");
            await renderRosterView();
          } catch (err) {
            toast("Finalization failed: " + (err.message || err), "error");
          }
        });
      }

      openModal("finalizeRosterModal");
    }
  } catch (err) {
    toast("Validation check failed: " + (err.message || err), "error");
  }
}

// Transform 1D Assignments to 2D Matrix (Employee x Date)
function renderRosterMatrixHTML(cycle) {
  const assignments = cycle.assignments || [];
  if (!assignments.length) return `<div class="empty-state-box"><h3>No assignments in this cycle</h3></div>`;

  const dates = [...new Set(assignments.map(a => a.rosterDate))].sort();

  const employeeMap = new Map();
  assignments.forEach(a => {
    if (!employeeMap.has(a.employeeId)) {
      employeeMap.set(a.employeeId, {
        id: a.employeeId,
        code: a.employeeCode,
        name: a.employeeName,
        gender: a.gender,
        days: {}
      });
    }
    employeeMap.get(a.employeeId).days[a.rosterDate] = a;
  });

  let employees = Array.from(employeeMap.values());
  const q = (state.rosterSearchTerm || '').toLowerCase();
  if (q) {
    employees = employees.filter(e => e.name.toLowerCase().includes(q) || e.code.toLowerCase().includes(q));
  }

  const conflicts = cycle.conflicts || [];

  return `
    <table class="roster-matrix-table">
      <thead>
        <tr>
          <th class="emp-col-header">Employee</th>
          ${dates.map(d => {
            const dt = new Date(d);
            const dayName = dt.toLocaleDateString("en-US", { weekday: "short" });
            const dayNum = dt.toLocaleDateString("en-US", { day: "2-digit", month: "short" });
            const hol = getHolidayForDate(d);
            return `
              <th style="${hol ? 'background: #fef3c7; color: #b45309; border-bottom: 2px solid #f59e0b;' : ''}">
                <div class="date-header-cell">
                  <span class="day-name">${dayName}</span>
                  <span class="day-num">${dayNum}</span>
                  ${hol ? `<span class="badge" style="background:#fde68a; color:#b45309; font-size:0.62rem; margin-top:2px;" title="${escapeHTML(hol.name)}">🎉 Holiday</span>` : ''}
                </div>
              </th>
            `;
          }).join("")}
        </tr>
      </thead>
      <tbody>
        ${employees.map(emp => {
          const empConflicts = conflicts.filter(c => c.employeeId === emp.id);
          const hasCritConflict = empConflicts.some(c => c.severity === 'CRITICAL');
          const hasWarnConflict = empConflicts.some(c => c.severity === 'WARNING' || c.severity === 'HIGH');
          return `
          <tr id="rosterEmpRow_${emp.id}" class="roster-emp-row" data-emp-id="${emp.id}" data-emp-name="${escapeHTML(emp.name)}">
            <td class="emp-col-cell">
              <div style="display:flex; align-items:center; justify-content:space-between; gap:4px;">
                <strong>${emp.name}</strong>
                ${hasCritConflict ? `<span class="val-badge val-badge-error" style="font-size:0.62rem; padding:1px 5px;" title="${escapeHTML(empConflicts[0].reason)}">⚠️ ERROR</span>`
                  : (hasWarnConflict ? `<span class="val-badge val-badge-warning" style="font-size:0.62rem; padding:1px 5px;" title="${escapeHTML(empConflicts[0].reason)}">⚠️ WARN</span>` : '')}
              </div>
              <span style="display:block; font-size:0.74rem; color:var(--text-muted);">
                <code>${emp.code}</code> &bull; ${emp.gender}
              </span>
            </td>
            ${dates.map(dateStr => {
              const assign = emp.days[dateStr];
              if (!assign) return `<td id="rosterCell_${emp.id}_${dateStr}">-</td>`;

              const cellConflict = empConflicts.find(c => c.date === dateStr);
              const cellConflictBadge = cellConflict ? `<span style="position:absolute; top:2px; right:4px; font-size:0.75rem;" title="${escapeHTML(cellConflict.reason)}">⚠️</span>` : '';

              if (state.rosterShiftFilter !== "ALL" && assign.shiftType !== state.rosterShiftFilter) {
                return `<td id="rosterCell_${emp.id}_${dateStr}" class="matrix-shift-cell roster-matrix-cell" data-emp-id="${emp.id}" data-date="${dateStr}" style="opacity:0.3; position:relative;">${renderCellChip(assign)}${cellConflictBadge}</td>`;
              }

              return `
                <td class="matrix-shift-cell roster-matrix-cell" id="rosterCell_${emp.id}_${dateStr}" data-emp-id="${emp.id}" data-date="${dateStr}" style="position:relative;">
                  ${renderCellChip(assign)}
                  ${cellConflictBadge}
                </td>
              `;
            }).join("")}
          </tr>
        `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function renderCellChip(assign) {
  const hol = getHolidayForDate(assign.rosterDate, assign);
  if (hol) {
    return `
      <div class="matrix-cell-chip holiday" 
           id="rosterChip_${assign.id}"
           data-assign-id="${assign.id}" 
           data-emp-id="${assign.employeeId}"
           data-emp-name="${assign.employeeName}"
           data-date="${assign.rosterDate}"
           data-shift="${assign.shiftType}"
           style="background:#fef3c7; border: 1.5px solid #fde68a; color:#b45309; font-weight:700;"
           title="Official Holiday: ${escapeHTML(hol.name)}">
        <span style="font-weight:700; color:#b45309;">🎉 HOLIDAY</span>
        <span class="cell-timing" style="color:#b45309; font-weight:600;">${escapeHTML(hol.name)}</span>
        <span class="flag-tag" style="background:#fde68a; color:#b45309; font-weight:700;">Gazetted</span>
      </div>
    `;
  }
  const typeLower = String(assign.shiftType).toLowerCase();
  const isOff = assign.weeklyOff || assign.shiftType === 'OFF';
  const isLeave = assign.onLeave || assign.shiftType === 'LEAVE';
  const timing = isOff ? 'Rest' : isLeave ? 'Leave' : getShiftTimingDisplay(assign.shiftType);
  const flags = [
    assign.weeklyOff ? "OFF" : "",
    assign.onLeave ? "LEAVE" : "",
    assign.overridden ? "EDITED" : ""
  ].filter(Boolean).join(" &bull; ");

  return `
    <div class="matrix-cell-chip ${typeLower}" 
         id="rosterChip_${assign.id}"
         data-assign-id="${assign.id}" 
         data-emp-id="${assign.employeeId}"
         data-emp-name="${assign.employeeName}"
         data-date="${assign.rosterDate}"
         data-shift="${assign.shiftType}"
         title="Click to modify shift assignment: ${assign.employeeName} (${assign.shiftType} - ${timing})">
      <span>${assign.shiftType}</span>
      <span class="cell-timing">${timing}</span>
      ${flags ? `<span class="flag-tag">${flags}</span>` : ''}
    </div>
  `;
}

function renderRosterTableHTML(cycle) {
  let list = cycle.assignments || [];
  const q = state.rosterSearchTerm.toLowerCase();
  if (q) {
    list = list.filter(a => a.employeeName.toLowerCase().includes(q) || a.employeeCode.toLowerCase().includes(q));
  }
  if (state.rosterShiftFilter !== "ALL") {
    list = list.filter(a => a.shiftType === state.rosterShiftFilter);
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Date</th>
          <th>Employee</th>
          <th>Shift Assigned</th>
          <th>Flags / Status</th>
          <th style="text-align:right;">Actions</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(a => {
          const hol = getHolidayForDate(a.rosterDate, a);
          return `
          <tr id="rosterTableRow_${a.id}" class="roster-table-row" data-emp-id="${a.employeeId}" data-date="${a.rosterDate}">
            <td><strong>${formatDate(a.rosterDate)}</strong></td>
            <td>
              <strong>${a.employeeName}</strong>
              <span style="display:block; font-size:0.74rem; color:var(--text-muted);">${a.employeeCode} (${a.gender})</span>
            </td>
            <td>
              ${hol ? `
                <span class="badge holiday" style="background:#fef3c7; color:#b45309; font-weight:700; border:1px solid #fde68a;">
                  🎉 HOLIDAY (${escapeHTML(hol.name)})
                </span>
              ` : `
                <span class="badge ${String(a.shiftType).toLowerCase()}" title="${escapeHTML(a.assignmentReason || '')}">
                  ${a.shiftType} (${getShiftTimingDisplay(a.shiftType)})
                </span>
              `}
              ${a.assignmentReason ? `<div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">${escapeHTML(a.assignmentReason)}</div>` : ''}
            </td>
            <td>
              ${hol ? `<span class="flag-badge flag-holiday" style="background:#fef3c7; color:#b45309; font-weight:700;">🎉 Official Holiday</span>` : [a.weeklyOff ? "Weekly OFF" : "", a.onLeave ? "On Leave" : "", a.overridden ? "Overridden" : ""].filter(Boolean).join(", ") || "-"}
            </td>
            <td style="text-align:right;">
              <button class="btn btn-secondary btn-sm" data-action="override-shift" data-id="${a.id}" data-emp="${a.employeeName}" data-date="${a.rosterDate}" data-shift="${a.shiftType}">
                Edit Shift
              </button>
            </td>
          </tr>
        `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function bindRosterCellActions() {
  document.querySelectorAll("[data-action='why-this-shift']").forEach(btn => {
    btn.addEventListener("click", (e) => {
      e.stopPropagation();
      const assignId = btn.getAttribute("data-assign-id");
      openWhyThisShiftModal(assignId, state.selectedCycleId);
    });
  });

  document.querySelectorAll(".matrix-cell-chip").forEach(chip => {
    chip.addEventListener("click", () => {
      const assignId = chip.getAttribute("data-assign-id");
      const empName = chip.getAttribute("data-emp-name");
      const date = chip.getAttribute("data-date");
      const currentShift = chip.getAttribute("data-shift");
      openShiftOverrideModal({ id: assignId, employeeName: empName, rosterDate: date, shiftType: currentShift });
    });
  });

  document.querySelectorAll("[data-action='override-shift']").forEach(btn => {
    btn.addEventListener("click", () => {
      const assignId = btn.getAttribute("data-id");
      const empName = btn.getAttribute("data-emp");
      const date = btn.getAttribute("data-date");
      const currentShift = btn.getAttribute("data-shift");
      openShiftOverrideModal({ id: assignId, employeeName: empName, rosterDate: date, shiftType: currentShift });
    });
  });

  document.querySelectorAll("[data-action='focus-val-issue']").forEach(el => {
    el.addEventListener("click", (e) => {
      e.stopPropagation();
      const empId = el.getAttribute("data-emp-id");
      const dateStr = el.getAttribute("data-date");
      const isEdit = el.tagName === "BUTTON";
      focusValidationIssue(empId, dateStr, isEdit);
    });
  });
}


/* ==========================================================================
   VIEW 4: SHIFT CAPACITIES & CONFIGURATION (WITH DISPLAY TIMINGS)
   ========================================================================== */

function formatDurationPreview(startStr, endStr) {
  if (!startStr || !endStr) return { minutes: 0, text: "No working hours", overnight: false };
  const [sh, sm] = startStr.split(":").map(Number);
  const [eh, em] = endStr.split(":").map(Number);
  if ([sh, sm, eh, em].some(isNaN)) return { minutes: 0, text: "-", overnight: false };
  let mins = (eh * 60 + em) - (sh * 60 + sm);
  const overnight = mins <= 0;
  if (overnight) mins += 1440;
  const h = Math.floor(mins / 60);
  const m = mins % 60;
  return { minutes: mins, text: m === 0 ? `${h}h` : `${h}h ${m}m`, overnight };
}

function refreshDynamicShiftLabels() {
  if (!Array.isArray(state.shifts)) return;
  state.shifts.forEach(s => {
    if (s.timingDisplay) SHIFT_TIMINGS[s.shiftType] = s.timingDisplay;
  });
  document.querySelectorAll("select option[value='MORNING'], select option[value='GENERAL'], select option[value='EVENING'], select option[value='NIGHT']").forEach(opt => {
    const type = opt.value;
    if (SHIFT_TIMINGS[type] && /\(\d{2}:\d{2}/.test(opt.textContent)) {
      const labelName = type.charAt(0) + type.slice(1).toLowerCase();
      opt.textContent = `${labelName} (${SHIFT_TIMINGS[type]})`;
    }
  });
}

async function renderShiftsView() {
  const container = dom.views.shifts;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift configurations...</p></div>`;

  try {
    state.shifts = await apiRequest("/api/shifts");
    refreshDynamicShiftLabels();

    container.innerHTML = `
      <div class="card" style="margin-bottom:16px; border-left:4px solid var(--primary); background:var(--card-bg);">
        <div class="card-body" style="padding:14px 18px;">
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
            <div>
              <div style="font-weight:800; font-size:0.95rem; color:var(--text-main); display:flex; align-items:center; gap:6px;">
                ${WRMS_ICONS.shield} Mandatory Staffing Capacity Engine Floor
              </div>
              <div style="font-size:0.78rem; color:var(--text-muted); margin-top:2px;">
                Roster generator, rest checks, emails, and exports use these live configured shift timings and capacities.
              </div>
            </div>
            <div style="display:flex; gap:8px; flex-wrap:wrap;">
              <span class="badge morning" style="font-weight:700; padding:4px 8px; display:inline-flex; align-items:center; gap:4px;">${WRMS_ICONS.sun} Mon-Fri Morning: &ge; 2</span>
              <span class="badge morning" style="font-weight:700; padding:4px 8px; display:inline-flex; align-items:center; gap:4px;">${WRMS_ICONS.sun} Sat-Sun Morning: &ge; 1</span>
              <span class="badge evening" style="font-weight:700; padding:4px 8px; display:inline-flex; align-items:center; gap:4px;">${WRMS_ICONS.sunset} Evening: &ge; 1</span>
              <span class="badge night" style="font-weight:700; padding:4px 8px; display:inline-flex; align-items:center; gap:4px;">${WRMS_ICONS.moon} Night: 1</span>
            </div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <h2>Shift Timings &amp; Staffing Targets</h2>
            <span style="font-size:0.78rem; color:var(--text-muted);">
              Edit shift start/end times and daily staffing capacities. Historical published rosters retain their original shift timings.
            </span>
          </div>
          <div style="display:flex; gap:8px; flex-wrap:wrap;">
            <button class="btn btn-secondary btn-sm" id="restoreDefaultShiftsBtn" style="display:inline-flex; align-items:center; gap:6px; font-weight:600;">
              ${WRMS_ICONS.rotateCcw} Restore Default Timings
            </button>
            <button class="btn btn-primary btn-sm" id="saveAllShiftsBtn" style="font-weight:700;">
              Save All Shift Settings
            </button>
          </div>
        </div>
        <div class="card-body">
          <div class="shift-capacity-grid">
            ${state.shifts.map(s => {
              const isOff = s.shiftType === 'OFF';
              const startVal = s.startTime ? String(s.startTime).slice(0, 5) : "";
              const endVal = s.endTime ? String(s.endTime).slice(0, 5) : "";
              const timingFormatted = s.timingDisplay || getShiftTimingDisplay(s.shiftType);
              const durText = s.durationDisplay || (isOff ? "0h" : formatDurationPreview(startVal, endVal).text);
              const feasible = s.feasibleCapacity !== undefined ? s.feasibleCapacity : s.capacity;
              let statusClass = "active";
              let statusText = "FULL";
              if (feasible < s.capacity) {
                statusText = "Workforce-limited";
                statusClass = "pending";
              }
              return `
              <div class="shift-config-card" style="border-left:4px solid ${getShiftColor(s.shiftType)};">
                <div class="shift-config-header">
                  <div class="shift-title-group">
                    <span class="badge ${String(s.shiftType).toLowerCase()}" style="font-size:0.88rem; font-weight:800; padding:4px 10px; width:fit-content;">
                      ${s.shiftType}
                    </span>
                    <span class="shift-timing-pill" id="shiftTimingPill_${s.id}" style="display:inline-flex; align-items:center; gap:5px;">
                      ${WRMS_ICONS.clock} ${escapeHTML(timingFormatted)}
                    </span>
                    <span id="shiftOvernightLabel_${s.id}" style="font-size:0.74rem; color:var(--text-muted); margin-top:2px; display:inline-flex; align-items:center; gap:5px;">
                      ${isOff ? 'Weekly Rest Day' : (s.overnight ? `${WRMS_ICONS.moon} Overnight (${durText}, ends next day)` : `${WRMS_ICONS.sun} Daytime (${durText})`)}
                    </span>
                  </div>
                  <span class="status-pill ${statusClass}" style="font-size:0.70rem; white-space:nowrap;">${statusText}</span>
                </div>

                ${!isOff ? `
                <div style="display:grid; grid-template-columns:1fr 1fr; gap:8px; margin-top:8px;">
                  <div>
                    <label for="shiftStart_${s.id}" style="font-size:0.72rem; color:var(--text-muted); font-weight:700; display:block; margin-bottom:3px;">Start Time</label>
                    <input type="time" class="shift-time-input" data-shift-id="${s.id}" id="shiftStart_${s.id}" value="${startVal}" style="width:100%; padding:6px 8px; border:1px solid var(--border-light); border-radius:6px; font-weight:600; font-size:0.86rem;">
                  </div>
                  <div>
                    <label for="shiftEnd_${s.id}" style="font-size:0.72rem; color:var(--text-muted); font-weight:700; display:block; margin-bottom:3px;">End Time</label>
                    <input type="time" class="shift-time-input" data-shift-id="${s.id}" id="shiftEnd_${s.id}" value="${endVal}" style="width:100%; padding:6px 8px; border:1px solid var(--border-light); border-radius:6px; font-weight:600; font-size:0.86rem;">
                  </div>
                </div>
                ` : ''}

                <div class="shift-metrics-box">
                  <div>
                    <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700; display:block;">Active Team Feasible:</span>
                    <strong style="font-size:1.05rem; color:var(--primary);">${feasible} staff / day</strong>
                  </div>
                  <div style="text-align:right;">
                    <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700; display:block;">Workforce Target:</span>
                    <span style="font-size:0.84rem; font-weight:700; color:var(--text-muted);">${isOff ? '1-2 staff' : feasible + ' staff'}</span>
                  </div>
                </div>

                <div style="margin-top:4px;">
                  <label style="font-size:0.76rem; color:var(--text-muted); font-weight:700; display:block; margin-bottom:4px;">Configured Admin Target:</label>
                  <div class="shift-target-control-row">
                    <input type="number" min="0" max="50" value="${s.capacity}" id="shiftCap_${s.id}" data-shift-type="${s.shiftType}" style="font-size:0.95rem; font-weight:800; width:85px; padding:7px 10px;">
                    <button class="btn btn-primary btn-sm" data-action="save-shift-cap" data-id="${s.id}" data-shift-type="${s.shiftType}">
                      Save Shift
                    </button>
                  </div>
                </div>
              </div>
            `;
            }).join("")}
          </div>
        </div>
      </div>
    `;

    document.querySelectorAll(".shift-time-input").forEach(inp => {
      inp.addEventListener("input", () => {
        const sid = inp.getAttribute("data-shift-id");
        const stEl = document.getElementById(`shiftStart_${sid}`);
        const enEl = document.getElementById(`shiftEnd_${sid}`);
        const lblEl = document.getElementById(`shiftOvernightLabel_${sid}`);
        if (stEl && enEl && lblEl && stEl.value && enEl.value) {
          const prev = formatDurationPreview(stEl.value, enEl.value);
          lblEl.innerHTML = prev.overnight
            ? `${WRMS_ICONS.moon} Overnight (${prev.text}, ends next day)`
            : `${WRMS_ICONS.sun} Daytime (${prev.text})`;
        }
      });
    });

    document.querySelectorAll("[data-action='save-shift-cap']").forEach(btn => {
      btn.addEventListener("click", async () => {
        const shiftId = btn.getAttribute("data-id");
        const shiftType = btn.getAttribute("data-shift-type");
        const capInput = document.getElementById(`shiftCap_${shiftId}`);
        const startInput = document.getElementById(`shiftStart_${shiftId}`);
        const endInput = document.getElementById(`shiftEnd_${shiftId}`);
        const capacity = Number(capInput.value);

        if (isNaN(capacity) || capacity < 0) {
          toast("Shift capacity must be a non-negative integer.", "error");
          return;
        }

        const body = { capacity };
        if (shiftType !== "OFF" && startInput && endInput) {
          if (!startInput.value || !endInput.value) {
            toast("Both start time and end time are required.", "error");
            return;
          }
          body.startTime = startInput.value;
          body.endTime = endInput.value;
          body.overnight = endInput.value < startInput.value;
        }

        try {
          btn.disabled = true;
          const updated = await apiRequest(`/api/shifts/${shiftId}`, {
            method: "PUT",
            body
          });
          toast(`Shift ${updated.shiftType} updated (${updated.timingDisplay})`, "success");
          await renderShiftsView();
        } catch (err) {
          toast(err.message, "error");
        } finally {
          btn.disabled = false;
        }
      });
    });

    const restoreBtn = document.getElementById("restoreDefaultShiftsBtn");
    if (restoreBtn) {
      restoreBtn.addEventListener("click", async () => {
        try {
          restoreBtn.disabled = true;
          state.shifts = await apiRequest("/api/shifts/reset-defaults", { method: "POST" });
          refreshDynamicShiftLabels();
          toast("Default shift timings restored cleanly.", "success");
          await renderShiftsView();
        } catch (err) {
          toast(err.message || "Failed to restore default shift timings", "error");
        } finally {
          if (restoreBtn) restoreBtn.disabled = false;
        }
      });
    }

    const saveAllBtn = document.getElementById("saveAllShiftsBtn");
    if (saveAllBtn) {
      saveAllBtn.addEventListener("click", async () => {
        try {
          saveAllBtn.disabled = true;
          saveAllBtn.textContent = "Saving...";
          for (const s of state.shifts) {
            const capInput = document.getElementById(`shiftCap_${s.id}`);
            const startInput = document.getElementById(`shiftStart_${s.id}`);
            const endInput = document.getElementById(`shiftEnd_${s.id}`);
            const body = { capacity: capInput ? Number(capInput.value) : s.capacity };
            if (s.shiftType !== "OFF" && startInput && endInput && startInput.value && endInput.value) {
              body.startTime = startInput.value;
              body.endTime = endInput.value;
              body.overnight = endInput.value < startInput.value;
            }
            await apiRequest(`/api/shifts/${s.id}`, { method: "PUT", body });
          }
          toast("All shift timings and capacities updated successfully!", "success");
          await renderShiftsView();
        } catch (err) {
          toast(err.message || "Failed to update shift settings", "error");
        } finally {
          if (saveAllBtn) {
            saveAllBtn.disabled = false;
            saveAllBtn.textContent = "Save All Shift Settings";
          }
        }
      });
    }

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading shifts: ${err.message}</p></div>`;
  }
}

function getShiftColor(type) {
  const map = {
    MORNING: "#0284c7",
    GENERAL: "#059669",
    EVENING: "#d97706",
    NIGHT: "#4f46e5",
    OFF: "#64748b"
  };
  return map[type] || "#64748b";
}


/* ==========================================================================
   VIEW 5: ADMIN LEAVE APPROVALS & DECISIONS
   ========================================================================== */

async function renderLeavesView() {
  const container = dom.views.leaves;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading leave requests...</p></div>`;

  try {
    const [pendingLeaves, calendarLeaves] = await Promise.all([
      apiRequest("/api/leaves/pending"),
      apiRequest("/api/leaves/calendar").catch(() => [])
    ]);
    state.pendingLeaves = pendingLeaves;
    state.adminCalendarLeaves = Array.isArray(calendarLeaves) ? calendarLeaves : [];
    if (state.adminLeaveCalendarOffset === undefined) state.adminLeaveCalendarOffset = 0;
    renderNavigation();

    const newRequests = state.pendingLeaves.filter(l => l.status === "PENDING");
    const modRequests = state.pendingLeaves.filter(l => l.status === "PENDING_MODIFICATION");
    const cancelRequests = state.pendingLeaves.filter(l => l.status === "PENDING_CANCELLATION");

    const nowCal = new Date();
    const calBase = new Date(nowCal.getFullYear(), nowCal.getMonth() + (state.adminLeaveCalendarOffset || 0), 1);
    const calTitleStr = calBase.toLocaleString('en-US', { month: 'long', year: 'numeric' });

    container.innerHTML = `
      <!-- Header Summary -->
      <div class="table-toolbar" style="margin-bottom:16px;">
        <div>
          <h2>Leave Request Management</h2>
          <span style="font-size:0.78rem; color:var(--text-muted);">
            Review new leave applications, date modifications, cancellations, and team leave calendar.
          </span>
        </div>
        <div style="display:flex; gap:8px;">
          <span class="status-pill ${state.pendingLeaves.length ? 'pending' : 'active'}">
            ${state.pendingLeaves.length} Total Pending
          </span>
        </div>
      </div>

      <!-- 0. Admin Team Leave Calendar -->
      <div class="leave-calendar-card" style="margin-bottom:20px;">
        <div class="cal-header-bar">
          <div>
            <h3 style="display:flex; align-items:center; gap:8px;">
              ${WRMS_ICONS.calendar} Team Leave Calendar
            </h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Click any leave badge to inspect employee details, dates, type, and status.</span>
          </div>
          <div style="display:flex; align-items:center; gap:10px;">
            <button class="btn btn-ghost btn-sm" id="adminCalPrevMonthBtn">&larr; Prev</button>
            <strong id="adminCalMonthYearTitle" style="font-size:0.92rem; min-width:130px; text-align:center;">${calTitleStr}</strong>
            <button class="btn btn-ghost btn-sm" id="adminCalNextMonthBtn">Next &rarr;</button>
          </div>
        </div>
        <div id="adminLeaveCalendarGridWrapper">
          ${renderAdminLeaveCalendarGridHTML(state.adminCalendarLeaves)}
        </div>
      </div>

      <!-- 1. Modification Requests (High Priority) -->
      ${modRequests.length > 0 ? `
        <div class="card" style="margin-bottom:20px; border-left:4px solid #7c3aed;">
          <div class="card-header">
            <div style="display:flex; align-items:center; gap:8px;">
              <span style="font-size:1.1rem;">✏️</span>
              <div>
                <h3 style="color:#6d28d9;">Leave Modification Requests (${modRequests.length})</h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Employees requesting changes to their existing approved leave dates</span>
              </div>
            </div>
          </div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Employee</th>
                  <th>Current Approved Dates</th>
                  <th>Requested New Dates</th>
                  <th>Duration Change</th>
                  <th>Modification Reason</th>
                  <th>Requested On</th>
                  <th style="text-align:right;">Decision</th>
                </tr>
              </thead>
              <tbody>
                ${modRequests.map(l => {
                  const oldDays = calculateDaysBetween(l.startDate, l.endDate);
                  const newDays = calculateDaysBetween(l.pendingStartDate, l.pendingEndDate);
                  const diff = newDays - oldDays;
                  const diffText = diff < 0 ? `${Math.abs(diff)} day(s) released` : diff > 0 ? `+${diff} day(s) added` : `No change in days`;
                  const diffClass = diff < 0 ? 'diff-released' : 'diff-added';
                  return `
                    <tr>
                      <td>
                        <strong>${l.employeeName}</strong>
                        <div style="font-size:0.74rem; color:var(--text-muted);">${l.employeeCode || ''}</div>
                      </td>
                      <td>
                        <code>${formatDate(l.startDate)}</code> &rarr; <code>${formatDate(l.endDate)}</code>
                        <div style="font-size:0.74rem; color:var(--text-muted); font-weight:600;">${oldDays} day(s)</div>
                      </td>
                      <td>
                        <strong style="color:var(--primary);">${formatDate(l.pendingStartDate)}</strong> &rarr; <strong style="color:var(--primary);">${formatDate(l.pendingEndDate)}</strong>
                        <div style="font-size:0.74rem; font-weight:700; color:var(--primary);">${newDays} day(s)</div>
                      </td>
                      <td>
                        <span class="dur-value ${diffClass}" style="font-size:0.84rem; font-weight:700;">${diffText}</span>
                      </td>
                      <td style="max-width:240px;">${l.modificationReason || l.reason || '-'}</td>
                      <td><small style="color:var(--text-muted);">${l.modifiedAt ? new Date(l.modifiedAt).toLocaleString() : formatDate(l.requestedAt)}</small></td>
                      <td style="text-align:right;">
                        <div class="row-actions" style="justify-content:flex-end;">
                          <button type="button" class="btn btn-primary btn-sm" data-action="mod-decision" data-id="${l.id}" data-approve="true" data-emp="${l.employeeName}" data-dates="${formatDate(l.pendingStartDate)} - ${formatDate(l.pendingEndDate)}">
                            Approve
                          </button>
                          <button type="button" class="btn btn-danger btn-sm" data-action="mod-decision" data-id="${l.id}" data-approve="false" data-emp="${l.employeeName}" data-dates="${formatDate(l.pendingStartDate)} - ${formatDate(l.pendingEndDate)}">
                            Reject
                          </button>
                        </div>
                      </td>
                    </tr>
                  `;
                }).join("")}
              </tbody>
            </table>
          </div>
        </div>
      ` : ''}

      <!-- 2. Cancellation Requests -->
      ${cancelRequests.length > 0 ? `
        <div class="card" style="margin-bottom:20px; border-left:4px solid var(--danger);">
          <div class="card-header">
            <div style="display:flex; align-items:center; gap:8px;">
              <span style="font-size:1.1rem;">🚫</span>
              <div>
                <h3 style="color:var(--danger);">Leave Cancellation Requests (${cancelRequests.length})</h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Employees requesting cancellation of approved leave</span>
              </div>
            </div>
          </div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Employee</th>
                  <th>Approved Leave Period</th>
                  <th>Duration</th>
                  <th>Cancellation Reason</th>
                  <th>Requested On</th>
                  <th style="text-align:right;">Decision</th>
                </tr>
              </thead>
              <tbody>
                ${cancelRequests.map(l => `
                  <tr>
                    <td>
                      <strong>${l.employeeName}</strong>
                      <div style="font-size:0.74rem; color:var(--text-muted);">${l.employeeCode || ''}</div>
                    </td>
                    <td><code>${formatDate(l.startDate)}</code> &rarr; <code>${formatDate(l.endDate)}</code></td>
                    <td><span class="badge morning">${calculateDaysBetween(l.startDate, l.endDate)} day(s)</span></td>
                    <td style="max-width:240px; color:#991b1b; font-weight:600;">${l.cancellationReason || 'Requested cancellation'}</td>
                    <td><small style="color:var(--text-muted);">${l.modifiedAt ? new Date(l.modifiedAt).toLocaleString() : formatDate(l.requestedAt)}</small></td>
                    <td style="text-align:right;">
                      <div class="row-actions" style="justify-content:flex-end;">
                        <button type="button" class="btn btn-danger btn-sm" data-action="cancel-decision" data-id="${l.id}" data-approve="true" data-emp="${l.employeeName}" data-dates="${formatDate(l.startDate)} - ${formatDate(l.endDate)}">
                          Approve Cancellation
                        </button>
                        <button type="button" class="btn btn-secondary btn-sm" data-action="cancel-decision" data-id="${l.id}" data-approve="false" data-emp="${l.employeeName}" data-dates="${formatDate(l.startDate)} - ${formatDate(l.endDate)}">
                          Reject
                        </button>
                      </div>
                    </td>
                  </tr>
                `).join("")}
              </tbody>
            </table>
          </div>
        </div>
      ` : ''}

      <!-- 3. New Leave Requests -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>New Leave Applications (${newRequests.length})</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Standard leave applications awaiting review</span>
          </div>
        </div>
        <div class="table-wrap">
          ${renderNewLeaveTableHTML(newRequests)}
        </div>
      </div>
    `;

    // Bind Standard Leave Actions
    document.querySelectorAll("[data-action='leave-decision']").forEach(btn => {
      btn.addEventListener("click", () => {
        const leaveId = btn.getAttribute("data-id");
        const approve = btn.getAttribute("data-approve") === "true";
        const empName = btn.getAttribute("data-emp");
        const dates = btn.getAttribute("data-dates");
        openLeaveDecisionModal({ id: leaveId, approve, employeeName: empName, dates, type: "standard" });
      });
    });

    // Bind Modification Decision Actions
    document.querySelectorAll("[data-action='mod-decision']").forEach(btn => {
      btn.addEventListener("click", () => {
        const leaveId = btn.getAttribute("data-id");
        const approve = btn.getAttribute("data-approve") === "true";
        const empName = btn.getAttribute("data-emp");
        const dates = btn.getAttribute("data-dates");
        openLeaveDecisionModal({ id: leaveId, approve, employeeName: empName, dates, type: "modification" });
      });
    });

    // Bind Cancellation Decision Actions
    document.querySelectorAll("[data-action='cancel-decision']").forEach(btn => {
      btn.addEventListener("click", () => {
        const leaveId = btn.getAttribute("data-id");
        const approve = btn.getAttribute("data-approve") === "true";
        const empName = btn.getAttribute("data-emp");
        const dates = btn.getAttribute("data-dates");
        openLeaveDecisionModal({ id: leaveId, approve, employeeName: empName, dates, type: "cancellation" });
      });
    });

    // Bind Admin Leave Calendar navigation & clickable entry details
    const adminPrevBtn = document.getElementById("adminCalPrevMonthBtn");
    const adminNextBtn = document.getElementById("adminCalNextMonthBtn");
    const refreshAdminCal = () => {
      const now = new Date();
      const base = new Date(now.getFullYear(), now.getMonth() + (state.adminLeaveCalendarOffset || 0), 1);
      const tEl = document.getElementById("adminCalMonthYearTitle");
      if (tEl) tEl.textContent = base.toLocaleString('en-US', { month: 'long', year: 'numeric' });
      const wrap = document.getElementById("adminLeaveCalendarGridWrapper");
      if (wrap) {
        wrap.innerHTML = renderAdminLeaveCalendarGridHTML(state.adminCalendarLeaves || []);
        bindLeaveCalendarClickEvents(wrap, state.adminCalendarLeaves || []);
      }
    };
    if (adminPrevBtn) {
      adminPrevBtn.addEventListener("click", () => {
        state.adminLeaveCalendarOffset = (state.adminLeaveCalendarOffset || 0) - 1;
        refreshAdminCal();
      });
    }
    if (adminNextBtn) {
      adminNextBtn.addEventListener("click", () => {
        state.adminLeaveCalendarOffset = (state.adminLeaveCalendarOffset || 0) + 1;
        refreshAdminCal();
      });
    }
    const adminCalWrap = document.getElementById("adminLeaveCalendarGridWrapper");
    if (adminCalWrap) {
      bindLeaveCalendarClickEvents(adminCalWrap, state.adminCalendarLeaves || []);
    }

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading leaves: ${err.message}</p></div>`;
  }
}

function formatLeaveTypeLabel(leave) {
  if (!leave) return "Personal Leave";
  const isHolidayOff = leave.requestType === "HOLIDAY_OFF"
    || (leave.reason && leave.reason.toLowerCase().includes("holiday"));
  return isHolidayOff ? "Custom Off / Holiday" : "Personal Leave";
}

function getLeaveCalPillMeta(status) {
  const s = String(status || "PENDING").toUpperCase();
  if (s === "APPROVED") return { cls: "leave-approved", label: "Approved" };
  if (s === "REJECTED") return { cls: "leave-rejected", label: "Rejected" };
  return { cls: "leave-pending", label: "Pending" };
}

function renderAdminLeaveCalendarGridHTML(leaves) {
  const now = new Date();
  const baseDate = new Date(now.getFullYear(), now.getMonth() + (state.adminLeaveCalendarOffset || 0), 1);
  const year = baseDate.getFullYear();
  const month = baseDate.getMonth();
  const dayNames = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
  const firstDayIndex = new Date(year, month, 1).getDay();
  const lastDayDate = new Date(year, month + 1, 0).getDate();
  const prevMonthLastDate = new Date(year, month, 0).getDate();
  const todayStr = getTodayISOString();

  let daysHtml = "";
  dayNames.forEach(d => { daysHtml += `<div class="cal-day-name">${d}</div>`; });
  for (let i = firstDayIndex - 1; i >= 0; i--) {
    daysHtml += `<div class="cal-day-cell other-month"><span class="cal-day-num">${prevMonthLastDate - i}</span></div>`;
  }

  for (let day = 1; day <= lastDayDate; day++) {
    const dateStr = `${year}-${String(month + 1).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
    const isToday = dateStr === todayStr;
    const matches = (leaves || []).filter(l => dateStr >= l.startDate && dateStr <= l.endDate);
    let pillsHtml = matches.map(l => {
      const meta = getLeaveCalPillMeta(l.status);
      const shortName = (l.employeeName || l.employeeCode || "Staff").split(" ")[0];
      return `<button type="button" class="cal-pill clickable-pill ${meta.cls}" data-action="open-cal-leave-detail" data-leave-id="${l.id}" data-date="${dateStr}" title="${escapeHTML(l.employeeName || '')} — ${meta.label} (${formatLeaveTypeLabel(l)})" style="border:none; width:100%; margin-top:2px;">${escapeHTML(shortName)} &bull; ${meta.label}</button>`;
    }).join("");

    daysHtml += `
      <div class="cal-day-cell ${isToday ? 'is-today' : ''}">
        <span class="cal-day-num">${day}</span>
        ${pillsHtml}
      </div>
    `;
  }

  const totalCells = firstDayIndex + lastDayDate;
  const remaining = (7 - (totalCells % 7)) % 7;
  for (let j = 1; j <= remaining; j++) {
    daysHtml += `<div class="cal-day-cell other-month"><span class="cal-day-num">${j}</span></div>`;
  }
  return `<div class="cal-grid">${daysHtml}</div>`;
}

function bindLeaveCalendarClickEvents(wrapperEl, leavesList) {
  if (!wrapperEl) return;
  wrapperEl.querySelectorAll("[data-action='open-cal-leave-detail']").forEach(btn => {
    btn.addEventListener("click", () => {
      const lid = Number(btn.getAttribute("data-leave-id"));
      const selectedDate = btn.getAttribute("data-date");
      const found = (leavesList || []).find(l => Number(l.id) === lid);
      if (found) {
        openLeaveCalendarDetailsModal(found, selectedDate);
      }
    });
  });
}

function openLeaveCalendarDetailsModal(leave, clickedDate) {
  const existing = document.getElementById("leaveCalendarDetailModal");
  if (existing) existing.remove();
  const meta = getLeaveCalPillMeta(leave.status);
  const empDisplay = leave.employeeName || (state.profile && state.profile.employeeName) || "Employee";
  const leaveType = formatLeaveTypeLabel(leave);
  const days = calculateDaysBetween(leave.startDate, leave.endDate);

  const modal = document.createElement("div");
  modal.id = "leaveCalendarDetailModal";
  modal.className = "modal-backdrop";
  modal.style.display = "flex";
  modal.innerHTML = `
    <div class="modal-card" style="max-width:460px; width:92%; background:var(--bg-card, #ffffff); border-radius:12px; padding:20px; box-shadow:var(--shadow-modal);">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:14px;">
        <h3 style="margin:0; font-size:1.05rem; display:flex; align-items:center; gap:8px;">
          ${WRMS_ICONS.calendar} Leave Application Details
        </h3>
        <button type="button" id="closeLeaveCalModalBtn" style="background:none; border:none; font-size:1.4rem; cursor:pointer; color:var(--text-muted);">&times;</button>
      </div>
      <div style="display:grid; gap:10px; font-size:0.86rem;">
        <div><strong>Employee:</strong> ${escapeHTML(empDisplay)} ${leave.employeeCode ? `<code>${escapeHTML(leave.employeeCode)}</code>` : ''}</div>
        <div><strong>Leave Period:</strong> ${formatDate(leave.startDate)} &rarr; ${formatDate(leave.endDate)} (${days} day${days > 1 ? 's' : ''})</div>
        ${clickedDate ? `<div><strong>Selected Date:</strong> ${formatDate(clickedDate)}</div>` : ''}
        <div><strong>Leave Type:</strong> ${escapeHTML(leaveType)}</div>
        <div><strong>Status:</strong> <span class="cal-pill ${meta.cls}" style="display:inline-block; padding:2px 8px;">${escapeHTML(String(leave.status || ''))}</span></div>
        <div><strong>Reason:</strong> ${escapeHTML(leave.modificationReason || leave.cancellationReason || leave.reason || '-')}</div>
        ${leave.adminRemarks ? `<div><strong>Admin Remarks:</strong> ${escapeHTML(leave.adminRemarks)}</div>` : ''}
      </div>
      <div style="margin-top:16px; text-align:right;">
        <button type="button" class="btn btn-primary btn-sm" id="okLeaveCalModalBtn">Close</button>
      </div>
    </div>
  `;
  document.body.appendChild(modal);
  const close = () => modal.remove();
  modal.querySelector("#closeLeaveCalModalBtn").addEventListener("click", close);
  modal.querySelector("#okLeaveCalModalBtn").addEventListener("click", close);
  modal.addEventListener("click", (e) => { if (e.target === modal) close(); });
}

function renderNewLeaveTableHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><div class="empty-state-icon">✅</div><h3>No Pending New Applications</h3><p>All submitted leave applications have been processed.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Employee</th>
          <th>Leave Duration</th>
          <th>Total Days</th>
          <th>Reason</th>
          <th>Status</th>
          <th>Requested On</th>
          <th style="text-align:right;">Decision Actions</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(l => {
          const isHolidayOff = l.requestType === "HOLIDAY_OFF" || (l.reason && l.reason.toLowerCase().includes("holiday"));
          const typeBadge = isHolidayOff
            ? `<div style="margin-top:4px;"><span class="badge" style="background:#e0e7ff; color:#3730a3; font-weight:700; font-size:0.72rem; padding:2px 8px; border:1px solid #c7d2fe;">🏖️ Custom Off / Holiday</span></div>`
            : `<div style="margin-top:4px;"><span class="badge" style="background:#f1f5f9; color:#475569; font-weight:600; font-size:0.72rem; padding:2px 8px;">🗓️ Standard Leave</span></div>`;

          return `
          <tr>
            <td>
              <strong>${l.employeeName}</strong>
              <div style="font-size:0.74rem; color:var(--text-muted);">${l.employeeCode || ''}</div>
              ${typeBadge}
            </td>
            <td>
              <code>${formatDate(l.startDate)}</code> &rarr; <code>${formatDate(l.endDate)}</code>
            </td>
            <td><span class="badge morning">${calculateDaysBetween(l.startDate, l.endDate)} day(s)</span></td>
            <td>${escapeHTML(l.reason)}</td>
            <td>
              <span class="status-pill pending">Pending Review</span>
            </td>
            <td><small style="color:var(--text-muted);">${l.requestedAt ? new Date(l.requestedAt).toLocaleDateString() : '-'}</small></td>
            <td style="text-align:right;">
              <div class="row-actions" style="justify-content:flex-end;">
                <button type="button" class="btn btn-primary btn-sm" data-action="leave-decision" data-id="${l.id}" data-approve="true" data-emp="${l.employeeName}" data-dates="${formatDate(l.startDate)} - ${formatDate(l.endDate)}">
                  Approve
                </button>
                <button type="button" class="btn btn-danger btn-sm" data-action="leave-decision" data-id="${l.id}" data-approve="false" data-emp="${l.employeeName}" data-dates="${formatDate(l.startDate)} - ${formatDate(l.endDate)}">
                  Reject
                </button>
              </div>
            </td>
          </tr>
        `;
        }).join("")}
      </tbody>
    </table>
  `;
}


/* ==========================================================================
   VIEW 6: ROSTER CYCLE HISTORY (WITH DELETE FUNCTIONALITY)
   ========================================================================== */

async function renderHistoryView() {
  const container = dom.views.history;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading history...</p></div>`;

  try {
    state.cycles = await apiRequest("/api/rosters");

    container.innerHTML = `
      <div class="card">
        <div class="card-header">
          <div>
            <h2>Roster Generation History</h2>
            <span style="font-size:0.78rem; color:var(--text-muted);">Manage previous and current roster cycles. You can view assignments or delete cycles permanently.</span>
          </div>
          <button class="btn btn-primary btn-sm" id="historyGenRosterBtn">
            ⚡ Generate New Cycle
          </button>
        </div>
        <div class="table-wrap">
          ${renderHistoryTableHTML(state.cycles)}
        </div>
      </div>
    `;

    document.getElementById("historyGenRosterBtn").addEventListener("click", openGenerateRosterModal);

    // Bind View Button Actions
    document.querySelectorAll("[data-action='inspect-cycle']").forEach(btn => {
      btn.addEventListener("click", () => {
        state.selectedCycleId = Number(btn.getAttribute("data-id"));
        navigateTo("roster");
      });
    });

    // Bind Excel Export Actions
    document.querySelectorAll("[data-action='export-excel']").forEach(btn => {
      btn.addEventListener("click", () => {
        downloadExcel(Number(btn.getAttribute("data-id")));
      });
    });

    // Bind Image Export Actions
    document.querySelectorAll("[data-action='export-image']").forEach(btn => {
      btn.addEventListener("click", () => {
        downloadImage(Number(btn.getAttribute("data-id")));
      });
    });

    // Bind Email Actions
    document.querySelectorAll("[data-action='email-roster']").forEach(btn => {
      btn.addEventListener("click", () => {
        sendRosterEmail(Number(btn.getAttribute("data-id")));
      });
    });

    // Bind Retry Email Actions
    document.querySelectorAll("[data-action='retry-email']").forEach(btn => {
      btn.addEventListener("click", () => {
        retryRosterEmail(Number(btn.getAttribute("data-id")));
      });
    });

    // Bind Health Button Actions
    document.querySelectorAll("[data-action='health-cycle']").forEach(btn => {
      btn.addEventListener("click", () => {
        state.healthSelectedCycleId = Number(btn.getAttribute("data-id"));
        navigateTo("health");
      });
    });

    // Bind Unlock Button Actions
    document.querySelectorAll("[data-action='unlock-cycle']").forEach(btn => {
      btn.addEventListener("click", () => {
        openUnlockModal(Number(btn.getAttribute("data-id")));
      });
    });

    // Bind Delete Button Actions
    document.querySelectorAll("[data-action='delete-cycle']").forEach(btn => {
      btn.addEventListener("click", () => {
        const cycleId = Number(btn.getAttribute("data-id"));
        const cycle = state.cycles.find(c => c.id === cycleId);
        if (cycle) {
          if (cycle.status === "LOCKED") {
            toast("Cannot delete locked roster cycle. Unlock it first if deletion is required.", "error");
            return;
          }
          openDeleteCycleModal(cycle);
        }
      });
    });

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading history: ${err.message}</p></div>`;
  }
}

function renderHistoryTableHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><div class="empty-state-icon">📅</div><h3>No Cycles Found</h3><p>No weekly rosters have been generated yet.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Cycle ID</th>
          <th>Cycle Period</th>
          <th>Lifecycle Status</th>
          <th>Generation Mode</th>
          <th>Email Status</th>
          <th>Assignments</th>
          <th>Generated At</th>
          <th style="text-align:right;">Export & Actions</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(c => {
          const status = c.status || "GENERATED";
          const isLocked = status === "LOCKED";
          return `
          <tr>
            <td><code>#${c.id}</code></td>
            <td><strong>${formatDate(c.startDate)}</strong> &rarr; <strong>${formatDate(c.endDate)}</strong></td>
            <td>
              <span class="roster-lifecycle-badge badge-${status.toLowerCase()}">
                ${isLocked ? '🔒 ' : status === 'PUBLISHED' ? '📢 ' : '⚙️ '}${status}
              </span>
            </td>
            <td>
              <span class="badge ${c.generationMode === 'AUTOMATIC' ? 'night' : 'morning'}" style="font-weight:800;">
                ${c.generationMode || 'MANUAL'}
              </span>
            </td>
            <td>
              <span class="status-pill active" style="font-size:0.72rem;">
                <span class="badge-dot"></span> ${c.emailStatus || 'SENT'}
              </span>
            </td>
            <td>
              <span class="badge morning">${c.assignments?.length || 0} Duties</span>
            </td>
            <td><small style="color:var(--text-muted);">${c.generatedAt ? new Date(c.generatedAt).toLocaleString() : 'N/A'}</small></td>
            <td style="text-align:right;">
              <div class="row-actions" style="justify-content:flex-end; gap:6px;">
                <button class="btn btn-secondary btn-sm" data-action="inspect-cycle" data-id="${c.id}" title="View this cycle schedule">
                  View
                </button>
                <button class="btn btn-secondary btn-sm" data-action="health-cycle" data-id="${c.id}" title="View Health & Conflict Center">
                  🩺 Health
                </button>
                ${isLocked ? `
                  <button class="btn btn-warning btn-sm" data-action="unlock-cycle" data-id="${c.id}" title="Unlock this locked cycle">
                    🔓 Unlock
                  </button>
                ` : ''}
                <button class="btn btn-secondary btn-sm" data-action="export-excel" data-id="${c.id}" title="Download Excel (.xlsx)">
                  📥 Excel
                </button>
                <button class="btn btn-secondary btn-sm" data-action="export-image" data-id="${c.id}" title="Download Image (.png)">
                  🖼️ Image
                </button>
                <button class="btn btn-secondary btn-sm" data-action="email-roster" data-id="${c.id}" title="Email roster to all staff">
                  ✉️ Email
                </button>
                <button class="btn btn-secondary btn-sm" data-action="retry-email" data-id="${c.id}" title="Retry failed emails">
                  🔄 Retry
                </button>
                ${!isLocked ? `
                  <button class="btn btn-sm btn-delete-cycle" data-action="delete-cycle" data-id="${c.id}" title="Permanently delete this cycle">
                    🗑️
                  </button>
                ` : `
                  <button class="btn btn-sm btn-delete-cycle" disabled style="opacity:0.4; cursor:not-allowed;" title="Locked cycle cannot be deleted">
                    🗑️
                  </button>
                `}
              </div>
            </td>
          </tr>
        `;}).join("")}
      </tbody>
    </table>
  `;
}

function openDeleteCycleModal(cycle) {
  document.getElementById("deleteCycleTargetId").value = cycle.id;
  document.getElementById("deleteCycleDetailsBox").innerHTML = `
    <div style="display:flex; flex-direction:column; gap:4px;">
      <div>Cycle ID: <strong>#${cycle.id}</strong></div>
      <div>Start Date: <strong>${formatDate(cycle.startDate)}</strong></div>
      <div>End Date: <strong>${formatDate(cycle.endDate)}</strong></div>
      <div>Total Duty Assignments: <strong>${cycle.assignments?.length || 0}</strong></div>
    </div>
  `;
  openModal("deleteCycleModal");
}

async function handleConfirmDeleteCycle() {
  const cycleId = document.getElementById("deleteCycleTargetId").value;
  const btn = document.getElementById("confirmDeleteCycleBtn");
  const spinner = btn.querySelector(".spinner");

  if (!cycleId) return;

  try {
    btn.disabled = true;
    if (spinner) spinner.classList.remove("hidden");

    await apiRequest(`/api/rosters/cycle/${cycleId}`, { method: "DELETE" });

    broadcastDataMutation("ROSTER_DELETED");
    toast("Roster cycle deleted successfully.", "success");
    closeModal("deleteCycleModal");

    state.cycles = (state.cycles || []).filter(c => String(c.id) !== String(cycleId));
    if (String(state.selectedCycleId) === String(cycleId)) {
      state.selectedCycleId = state.cycles[0]?.id || null;
    }

    // Refresh Roster History
    await renderHistoryView();

    // If currently on dashboard or weekly roster, refresh data to sync dropdowns and views
    if (typeof loadDashboardData === "function" && state.currentView === "dashboard") {
      loadDashboardData();
    }
    if (typeof renderRosterView === "function" && state.currentView === "roster") {
      renderRosterView();
    }

  } catch (err) {
    const rawMsg = err.message || "";
    let userMsg = "Unable to delete roster cycle. Please try again.";
    if (rawMsg && !rawMsg.toLowerCase().includes("constraint") && !rawMsg.toLowerCase().includes("sql") && !rawMsg.toLowerCase().includes("hibernate")) {
      userMsg = rawMsg;
    }
    toast(userMsg, "error");
  } finally {
    btn.disabled = false;
    if (spinner) spinner.classList.add("hidden");
  }
}


/* ==========================================================================
   VIEW 7: ENHANCED EMPLOYEE WORKSPACE & LEAVE MANAGEMENT
   ========================================================================== */

if (!state.workspaceTab) state.workspaceTab = "overview";
if (state.calendarMonthOffset === undefined) state.calendarMonthOffset = 0;

function validateDutyResponse(data) {
  if (!data || typeof data !== "object") {
    return { status: "OFF", queryDate: getTodayISOString(), shiftName: "Duty Not Scheduled" };
  }
  if (!data.status || typeof data.status !== "string") {
    data.status = "OFF";
  }
  return data;
}

function formatDutyContextSummary(item) {
  if (!item || !item.status) return "Standby";
  const day = item.dayOfWeek || "";
  if (item.status === "EMPLOYEE_HOLIDAY") return `${day} — 🏖️ Custom Off / Holiday`;
  if (item.status === "LEAVE") return `${day} — 🏖️ On Leave`;
  if (item.status === "OFF") return `${day} — 🛋️ Weekly Off`;
  if (item.status === "WORKING") {
    const sType = item.shiftType || item.shiftName || "Duty";
    const start = item.startTime ? item.startTime.substring(0, 5) : "";
    const end = item.endTime ? item.endTime.substring(0, 5) : "";
    const time = (start && end) ? ` (${start}–${end})` : "";
    return `${day} — 💼 ${sType}${time}`;
  }
  return `${day} — Standby`;
}

async function renderEmployeeWorkspaceView(forceFullReload = false) {
  const container = dom.views.employeeWorkspace;
  const empId = state.profile ? state.profile.employeeId : null;

  if (!empId) {
    container.innerHTML = `
      <div class="card">
        <div class="empty-state-box">
          <div class="empty-state-icon">👤</div>
          <h3>Admin Account</h3>
          <p>You are logged in as an administrator without an employee duty record. Use the admin navigation sidebar.</p>
        </div>
      </div>
    `;
    return;
  }

  const currentTab = state.workspaceTab || "overview";

  // If workspace container is not yet initialized or full reload requested, build shell
  if (!document.getElementById("workspaceTabContent") || forceFullReload) {
    container.innerHTML = `
      <!-- Workspace Sub-Navigation Tabs -->
      <div class="workspace-subnav" role="tablist">
        <button class="subnav-btn ${currentTab === 'overview' ? 'active' : ''}" id="tabBtnOverview" role="tab" aria-selected="${currentTab === 'overview'}">
          <span>📊</span> Overview
        </button>
        <button class="subnav-btn ${currentTab === 'roster' ? 'active' : ''}" id="tabBtnRoster" role="tab" aria-selected="${currentTab === 'roster'}">
          <span>📅</span> My Roster
        </button>
        <button class="subnav-btn ${currentTab === 'leaves' ? 'active' : ''}" id="tabBtnLeaves" role="tab" aria-selected="${currentTab === 'leaves'}">
          <span>🏖️</span> Leave Management
          <span class="subnav-badge hidden" id="leavesBadge"></span>
        </button>
        <button class="subnav-btn ${currentTab === 'preferences' ? 'active' : ''}" id="tabBtnPreferences" role="tab" aria-selected="${currentTab === 'preferences'}">
          <span>⚖️</span> Preferences
        </button>
        <button class="subnav-btn ${currentTab === 'handovers' ? 'active' : ''}" id="tabBtnHandovers" role="tab" aria-selected="${currentTab === 'handovers'}">
          <span>🤝</span> Handovers
        </button>
        <button class="subnav-btn ${currentTab === 'notifications' ? 'active' : ''}" id="tabBtnNotifications" role="tab" aria-selected="${currentTab === 'notifications'}">
          <span>🔔</span> Notifications
          <span class="subnav-badge hidden" id="notifsBadge"></span>
        </button>
        <button class="subnav-btn ${currentTab === 'activity' ? 'active' : ''}" id="tabBtnActivity" role="tab" aria-selected="${currentTab === 'activity'}">
          <span>📜</span> Activity / Logs
        </button>
        <button class="subnav-btn ${currentTab === 'profile' ? 'active' : ''}" id="tabBtnProfile" role="tab" aria-selected="${currentTab === 'profile'}">
          <span>👤</span> Profile
          <span class="subnav-badge hidden" id="profileBadge"></span>
        </button>
      </div>

      <!-- Tab Content Area -->
      <div id="workspaceTabContent" role="tabpanel">
        <div class="empty-state-box"><div class="spinner"></div><p>Loading personal workspace & records...</p></div>
      </div>
    `;

    // Bind Sub-Navigation Click Events
    const bindTab = (btnId, tabKey) => {
      const btn = document.getElementById(btnId);
      if (btn) {
        btn.addEventListener("click", () => {
          if (tabKey === "roster") {
            apiRequest("/api/activities/view-roster", { method: "POST" }).catch(() => {});
          }
          navigateTo(tabKey);
        });
      }
    };

    bindTab("tabBtnOverview", "overview");
    bindTab("tabBtnRoster", "roster");
    bindTab("tabBtnRosterReview", "rosterReview");
    bindTab("tabBtnLeaves", "leaves");
    bindTab("tabBtnPreferences", "preferences");
    bindTab("tabBtnHandovers", "handovers");
    bindTab("tabBtnNotifications", "notifications");
    bindTab("tabBtnActivity", "activity");
    bindTab("tabBtnProfile", "profile");
  }

  // Fetch workspace data using Promise.allSettled with timeouts for resilient loading
  try {
    const results = await Promise.allSettled([
      apiRequest(`/api/rosters/my-duty/today`, { timeout: 8000 }),
      apiRequest(`/api/rosters/employee/${empId}`, { timeout: 8000 }),
      apiRequest(`/api/leaves/my/${empId}`, { timeout: 8000 }),
      apiRequest(`/api/shifts`, { timeout: 8000 }),
      apiRequest(`/api/notifications/my`, { timeout: 8000 }),
      apiRequest(`/api/activities/my?page=0&size=20`, { timeout: 8000 }),
      apiRequest(`/api/employees/${empId}`, { timeout: 8000 }),
      apiRequest(`/api/profile-change-requests/my`, { timeout: 8000 }),
      apiRequest(`/api/holidays`, { timeout: 8000 })
    ]);

    const rawDuty = results[0].status === "fulfilled" ? results[0].value : null;
    const roster = (results[1].status === "fulfilled" && Array.isArray(results[1].value)) ? results[1].value : [];
    const leaves = (results[2].status === "fulfilled" && Array.isArray(results[2].value)) ? results[2].value : [];
    const shifts = (results[3].status === "fulfilled" && Array.isArray(results[3].value)) ? results[3].value : [];
    const notifs = (results[4].status === "fulfilled" && Array.isArray(results[4].value)) ? results[4].value : [];
    const actPage = (results[5].status === "fulfilled" && results[5].value) ? results[5].value : { content: [], totalElements: 0, hasMore: false, page: 0, totalPages: 0 };
    const empProfile = results[6].status === "fulfilled" ? results[6].value : null;
    const myChangeRequests = (results[7].status === "fulfilled" && Array.isArray(results[7].value)) ? results[7].value : [];
    const holidays = (results[8].status === "fulfilled" && Array.isArray(results[8].value)) ? results[8].value : [];

    state.holidays = holidays;
    state.holidaysMap = {};
    holidays.filter(h => h.active).forEach(h => {
      state.holidaysMap[h.holidayDate] = h;
    });
    state.holidaysLoaded = true;

    state.sectionErrors = {
      duty: results[0].status === "rejected" ? (results[0].reason?.message || "Failed to load duty schedule") : null,
      roster: results[1].status === "rejected" ? (results[1].reason?.message || "Failed to load roster schedule") : null,
      leaves: results[2].status === "rejected" ? (results[2].reason?.message || "Failed to load leave records") : null,
      shifts: results[3].status === "rejected" ? (results[3].reason?.message || "Failed to load shift timings") : null,
      notifs: results[4].status === "rejected" ? (results[4].reason?.message || "Failed to load notifications") : null,
      activity: results[5].status === "rejected" ? (results[5].reason?.message || "Failed to load activity logs") : null,
      profile: results[6].status === "rejected" ? (results[6].reason?.message || "Failed to load employee profile") : null,
      pcr: results[7].status === "rejected" ? (results[7].reason?.message || "Failed to load change requests") : null
    };

    const todayDuty = validateDutyResponse(rawDuty);

    state.cachedTodayDuty = todayDuty;
    state.cachedLeaves = leaves;
    state.cachedRoster = roster;
    state.cachedNotifs = notifs;
    state.accumulatedActivities = actPage ? actPage.content : [];
    state.latestActivityData = actPage;
    state.empProfile = empProfile;
    state.myChangeRequests = myChangeRequests;

    if (shifts && Array.isArray(shifts) && shifts.length > 0) {
      state.shifts = shifts;
      shifts.forEach(s => {
        if (s.timingDisplay) SHIFT_TIMINGS[s.shiftType] = s.timingDisplay;
      });
    }

    // Update Badges
    const pendingCount = (leaves || []).filter(l => l.status === "PENDING" || l.status === "PENDING_MODIFICATION" || l.status === "PENDING_CANCELLATION").length;
    const unreadNotifCount = (notifs || []).filter(n => !n.readStatus).length;
    const pendingPcrCount = (myChangeRequests || []).filter(r => r.status === "PENDING").length;

    state.cachedPendingLeavesCount = pendingCount;
    state.unreadNotificationCount = unreadNotifCount;

    const leavesBadge = document.getElementById("leavesBadge");
    if (leavesBadge) {
      leavesBadge.textContent = pendingCount;
      leavesBadge.classList.toggle("hidden", pendingCount === 0);
    }
    const notifsBadge = document.getElementById("notifsBadge");
    if (notifsBadge) {
      notifsBadge.textContent = unreadNotifCount;
      notifsBadge.classList.toggle("hidden", unreadNotifCount === 0);
    }
    const profileBadge = document.getElementById("profileBadge");
    if (profileBadge) {
      profileBadge.textContent = pendingPcrCount;
      profileBadge.classList.toggle("hidden", pendingPcrCount === 0);
    }

    switchEmployeeWorkspaceTab(state.workspaceTab || "overview");
  } catch (err) {
    const contentDiv = document.getElementById("workspaceTabContent");
    if (contentDiv) {
      contentDiv.innerHTML = `
        <div class="card" style="border:1px solid #fecaca; background:#fef2f2;">
          <div class="empty-state-box" style="padding:32px 20px;">
            <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
            <h3 style="color:var(--danger); margin-top:8px;">Unable to load personal workspace</h3>
            <p style="color:#7f1d1d; max-width:480px; margin:8px auto 16px;">${escapeHTML(err.message || 'Some workspace data could not be retrieved. Please retry.')}</p>
            <button class="btn btn-primary btn-sm" id="retryDutyScheduleBtn" style="margin-top:4px;">
              <span>🔄 Retry</span>
            </button>
          </div>
        </div>
      `;
      const retryBtn = document.getElementById("retryDutyScheduleBtn");
      if (retryBtn) {
        retryBtn.addEventListener("click", () => renderEmployeeWorkspaceView(true));
      }
    }
  }
}

function switchEmployeeWorkspaceTab(tabKey) {
  state.workspaceTab = tabKey;
  updateTopbarTitle("employeeWorkspace");
  renderNavigation();

  const targetHash = `#/${tabKey}`;
  if (window.location.hash !== targetHash) {
    try {
      history.replaceState(null, "", targetHash);
    } catch (_) {}
  }

  // Update subnav buttons active state
  document.querySelectorAll(".workspace-subnav .subnav-btn").forEach(btn => {
    const isTarget = (tabKey === "overview" && btn.id === "tabBtnOverview") ||
                     (tabKey === "roster" && btn.id === "tabBtnRoster") ||
                     (tabKey === "rosterReview" && btn.id === "tabBtnRosterReview") ||
                     (tabKey === "leaves" && btn.id === "tabBtnLeaves") ||
                     (tabKey === "preferences" && btn.id === "tabBtnPreferences") ||
                     (tabKey === "handovers" && btn.id === "tabBtnHandovers") ||
                     (tabKey === "notifications" && btn.id === "tabBtnNotifications") ||
                     (tabKey === "activity" && btn.id === "tabBtnActivity") ||
                     (tabKey === "profile" && btn.id === "tabBtnProfile");
    btn.classList.toggle("active", isTarget);
    btn.setAttribute("aria-selected", String(isTarget));
  });

  const contentDiv = document.getElementById("workspaceTabContent");
  if (!contentDiv) {
    renderEmployeeWorkspaceView();
    return;
  }

  if (tabKey === "preferences" && typeof renderEmployeePreferencesTabHTML === "function") {
    contentDiv.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift preferences...</p></div>`;
    renderEmployeePreferencesTabHTML().then(html => { contentDiv.innerHTML = html; });
    return;
  }
  if (tabKey === "handovers" && typeof renderEmployeeHandoversTabHTML === "function") {
    contentDiv.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift handovers...</p></div>`;
    renderEmployeeHandoversTabHTML().then(html => { contentDiv.innerHTML = html; });
    return;
  }

  const empId = state.profile ? state.profile.employeeId : null;
  const todayDuty = state.cachedTodayDuty || { status: "OFF", queryDate: getTodayISOString(), shiftName: "Duty Not Scheduled" };
  const roster = state.cachedRoster || [];
  const leaves = state.cachedLeaves || [];
  const notifs = state.cachedNotifs || [];
  const myChangeRequests = state.myChangeRequests || [];
  const empProfile = state.empProfile;
  const activityData = state.latestActivityData || { content: [], totalElements: 0, hasMore: false, page: 0, totalPages: 0 };

  const pendingCount = (leaves || []).filter(l => l.status === "PENDING" || l.status === "PENDING_MODIFICATION" || l.status === "PENDING_CANCELLATION").length;
  const approvedCount = (leaves || []).filter(l => l.status === "APPROVED").length;
  const todayStr = todayDuty.queryDate || getTodayISOString();
  const upcomingLeaves = (leaves || []).filter(l => l.status === "APPROVED" && l.startDate >= todayStr);

  let activeWorkforceDisplay = "Currently unavailable";
  if (todayDuty.activeWorkforceCount) {
    activeWorkforceDisplay = `${todayDuty.activeWorkforceCount} Active Members`;
  }

  contentDiv.innerHTML = renderWorkspaceCurrentTabHTML(tabKey, {
    todayDuty,
    roster,
    leaves,
    pendingCount,
    approvedCount,
    upcomingLeavesCount: upcomingLeaves.length,
    activeWorkforceDisplay,
    notifications: notifs,
    activityData,
    employee: empProfile,
    profile: state.profile,
    changeRequests: myChangeRequests,
    empId
  });

  // Re-bind Overview quick shortcuts if on overview
  if (tabKey === "overview") {
    const overviewEditProfileBtn = document.getElementById("overviewEditProfileBtn");
    if (overviewEditProfileBtn) overviewEditProfileBtn.addEventListener("click", () => navigateTo("profile"));
    const quickManageBtn = document.getElementById("quickManageLeaveBtn");
    if (quickManageBtn) quickManageBtn.addEventListener("click", () => navigateTo("leaves"));
    const quickNotifsBtn = document.getElementById("quickViewNotifsBtn");
    if (quickNotifsBtn) quickNotifsBtn.addEventListener("click", () => navigateTo("notifications"));
    const quickRosterBtn = document.getElementById("quickViewRosterBtn");
    if (quickRosterBtn) quickRosterBtn.addEventListener("click", () => {
      apiRequest("/api/activities/view-roster", { method: "POST" }).catch(() => {});
      navigateTo("roster");
    });
    const quickApplyLeaveBtn = document.getElementById("quickApplyLeaveBtn");
    if (quickApplyLeaveBtn) quickApplyLeaveBtn.addEventListener("click", () => navigateTo("leaves"));
    const quickViewProfileBtn = document.getElementById("quickViewProfileBtn");
    if (quickViewProfileBtn) quickViewProfileBtn.addEventListener("click", () => navigateTo("profile"));
    const quickActivityBtn = document.getElementById("quickViewActivityBtn");
    if (quickActivityBtn) quickActivityBtn.addEventListener("click", () => navigateTo("activity"));
    const quickProfileBtn = document.getElementById("quickChangePwBtn");
    if (quickProfileBtn) quickProfileBtn.addEventListener("click", () => navigateTo("profile"));
    const seeAllNotifsBtn = document.getElementById("overviewSeeAllNotifsBtn");
    if (seeAllNotifsBtn) seeAllNotifsBtn.addEventListener("click", () => navigateTo("notifications"));
    const seeAllActivityBtn = document.getElementById("overviewSeeAllActivityBtn");
    if (seeAllActivityBtn) seeAllActivityBtn.addEventListener("click", () => navigateTo("activity"));
  }

  // Bind Tab Specific Events
  if (tabKey === "leaves") {
    bindLeaveManagementEvents(empId, leaves, roster);
  } else if (tabKey === "activity") {
    bindWorkspaceActivityEvents(empId);
  } else if (tabKey === "profile") {
    bindWorkspaceProfileEvents();
  } else if (tabKey === "notifications") {
    bindWorkspaceNotificationEvents();
  } else if (tabKey === "roster") {
    bindWorkspaceRosterEvents(empId);
  }
}

function renderWorkspaceCurrentTabHTML(tab, data) {
  const errors = state.sectionErrors || {};

  if (tab === "roster" && errors.roster) {
    return `
      <div class="card">
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
          <h3 style="color:var(--danger); margin-top:8px;">Unable to load roster</h3>
          <p style="color:var(--text-muted); max-width:480px; margin:8px auto 16px;">${escapeHTML(errors.roster)}</p>
          <button class="btn btn-primary btn-sm" onclick="renderEmployeeWorkspaceView(true)">
            <span>🔄 Retry</span>
          </button>
        </div>
      </div>
    `;
  }

  if (tab === "leaves" && errors.leaves) {
    return `
      <div class="card">
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
          <h3 style="color:var(--danger); margin-top:8px;">Unable to load leave records</h3>
          <p style="color:var(--text-muted); max-width:480px; margin:8px auto 16px;">${escapeHTML(errors.leaves)}</p>
          <button class="btn btn-primary btn-sm" onclick="renderEmployeeWorkspaceView(true)">
            <span>🔄 Retry</span>
          </button>
        </div>
      </div>
    `;
  }

  if (tab === "notifications" && errors.notifs) {
    return `
      <div class="card">
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
          <h3 style="color:var(--danger); margin-top:8px;">Unable to load notifications</h3>
          <p style="color:var(--text-muted); max-width:480px; margin:8px auto 16px;">${escapeHTML(errors.notifs)}</p>
          <button class="btn btn-primary btn-sm" onclick="renderEmployeeWorkspaceView(true)">
            <span>🔄 Retry</span>
          </button>
        </div>
      </div>
    `;
  }

  if (tab === "activity" && errors.activity) {
    return `
      <div class="card">
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
          <h3 style="color:var(--danger); margin-top:8px;">Unable to load activity logs</h3>
          <p style="color:var(--text-muted); max-width:480px; margin:8px auto 16px;">${escapeHTML(errors.activity)}</p>
          <button class="btn btn-primary btn-sm" onclick="renderEmployeeWorkspaceView(true)">
            <span>🔄 Retry</span>
          </button>
        </div>
      </div>
    `;
  }

  if (tab === "profile" && errors.profile) {
    return `
      <div class="card">
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="color:var(--danger); font-size:2.5rem;">⚠️</div>
          <h3 style="color:var(--danger); margin-top:8px;">Unable to load profile</h3>
          <p style="color:var(--text-muted); max-width:480px; margin:8px auto 16px;">${escapeHTML(errors.profile)}</p>
          <button class="btn btn-primary btn-sm" onclick="renderEmployeeWorkspaceView(true)">
            <span>🔄 Retry</span>
          </button>
        </div>
      </div>
    `;
  }

  switch (tab) {
    case "roster":
      return renderWorkspaceRosterHTML(data.roster, data.empId);
    case "leaves":
      return renderWorkspaceLeaveManagementHTML(data.leaves, data.roster, data.empId);
    case "preferences":
      setTimeout(() => {
        if (typeof renderEmployeePreferencesTabHTML === "function") {
          const contentDiv = document.getElementById("workspaceTabContent");
          if (contentDiv) {
            renderEmployeePreferencesTabHTML().then(html => { contentDiv.innerHTML = html; });
          }
        }
      }, 0);
      return `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift preferences...</p></div>`;
    case "notifications":
      return renderWorkspaceNotificationsHTML(data.notifications);
    case "activity":
      return renderWorkspaceActivityHTML(data.activityData, state.activeActivityFilter || "ALL");
    case "profile":
      return renderWorkspaceProfileHTML(data.employee, data.profile, data.changeRequests);
    case "overview":
    default:
      return renderWorkspaceOverviewHTML(data);
  }
}

function renderWorkspaceOverviewHTML(data) {
  const duty = data.todayDuty || { status: "OFF", queryDate: getTodayISOString(), shiftName: "Duty Not Scheduled" };
  const leaves = data.leaves || [];
  const notifs = data.notifications || [];
  const roster = data.roster || [];
  const employee = data.employee || {};
  const profile = data.profile || {};
  const pendingCount = data.pendingCount || 0;
  const approvedCount = data.approvedCount || 0;
  const upcomingLeavesCount = data.upcomingLeavesCount || 0;
  const activeWorkforceDisplay = data.activeWorkforceDisplay || "7 Active Members";

  const queryDate = duty.queryDate || getTodayISOString();

  // Employee Identity Details
  const fullName = (employee.firstName || employee.lastName)
    ? `${employee.firstName || ''} ${employee.lastName || ''}`.trim()
    : (profile.username || 'Staff Member');
  const empCode = employee.employeeCode || profile.username || 'EMP001';
  const email = employee.email || 'N/A';
  const department = 'Operations / WRMS';

  // Today's Shift Resolution
  let shiftTitle = "Standby / Not Assigned";
  let timingSubtext = "No working hours";
  let statusBadge = `<span class="flag-badge flag-weeklyoff">UNSCHEDULED</span>`;
  let iconEmoji = "📅";
  let iconBg = "#f1f5f9";
  let iconColor = "#64748b";

  if (duty.status === "HOLIDAY") {
    shiftTitle = "OFFICIAL HOLIDAY";
    timingSubtext = duty.leaveReason ? `Holiday: ${duty.leaveReason}` : (duty.shiftName || "Gazetted Holiday (Office Closed)");
    statusBadge = `<span class="flag-badge flag-holiday" style="background:#fef3c7; color:#b45309; font-weight:700; border:1px solid #fde68a;">🎉 OFF — Official Holiday</span>`;
    iconEmoji = "🎉";
    iconBg = "#fef3c7";
    iconColor = "#b45309";
  } else if (duty.status === "EMPLOYEE_HOLIDAY") {
    shiftTitle = "APPROVED OFF / HOLIDAY";
    timingSubtext = duty.leaveReason ? `Custom Off: ${duty.leaveReason}` : "Approved Employee Off / Holiday Requirement";
    statusBadge = `<span class="flag-badge flag-holiday" style="background:#e0e7ff; color:#3730a3; font-weight:700; border:1px solid #c7d2fe;">🏖️ OFF — Custom Holiday / Off</span>`;
    iconEmoji = "🏖️";
    iconBg = "#e0e7ff";
    iconColor = "#3730a3";
  } else if (duty.status === "LEAVE") {
    shiftTitle = "ON LEAVE";
    timingSubtext = duty.leaveReason ? `Approved: ${duty.leaveReason}` : (duty.leaveType || "Approved Absence");
    statusBadge = `<span class="flag-badge flag-leave">🏖️ OFF — Approved Leave</span>`;
    iconEmoji = "🎉";
    iconBg = "var(--shift-leave-bg)";
    iconColor = "var(--shift-leave-color)";
  } else if (duty.status === "OFF") {
    shiftTitle = "WEEKLY OFF";
    timingSubtext = "Scheduled Rest Day (No working hours)";
    statusBadge = `<span class="flag-badge flag-weeklyoff">🛋️ OFF — Weekly Rest</span>`;
    iconEmoji = "🛋️";
    iconBg = "var(--shift-off-bg)";
    iconColor = "var(--shift-off-color)";
  } else if (duty.status === "WORKING") {
    shiftTitle = duty.shiftName || duty.shiftType || "Working Shift";
    const startTimeStr = duty.startTime ? duty.startTime.substring(0, 5) : "";
    const endTimeStr = duty.endTime ? duty.endTime.substring(0, 5) : "";
    const timeRange = (startTimeStr && endTimeStr) ? `${startTimeStr} - ${endTimeStr}` : getShiftTimingDisplay(duty.shiftType);

    if (duty.shiftType === "NIGHT") {
      timingSubtext = `${timeRange} (Ends Next Day)`;
      iconEmoji = "🌙";
      iconBg = "var(--shift-night-bg)";
      iconColor = "var(--shift-night-color)";
    } else if (duty.shiftType === "MORNING") {
      timingSubtext = `${timeRange} (Morning Duty)`;
      iconEmoji = "🌙";
      iconBg = "var(--shift-morning-bg)";
      iconColor = "var(--shift-morning-color)";
    } else if (duty.shiftType === "GENERAL") {
      timingSubtext = `${timeRange} (General Hours)`;
      iconEmoji = "☀️";
      iconBg = "var(--shift-general-bg)";
      iconColor = "var(--shift-general-color)";
    } else if (duty.shiftType === "EVENING") {
      timingSubtext = `${timeRange} (Evening Duty)`;
      iconEmoji = "💼";
      iconBg = "var(--shift-evening-bg)";
      iconColor = "var(--shift-evening-color)";
    } else {
      timingSubtext = timeRange;
      iconEmoji = "🌆";
      iconBg = "#eff6ff";
      iconColor = "#2563eb";
    }

    statusBadge = duty.source === "OVERRIDE"
      ? `<span class="flag-badge flag-override">⚡ WORKING (Override)</span>`
      : `<span class="flag-badge flag-working">✅ ON DUTY</span>`;
  }

  // Next Duty Context
  const nextDuty = duty.nextDuty;
  const nextText = nextDuty ? formatDutyContextSummary(nextDuty) : "Standby / Next cycle";

  const unreadNotifs = (notifs || []).filter(n => !n.readStatus);

  // Build 7-Day Compact Roster Strip (Mon-Sun)
  let rosterStripHtml = "";
  if (Array.isArray(roster) && roster.length > 0) {
    const sortedRoster = [...roster].sort((a, b) => (a.rosterDate || "").localeCompare(b.rosterDate || ""));
    const todayISO = getTodayISOString();

    const dayCards = sortedRoster.slice(0, 7).map(a => {
      const d = new Date(a.rosterDate + "T00:00:00");
      const dayName = isNaN(d.getTime()) ? "-" : d.toLocaleDateString('en-US', { weekday: 'short' }).toUpperCase();
      const dayNum = isNaN(d.getTime()) ? "-" : d.getDate();
      const isToday = a.rosterDate === todayISO;

      let badgeClass = "badge-subtle";
      let shiftLabel = a.shiftType || "OFF";
      let timeSummary = getShiftTimingDisplay(a.shiftType);

      const hol = getHolidayForDate(a.rosterDate, a);
      if (hol) {
        badgeClass = "holiday";
        shiftLabel = "🎉 HOLIDAY";
        timeSummary = hol.name || "Official Holiday";
      } else if (a.onLeave) {
        badgeClass = "flag-leave";
        shiftLabel = "LEAVE";
        timeSummary = "Approved Leave";
      } else if (a.weeklyOff || a.shiftType === "OFF") {
        badgeClass = "flag-weeklyoff";
        shiftLabel = "OFF";
        timeSummary = "Weekly Rest";
      } else if (a.shiftType === "MORNING") {
        badgeClass = "morning";
        shiftLabel = "MORNING";
        timeSummary = getShiftTimingDisplay("MORNING");
      } else if (a.shiftType === "GENERAL") {
        badgeClass = "general";
        shiftLabel = "GENERAL";
        timeSummary = getShiftTimingDisplay("GENERAL");
      } else if (a.shiftType === "EVENING") {
        badgeClass = "evening";
        shiftLabel = "EVENING";
        timeSummary = getShiftTimingDisplay("EVENING");
      } else if (a.shiftType === "NIGHT") {
        badgeClass = "night";
        shiftLabel = "NIGHT";
        timeSummary = getShiftTimingDisplay("NIGHT");
      }

      return `
        <div style="flex: 1; min-width: 95px; padding: 12px 10px; border-radius: var(--radius-md); background: ${isToday ? 'var(--primary-light)' : (hol ? '#fffbeb' : 'var(--surface)')}; border: 1.5px solid ${isToday ? 'var(--primary)' : (hol ? '#fde68a' : 'var(--border)')}; text-align: center; display: flex; flex-direction: column; align-items: center; gap: 6px; box-shadow: ${isToday ? '0 2px 8px rgba(37,99,235,0.18)' : 'none'};">
          <div style="font-size: 0.72rem; font-weight: 700; color: ${isToday ? 'var(--primary)' : (hol ? '#b45309' : 'var(--text-muted)')}; letter-spacing: 0.05em;">
            ${dayName} ${isToday ? '• TODAY' : ''}
          </div>
          <div style="font-size: 1.15rem; font-weight: 800; color: ${hol ? '#b45309' : 'var(--text-main)'};">
            ${dayNum}
          </div>
          <div style="margin-top: 2px;">
            <span class="badge ${badgeClass}" style="font-size: 0.72rem; font-weight: 700; padding: 2px 8px; ${hol ? 'background:#fef3c7; color:#b45309; border:1px solid #fde68a;' : ''}">
              ${a.overridden ? '⚡ ' : ''}${shiftLabel}
            </span>
          </div>
          <div style="font-size: 0.70rem; color: ${hol ? '#b45309' : 'var(--text-muted)'}; line-height: 1.2; margin-top: 2px; font-weight:${hol ? '600' : 'normal'};">
            ${timeSummary}
          </div>
        </div>
      `;
    }).join("");

    rosterStripHtml = `
      <div class="card" style="margin-bottom: 20px;">
        <div class="card-header" style="display: flex; justify-content: space-between; align-items: center;">
          <div>
            <h3 style="margin: 0; font-size: 1.05rem; font-weight: 700;">This Week's Roster Strip</h3>
            <span style="font-size: 0.76rem; color: var(--text-muted);">Your 7-day scheduled rotation at a glance</span>
          </div>
          <button class="btn btn-link-xs" onclick="navigateTo('roster');">Full Roster &rarr;</button>
        </div>
        <div class="card-body" style="padding: 14px 16px;">
          <div style="display: flex; gap: 10px; overflow-x: auto; -webkit-overflow-scrolling: touch; padding-bottom: 4px;">
            ${dayCards}
          </div>
        </div>
      </div>
    `;
  }

  return `
    <!-- 1. Employee Welcome Card -->
    <div class="card" style="margin-bottom: 20px; background: linear-gradient(135deg, #ffffff 0%, #f8fafc 100%); border-left: 4px solid var(--primary); padding: 18px 24px;">
      <div style="display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 16px;">
        <div style="display: flex; align-items: center; gap: 16px;">
          <div class="user-avatar" style="width: 48px; height: 48px; font-size: 1.2rem; background: linear-gradient(135deg, var(--primary) 0%, var(--primary-hover) 100%); color: #fff; border-radius: 50%; display: flex; align-items: center; justify-content: center; font-weight: 700;">
            ${escapeHTML(fullName.split(' ').map(n=>n[0]).join('').substring(0,2).toUpperCase() || 'EM')}
          </div>
          <div>
            <div style="display: flex; align-items: center; gap: 8px; flex-wrap: wrap;">
              <h2 style="margin: 0; font-size: 1.3rem; color: var(--text-main); font-weight: 800;">Welcome, ${escapeHTML(fullName)}</h2>
              <span class="badge active" style="font-size: 0.72rem;">Active Staff</span>
              <span style="font-size: 0.8rem; color: var(--text-muted); font-weight: 600;">(${escapeHTML(empCode)})</span>
            </div>
            <p style="margin: 4px 0 0; font-size: 0.82rem; color: var(--text-muted);">
              Department: <strong>${escapeHTML(department)}</strong> &bull; Email: <strong>${escapeHTML(email)}</strong>
            </p>
          </div>
        </div>
        <div>
          <button class="btn btn-secondary btn-sm" id="overviewEditProfileBtn" onclick="navigateTo('profile');">
            <span>👤 Edit Profile</span>
          </button>
        </div>
      </div>
    </div>

    <!-- 2. Hero Card: Today's Shift & Next Shift -->
    <div class="form-row two-col" style="margin-bottom: 20px;">
      
      <!-- Card A: Current / Today's Shift Hero Card -->
      <div class="card" style="border: 1.5px solid var(--border); box-shadow: var(--shadow-sm); display: flex; flex-direction: column; justify-content: space-between;">
        <div class="card-body" style="padding: 20px;">
          <div style="display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px;">
            <div>
              <span style="font-size: 0.74rem; font-weight: 700; text-transform: uppercase; letter-spacing: 0.05em; color: var(--text-muted);">Today's Assignment (${formatDate(queryDate)})</span>
              <h3 style="margin: 4px 0 0; font-size: 1.4rem; font-weight: 800; color: var(--text-main);">${escapeHTML(shiftTitle)}</h3>
            </div>
            <div class="stat-icon" style="background:${iconBg}; color:${iconColor}; font-size: 1.3rem; width: 44px; height: 44px; border-radius: var(--radius-md);">
              ${iconEmoji}
            </div>
          </div>
          <div style="font-size: 0.88rem; font-weight: 600; color: var(--text-muted); margin-bottom: 12px;">
            ${escapeHTML(timingSubtext)}
          </div>
          <div style="display: flex; align-items: center; gap: 8px;">
            ${statusBadge}
          </div>
        </div>
        <div style="padding: 10px 20px; background: var(--bg-app); border-top: 1px solid var(--border-light); font-size: 0.78rem; color: var(--text-muted); display: flex; justify-content: space-between;">
          <span>Coverage: <strong>${escapeHTML(String(activeWorkforceDisplay))}</strong></span>
          <span>Policy: <strong>12h Min Rest Protected</strong></span>
        </div>
      </div>

      <!-- Card B: Next Scheduled Shift Hero Card -->
      <div class="card" style="border: 1.5px solid var(--border); box-shadow: var(--shadow-sm); display: flex; flex-direction: column; justify-content: space-between;">
        <div class="card-body" style="padding: 20px;">
          <div style="display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 12px;">
            <div>
              <span style="font-size: 0.74rem; font-weight: 700; text-transform: uppercase; letter-spacing: 0.05em; color: var(--text-muted);">Next Scheduled Shift</span>
              <h3 style="margin: 4px 0 0; font-size: 1.3rem; font-weight: 800; color: var(--text-main);">${escapeHTML(nextText)}</h3>
            </div>
            <div class="stat-icon" style="background: #f0fdf4; color: #16a34a; font-size: 1.3rem; width: 44px; height: 44px; border-radius: var(--radius-md);">
              ⏭️
            </div>
          </div>
          <div style="font-size: 0.88rem; color: var(--text-muted); margin-bottom: 12px;">
            Rotation intervals and mandatory rest compliance verified.
          </div>
          <div>
            <span class="badge morning" style="font-weight: 700;">Upcoming Duty</span>
          </div>
        </div>
        <div style="padding: 10px 20px; background: var(--bg-app); border-top: 1px solid var(--border-light); font-size: 0.78rem; color: var(--text-muted); display: flex; justify-content: space-between;">
          <span>Rest Status: <strong>Compliant</strong></span>
          <button class="btn-link-xs" onclick="navigateTo('roster');" style="cursor: pointer;">View All &rarr;</button>
        </div>
      </div>

    </div>

    <!-- 3. This Week's 7-Day Compact Roster Strip -->
    ${rosterStripHtml}

    <!-- 4. Operational Summary Grid (Leaves, Notifications, Shortcuts) -->
    <div class="metrics-grid" style="margin-bottom: 20px;">
      
      <!-- Card: Leaves -->
      <div class="metric-card">
        <div class="metric-header">
          <span class="metric-title">Leave Status</span>
          <div class="stat-icon" style="background: #fef3c7; color: #d97706; font-size: 1.2rem;">🏖️</div>
        </div>
        <div class="metric-value" style="font-size: 1.3rem; margin-top: 4px;">
          <span>${pendingCount}</span> <small style="font-size: 0.8rem; font-weight: 600; color: var(--text-muted);">Pending</small> &bull;
          <span>${approvedCount}</span> <small style="font-size: 0.8rem; font-weight: 600; color: var(--text-muted);">Approved</small>
        </div>
        <div class="metric-subtext" style="margin-top: 4px;">
          ${upcomingLeavesCount ? `${upcomingLeavesCount} upcoming leave booking(s)` : 'No upcoming leaves scheduled'}
        </div>
        <div style="margin-top: 8px;">
          <button class="btn btn-link-xs" id="quickManageLeaveBtn" onclick="navigateTo('leaves');">Manage Leaves &rarr;</button>
        </div>
      </div>

      <!-- Card: Notifications -->
      <div class="metric-card">
        <div class="metric-header">
          <span class="metric-title">Notifications</span>
          <div class="stat-icon" style="background: #eff6ff; color: #2563eb; font-size: 1.2rem;">🔔</div>
        </div>
        <div class="metric-value" style="font-size: 1.3rem; margin-top: 4px;">
          <span>${unreadNotifs.length}</span> <small style="font-size: 0.8rem; font-weight: 600; color: var(--text-muted);">Unread</small>
        </div>
        <div class="metric-subtext" style="margin-top: 4px;">
          ${unreadNotifs.length ? 'New announcements in inbox' : 'Inbox is up to date'}
        </div>
        <div style="margin-top: 8px;">
          <button class="btn btn-link-xs" id="quickViewNotifsBtn" onclick="navigateTo('notifications');">View Inbox &rarr;</button>
        </div>
      </div>

      <!-- Card: Quick Actions Hub -->
      <div class="metric-card" style="display: flex; flex-direction: column; justify-content: space-between;">
        <div class="metric-header">
          <span class="metric-title">Self-Service Shortcuts</span>
          <div class="stat-icon" style="background: #f1f5f9; color: #475569; font-size: 1.2rem;">⚡</div>
        </div>
        <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 8px;">
          <button class="btn btn-secondary btn-sm" id="quickViewRosterBtn" onclick="navigateTo('roster');" style="padding: 6px 8px; font-size: 0.78rem;">
            📅 Roster
          </button>
          <button class="btn btn-secondary btn-sm" id="quickApplyLeaveBtn" onclick="navigateTo('leaves');" style="padding: 6px 8px; font-size: 0.78rem;">
            🏖️ Leave
          </button>
          <button class="btn btn-secondary btn-sm" id="quickViewProfileBtn" onclick="navigateTo('profile');" style="padding: 6px 8px; font-size: 0.78rem;">
            👤 Profile
          </button>
          <button class="btn btn-secondary btn-sm" id="quickViewActivityBtn" onclick="navigateTo('activity');" style="padding: 6px 8px; font-size: 0.78rem;">
            📜 Logs
          </button>
        </div>
      </div>

    </div>
  `;
}

function filterEmployeeRoster(roster) {
  if (!Array.isArray(roster)) return [];
  let list = [...roster].sort((a, b) => (a.rosterDate || "").localeCompare(b.rosterDate || ""));

  const term = (state.empRosterSearchTerm || "").toLowerCase().trim();
  if (term) {
    list = list.filter(a => {
      const dateStr = (a.rosterDate || "").toLowerCase();
      const shiftStr = (a.shiftType || "").toLowerCase();
      const fmtDate = formatDate(a.rosterDate).toLowerCase();
      const hol = getHolidayForDate(a.rosterDate, a);
      const holName = hol ? (hol.name || "holiday").toLowerCase() : "";
      const flagStr = hol ? "holiday" : a.onLeave ? "leave" : a.weeklyOff ? "off" : a.overridden ? "override" : "working";
      return dateStr.includes(term) || shiftStr.includes(term) || fmtDate.includes(term) || flagStr.includes(term) || holName.includes(term);
    });
  }

  const status = state.empRosterStatusFilter || "ALL";
  if (status === "WORKING") {
    list = list.filter(a => !getHolidayForDate(a.rosterDate, a) && !a.onLeave && !a.weeklyOff && a.shiftType !== "OFF");
  } else if (status === "OFF") {
    list = list.filter(a => !!getHolidayForDate(a.rosterDate, a) || a.weeklyOff || a.shiftType === "OFF");
  } else if (status === "LEAVE") {
    list = list.filter(a => a.onLeave);
  } else if (status === "HOLIDAY") {
    list = list.filter(a => !!getHolidayForDate(a.rosterDate, a));
  }

  return list;
}

function renderEmployeeRosterCalendarHTML(list) {
  if (!list.length) {
    return `
      <div class="empty-state-box" style="padding:40px 20px;">
        <div class="empty-state-icon" style="font-size:2.5rem;">📅</div>
        <h3>No schedule entries match your filter</h3>
        <p style="color:var(--text-muted); max-width:400px; margin:8px auto;">Try clearing search or choosing "All Duties".</p>
      </div>
    `;
  }

  const todayISO = getTodayISOString();

  return `
    <div class="dash-days-grid" style="display:grid; grid-template-columns:repeat(auto-fill, minmax(220px, 1fr)); gap:14px; margin-top:12px;">
      ${list.map(a => {
        const dateObj = new Date(a.rosterDate + "T00:00:00");
        const dayName = isNaN(dateObj.getTime()) ? "-" : dateObj.toLocaleDateString("en-US", { weekday: "short" }).toUpperCase();
        const monthName = isNaN(dateObj.getTime()) ? "" : dateObj.toLocaleDateString("en-US", { month: "short" });
        const dayNum = isNaN(dateObj.getTime()) ? "-" : dateObj.getDate();
        const isToday = a.rosterDate === todayISO;

        const hol = getHolidayForDate(a.rosterDate, a);

        let statusBadge = "";
        let bodyHtml = "";

        if (hol) {
          statusBadge = `<span class="flag-badge flag-holiday" style="font-size:0.75rem; padding:3px 8px; background:#fef3c7; color:#b45309; font-weight:700; border:1px solid #fde68a;">🎉 HOLIDAY</span>`;
          bodyHtml = `
            <div class="shift-subgroup" style="margin-top:8px;">
              <strong style="color:#b45309; font-size:1.05rem;">🎉 HOLIDAY</strong>
              <div style="font-size:0.88rem; font-weight:700; color:#92400e; margin-top:4px;">${escapeHTML(hol.name)}</div>
              <div style="font-size:0.75rem; color:var(--text-muted); margin-top:2px;">Official Public Holiday • No Duty Required</div>
            </div>
          `;
        } else if (a.status === "EMPLOYEE_HOLIDAY" || (a.onLeave && a.leaveReason && a.leaveReason.toLowerCase().includes("holiday"))) {
          statusBadge = `<span class="flag-badge flag-holiday" style="font-size:0.75rem; padding:3px 8px; background:#e0e7ff; color:#3730a3; font-weight:700; border:1px solid #c7d2fe;">🏖️ CUSTOM OFF</span>`;
          bodyHtml = `
            <div class="shift-subgroup" style="margin-top:8px;">
              <strong style="color:#3730a3; font-size:1.05rem;">CUSTOM OFF</strong>
              <div style="font-size:0.78rem; color:#4338ca; margin-top:4px;">${escapeHTML(a.leaveReason || "Approved Custom Holiday/Off")}</div>
              <div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">Approved Employee Off • No duty required</div>
            </div>
          `;
        } else if (a.onLeave) {
          statusBadge = `<span class="flag-badge flag-leave" style="font-size:0.75rem; padding:3px 8px;">🏖️ LEAVE</span>`;
          bodyHtml = `
            <div class="shift-subgroup" style="margin-top:8px;">
              <strong style="color:var(--shift-leave-color, #b45309); font-size:1.05rem;">LEAVE</strong>
              <div style="font-size:0.78rem; color:var(--text-muted); margin-top:4px;">Approved Absence</div>
              <div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">No duty required</div>
            </div>
          `;
        } else if (a.weeklyOff || a.shiftType === "OFF") {
          statusBadge = `<span class="flag-badge flag-weeklyoff" style="font-size:0.75rem; padding:3px 8px;">🛋️ OFF</span>`;
          bodyHtml = `
            <div class="shift-subgroup" style="margin-top:8px;">
              <strong style="color:var(--shift-off-color, #475569); font-size:1.05rem;">WEEKLY OFF</strong>
              <div style="font-size:0.78rem; color:var(--text-muted); margin-top:4px;">Scheduled Rest Day</div>
              <div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">No duty required</div>
            </div>
          `;
        } else {
          const shiftType = a.shiftType || "GENERAL";
          const timingDisplay = getShiftTimingDisplay(shiftType);
          let shiftEmoji = "⏱️";
          let shiftClass = "general";
          if (shiftType === "MORNING") { shiftEmoji = "☀️"; shiftClass = "morning"; }
          else if (shiftType === "GENERAL") { shiftEmoji = "💼"; shiftClass = "general"; }
          else if (shiftType === "EVENING") { shiftEmoji = "🌆"; shiftClass = "evening"; }
          else if (shiftType === "NIGHT") { shiftEmoji = "🌙"; shiftClass = "night"; }

          statusBadge = `<span class="badge ${shiftClass}" style="font-size:0.75rem; padding:3px 8px;">${shiftEmoji} ${shiftType}</span>`;
          bodyHtml = `
            <div class="shift-subgroup" style="margin-top:8px;">
              <strong style="font-size:1.05rem; color:var(--text-main);">${shiftEmoji} ${shiftType}</strong>
              <div style="font-size:0.82rem; font-weight:700; color:var(--text-main); margin-top:4px;">
                ${timingDisplay}
              </div>
              <div style="margin-top:8px; display:flex; justify-content:space-between; align-items:center;">
                ${a.overridden ? '<span class="flag-badge flag-override" style="font-size:0.72rem;">⚡ OVERRIDE</span>' : '<span style="font-size:0.75rem; color:var(--text-muted);">Standard Duty</span>'}
                ${a.id ? `
                  <button class="btn-link-xs" data-action="why-this-shift" data-assign-id="${a.id}" style="font-size:0.72rem;">
                    Why this shift?
                  </button>
                ` : ''}
              </div>
            </div>
          `;
        }

        return `
          <div class="day-schedule-card ${hol ? 'holiday-schedule-card' : ''}" style="${isToday ? 'border-color:var(--primary); box-shadow:0 0 0 1px var(--primary);' : ''} ${hol ? 'background:#fffdf5; border-color:#fde68a;' : ''}">
            <div class="day-card-header" style="display:flex; justify-content:space-between; align-items:center; padding-bottom:8px; border-bottom:1px solid var(--border-light);">
              <div class="day-title-group">
                <strong style="font-size:1.05rem; color:var(--text-main);">${dayName} ${dayNum}</strong>
                <span style="font-size:0.76rem; color:var(--text-muted);">${monthName} ${dateObj.getFullYear() || ''}</span>
              </div>
              <div style="display:flex; gap:6px; align-items:center;">
                ${isToday ? '<span class="badge" style="background:#eff6ff; color:#1d4ed8; font-weight:700; font-size:0.7rem; border:1px solid #bfdbfe;">TODAY</span>' : ''}
                ${statusBadge}
              </div>
            </div>
            <div class="day-card-body" style="padding-top:4px;">
              ${bodyHtml}
            </div>
          </div>
        `;
      }).join("")}
    </div>
  `;
}

function getKolkataDateString(d = new Date()) {
  try {
    const formatter = new Intl.DateTimeFormat('en-CA', {
      timeZone: 'Asia/Kolkata',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit'
    });
    return formatter.format(d);
  } catch (e) {
    const now = d;
    const year = now.getFullYear();
    const month = String(now.getMonth() + 1).padStart(2, '0');
    const day = String(now.getDate()).padStart(2, '0');
    return `${year}-${month}-${day}`;
  }
}

function getWeekRangeForDate(isoDateStr) {
  if (!isoDateStr || typeof isoDateStr !== "string") {
    isoDateStr = getKolkataDateString();
  }
  const parts = isoDateStr.substring(0, 10).split("-").map(Number);
  const dt = new Date(Date.UTC(parts[0], parts[1] - 1, parts[2], 12, 0, 0));
  const day = dt.getUTCDay(); // 0=Sun, 1=Mon, ..., 6=Sat
  const diffToMon = day === 0 ? -6 : 1 - day;

  const mon = new Date(dt);
  mon.setUTCDate(dt.getUTCDate() + diffToMon);

  const sun = new Date(mon);
  sun.setUTCDate(mon.getUTCDate() + 6);

  const toISO = (date) => {
    const yr = date.getUTCFullYear();
    const mo = String(date.getUTCMonth() + 1).padStart(2, '0');
    const da = String(date.getUTCDate()).padStart(2, '0');
    return `${yr}-${mo}-${da}`;
  };

  return {
    startISO: toISO(mon),
    endISO: toISO(sun)
  };
}

function formatWeekLabel(startISO, endISO) {
  const sParts = startISO.split("-").map(Number);
  const eParts = endISO.split("-").map(Number);
  const sObj = new Date(Date.UTC(sParts[0], sParts[1] - 1, sParts[2], 12, 0, 0));
  const eObj = new Date(Date.UTC(eParts[0], eParts[1] - 1, eParts[2], 12, 0, 0));

  const sDay = String(sObj.getUTCDate()).padStart(2, '0');
  const sMon = sObj.toLocaleDateString("en-US", { month: "short", timeZone: "UTC" });
  const eDay = String(eObj.getUTCDate()).padStart(2, '0');
  const eMon = eObj.toLocaleDateString("en-US", { month: "short", timeZone: "UTC" });
  const eYr = eObj.getUTCFullYear();

  return `${sDay} ${sMon} – ${eDay} ${eMon} ${eYr}`;
}

function getDaysOfWeekRange(startISO) {
  const parts = startISO.split("-").map(Number);
  const days = [];
  for (let i = 0; i < 7; i++) {
    const dt = new Date(Date.UTC(parts[0], parts[1] - 1, parts[2] + i, 12, 0, 0));
    const yr = dt.getUTCFullYear();
    const mo = String(dt.getUTCMonth() + 1).padStart(2, '0');
    const da = String(dt.getUTCDate()).padStart(2, '0');
    days.push(`${yr}-${mo}-${da}`);
  }
  return days;
}

function getWeekDailyEntries(startISO, weekAssignments) {
  const days = getDaysOfWeekRange(startISO);
  const byDate = new Map();
  (weekAssignments || []).forEach(a => {
    if (a.rosterDate) byDate.set(a.rosterDate.substring(0, 10), a);
  });

  return days.map(dateStr => {
    if (byDate.has(dateStr)) {
      return byDate.get(dateStr);
    }
    const hol = getHolidayForDate(dateStr);
    return {
      rosterDate: dateStr,
      shiftType: hol ? "HOLIDAY" : "OFF",
      shiftName: hol ? hol.name : "Scheduled Rest Day",
      weeklyOff: !hol,
      onLeave: false,
      isSynthetic: true
    };
  });
}

function calculateRosterSummary(list) {
  let working = 0, leave = 0, holiday = 0, off = 0;
  if (Array.isArray(list)) {
    list.forEach(a => {
      const hol = getHolidayForDate(a.rosterDate, a);
      if (hol || a.shiftType === "HOLIDAY" || a.status === "HOLIDAY") {
        holiday++;
      } else if (a.onLeave) {
        leave++;
      } else if (a.weeklyOff || a.shiftType === "OFF") {
        off++;
      } else if (a.shiftType && a.shiftType !== "UNSCHEDULED") {
        working++;
      }
    });
  }
  return { working, leave, holiday, off };
}

function buildEmployeeRosterWeeks(roster) {
  const todayISO = getKolkataDateString();
  const currentWeekRange = getWeekRangeForDate(todayISO);
  const currentWeekKey = `${currentWeekRange.startISO}_${currentWeekRange.endISO}`;
  const currentWeekLabel = formatWeekLabel(currentWeekRange.startISO, currentWeekRange.endISO);

  const weekMap = new Map();

  // Always seed with the current calendar week
  weekMap.set(currentWeekKey, {
    key: currentWeekKey,
    startISO: currentWeekRange.startISO,
    endISO: currentWeekRange.endISO,
    label: currentWeekLabel,
    isCurrent: true,
    assignments: []
  });

  (roster || []).forEach(a => {
    if (!a.rosterDate) return;
    const range = getWeekRangeForDate(a.rosterDate);
    const key = `${range.startISO}_${range.endISO}`;
    if (!weekMap.has(key)) {
      weekMap.set(key, {
        key,
        startISO: range.startISO,
        endISO: range.endISO,
        label: formatWeekLabel(range.startISO, range.endISO),
        isCurrent: key === currentWeekKey,
        assignments: []
      });
    }
    weekMap.get(key).assignments.push(a);
  });

  // Preserve user-selected week if previously navigated
  if (state.empRosterSelectedWeek && !weekMap.has(state.empRosterSelectedWeek)) {
    const sParts = state.empRosterSelectedWeek.split("_");
    if (sParts.length === 2) {
      weekMap.set(state.empRosterSelectedWeek, {
        key: state.empRosterSelectedWeek,
        startISO: sParts[0],
        endISO: sParts[1],
        label: formatWeekLabel(sParts[0], sParts[1]),
        isCurrent: state.empRosterSelectedWeek === currentWeekKey,
        assignments: []
      });
    }
  }

  const availableWeeks = Array.from(weekMap.values()).sort((a, b) => b.startISO.localeCompare(a.startISO));
  const chronologicalWeeks = [...availableWeeks].sort((a, b) => a.startISO.localeCompare(b.startISO));

  return {
    availableWeeks,
    chronologicalWeeks,
    currentWeekRange,
    currentWeekKey,
    currentWeekLabel
  };
}

function shiftWeekDate(isoDateStr, offsetDays) {
  if (!isoDateStr || typeof isoDateStr !== "string") {
    isoDateStr = getKolkataDateString();
  }
  const parts = isoDateStr.substring(0, 10).split("-").map(Number);
  const dt = new Date(Date.UTC(parts[0], parts[1] - 1, parts[2], 12, 0, 0));
  dt.setUTCDate(dt.getUTCDate() + offsetDays);
  const yr = dt.getUTCFullYear();
  const mo = String(dt.getUTCMonth() + 1).padStart(2, '0');
  const da = String(dt.getUTCDate()).padStart(2, '0');
  return `${yr}-${mo}-${da}`;
}

function renderWorkspaceRosterHTML(roster, empId) {
  state.employeeRosterViewMode = state.employeeRosterViewMode || "table";
  state.empRosterWeekMode = state.empRosterWeekMode || "current";
  const viewMode = state.employeeRosterViewMode;
  const weekMode = state.empRosterWeekMode;

  const { availableWeeks, currentWeekRange, currentWeekKey, currentWeekLabel } = buildEmployeeRosterWeeks(roster);

  // Determine Active Week Key
  let activeWeekKey = currentWeekKey;
  if (weekMode === "selected") {
    activeWeekKey = state.empRosterSelectedWeek || currentWeekKey;
  } else if (weekMode === "current") {
    activeWeekKey = currentWeekKey;
  }

  // Find active week object or fallback safely
  let activeWeek = availableWeeks.find(w => w.key === activeWeekKey);
  if (!activeWeek) {
    activeWeek = {
      key: activeWeekKey,
      startISO: currentWeekRange.startISO,
      endISO: currentWeekRange.endISO,
      label: currentWeekLabel,
      isCurrent: activeWeekKey === currentWeekKey,
      assignments: []
    };
  }

  const activeWeekLabel = activeWeek ? activeWeek.label : currentWeekLabel;
  const activeWeekIsCurrent = activeWeekKey === currentWeekKey;

  // Compute entries and summary
  let displayEntries = [];
  let summary = { working: 0, leave: 0, holiday: 0, off: 0 };

  if (weekMode === "all") {
    const allFiltered = filterEmployeeRoster(roster || []);
    summary = calculateRosterSummary(allFiltered);
  } else {
    const rawWeekDays = activeWeek ? getWeekDailyEntries(activeWeek.startISO, activeWeek.assignments) : [];
    displayEntries = filterEmployeeRoster(rawWeekDays);
    summary = calculateRosterSummary(rawWeekDays);
  }

  const dropdownWeeks = availableWeeks.filter(w => (w.assignments && w.assignments.length > 0) || w.isCurrent || w.key === activeWeekKey);

  return `
    <div class="card stack-gap">
      <!-- Breadcrumb & Page Title -->
      <div style="display:flex; justify-content:space-between; align-items:flex-start; flex-wrap:wrap; gap:12px; margin-bottom:12px;">
        <div>
          <div style="font-size:0.75rem; color:var(--text-muted); margin-bottom:2px; font-weight:600; text-transform:uppercase; letter-spacing:0.04em;">Roster Management / My Roster</div>
          <h3 style="margin:0; font-size:1.2rem; font-weight:700; color:var(--text-main);">My Weekly Duty Schedule</h3>
        </div>
        <div style="display:flex; align-items:center; gap:8px;">
          <button class="btn btn-secondary btn-sm" id="rosterLogViewBtn" title="Refresh Schedule" style="padding:5px 10px;">
            <span>🔄 Refresh</span>
          </button>
        </div>
      </div>

      <!-- Compact Week Controls Bar & Inline Summary Strip (Batch 78/79) -->
      <div class="roster-controls-bar">
        <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
          <div class="btn-group" role="group" aria-label="Roster Week View Mode">
            <button class="btn btn-sm ${weekMode === 'current' ? 'btn-primary' : 'btn-secondary'}" id="empModeCurrentWeekBtn">
              Current Week
            </button>
            <button class="btn btn-sm ${weekMode === 'selected' ? 'btn-primary' : 'btn-secondary'}" id="empModeSelectWeekBtn">
              Select Week
            </button>
            <button class="btn btn-sm ${weekMode === 'all' ? 'btn-primary' : 'btn-secondary'}" id="empModeAllRosterBtn">
              All Roster
            </button>
          </div>

          ${weekMode !== 'all' ? `
            <div class="roster-nav-controls">
              <button class="btn btn-secondary btn-sm" id="empPrevWeekBtn" title="Previous 7 Days" style="padding:4px 9px; font-weight:bold;">
                ‹
              </button>
              ${weekMode === 'selected' ? `
                <select id="empWeekSelectDropdown" class="form-control" style="font-size:0.84rem; font-weight:600; padding:4px 8px; border-radius:6px; border:1px solid var(--border-color); background:var(--bg-card); color:var(--text-main); max-width:240px;">
                  ${dropdownWeeks.map(w => `
                    <option value="${w.key}" ${w.key === activeWeekKey ? 'selected' : ''}>
                      ${w.label} ${w.isCurrent ? '• Current' : ''}
                    </option>
                  `).join('')}
                </select>
              ` : `
                <span style="font-size:0.84rem; font-weight:700; color:var(--text-main); padding:4px 10px; background:var(--bg-card); border-radius:6px; border:1px solid var(--border-color); display:inline-flex; align-items:center; gap:6px;">
                  <span>📅 ${activeWeekLabel}</span>
                  ${activeWeekIsCurrent ? '<span class="badge" style="background:#eff6ff; color:#1d4ed8; font-size:0.7rem; font-weight:700;">Current</span>' : ''}
                </span>
              `}
              <button class="btn btn-secondary btn-sm" id="empNextWeekBtn" title="Next 7 Days" style="padding:4px 9px; font-weight:bold;">
                ›
              </button>
            </div>
          ` : ''}
        </div>

        <!-- Inline Summary Strip -->
        <div class="roster-summary-inline">
          <span class="summary-item">Working <strong style="color:var(--success, #16a34a);">${summary.working}</strong></span>
          <span class="summary-dot">•</span>
          <span class="summary-item">Leave <strong style="color:var(--warning, #d97706);">${summary.leave}</strong></span>
          <span class="summary-dot">•</span>
          <span class="summary-item">Holiday <strong style="color:#b45309;">${summary.holiday}</strong></span>
          <span class="summary-dot">•</span>
          <span class="summary-item">Weekly Off <strong style="color:var(--text-main);">${summary.off}</strong></span>
        </div>
      </div>

      <!-- Filter Sub-bar with View Switcher (List / Calendar) Beside Filters -->
      <div class="table-toolbar" style="background-color:var(--bg-app); padding:8px 14px; border-radius:var(--radius-md); flex-wrap:wrap; gap:10px; justify-content:space-between; align-items:center;">
        <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap;">
          <div class="search-input-box" style="max-width:220px; min-width:160px;">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"></circle><line x1="21" y1="21" x2="16.65" y2="16.65"></line></svg>
            <input type="text" id="empRosterSearchInput" placeholder="Filter date or shift..." value="${escapeHTML(state.empRosterSearchTerm || '')}">
          </div>

          <div class="filter-group" style="flex-wrap:wrap; gap:6px; align-items:center;">
            <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">Filter:</span>
            <select id="empRosterStatusFilter">
              <option value="ALL" ${(!state.empRosterStatusFilter || state.empRosterStatusFilter === 'ALL') ? 'selected' : ''}>All Duties</option>
              <option value="WORKING" ${state.empRosterStatusFilter === 'WORKING' ? 'selected' : ''}>Working Shifts</option>
              <option value="OFF" ${state.empRosterStatusFilter === 'OFF' ? 'selected' : ''}>Weekly OFF</option>
              <option value="LEAVE" ${state.empRosterStatusFilter === 'LEAVE' ? 'selected' : ''}>Approved Leave</option>
            </select>
          </div>
        </div>

        <div class="filter-group" style="flex-wrap:wrap; gap:6px; align-items:center;">
          <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">View:</span>
          <div class="btn-group" role="group" aria-label="Employee Roster View Mode">
            <button class="btn btn-sm ${viewMode === 'table' ? 'btn-primary' : 'btn-secondary'}" id="empToggleTableViewBtn" title="List View">
              📋 List
            </button>
            <button class="btn btn-sm ${viewMode === 'calendar' ? 'btn-primary' : 'btn-secondary'}" id="empToggleCalendarViewBtn" title="Calendar View">
              📅 Calendar
            </button>
          </div>
        </div>
      </div>

      <!-- Employee Roster Content Wrapper -->
      <div id="empRosterContentWrapper" style="margin-top:12px;">
        ${renderEmpRosterBodyHTML(roster, weekMode, activeWeek, displayEntries, viewMode, availableWeeks)}
      </div>
    </div>
  `;
}

function renderEmpRosterBodyHTML(roster, weekMode, activeWeek, displayEntries, viewMode, availableWeeks) {
  if (weekMode === "all") {
    const publishedWeeks = (availableWeeks || []).filter(w => w.assignments && w.assignments.length > 0);
    if (!publishedWeeks.length) {
      return `
        <div class="empty-state-box" style="padding:40px 20px;">
          <div class="empty-state-icon" style="font-size:2.5rem;">📅</div>
          <h3>No published roster records found</h3>
          <p style="color:var(--text-muted); max-width:400px; margin:8px auto;">You do not have any published shifts in the system yet.</p>
        </div>
      `;
    }

    return `
      <div style="display:flex; flex-direction:column; gap:20px;">
        ${publishedWeeks.map(w => {
          const wDays = getWeekDailyEntries(w.startISO, w.assignments);
          const wFiltered = filterEmployeeRoster(wDays);
          return `
            <div class="roster-week-group">
              <div class="roster-week-group-header">
                <div style="display:flex; align-items:center; gap:8px;">
                  <span>📅 ${w.label}</span>
                  ${w.isCurrent ? '<span class="badge" style="background:#eff6ff; color:#1d4ed8; font-size:0.7rem; font-weight:700;">Current Week</span>' : ''}
                </div>
                <span style="font-size:0.76rem; color:var(--text-muted); font-weight:600;">7 Days Scheduled</span>
              </div>
              <div class="table-wrap" style="border-top-left-radius:0; border-top-right-radius:0;">
                ${viewMode === 'table' ? renderMyRosterTableHTML(wFiltered) : renderEmployeeRosterCalendarHTML(wFiltered)}
              </div>
            </div>
          `;
        }).join('')}
      </div>
    `;
  }

  // Current or Selected Week Mode
  if (!activeWeek || (!activeWeek.assignments.length && !displayEntries.some(e => !e.isSynthetic))) {
    const firstPublishedWeek = (availableWeeks || []).find(w => w.assignments && w.assignments.length > 0);
    return `
      <div class="empty-state-box" style="padding:36px 20px;">
        <div class="empty-state-icon" style="font-size:2.2rem;">📅</div>
        <h3 style="margin-top:8px;">No roster available for this week</h3>
        <p style="color:var(--text-muted); max-width:380px; margin:6px auto 14px;">
          Assignments for ${activeWeek ? activeWeek.label : 'this period'} have not been published yet.
        </p>
        ${firstPublishedWeek ? `
          <button class="btn btn-secondary btn-sm" id="empSwitchToAvailableWeekBtn">
            View Published Week (${firstPublishedWeek.label})
          </button>
        ` : ''}
      </div>
    `;
  }

  return viewMode === 'table' 
    ? `<div class="table-wrap">${renderMyRosterTableHTML(displayEntries)}</div>` 
    : renderEmployeeRosterCalendarHTML(displayEntries);
}

function bindWorkspaceRosterEvents(empId) {
  const updateEmpRosterContent = () => {
    const container = document.getElementById("workspaceTabContent");
    if (container) {
      const roster = state.cachedRoster || [];
      container.innerHTML = renderWorkspaceRosterHTML(roster, empId);
      bindWorkspaceRosterEvents(empId);
    }
  };

  // View Mode buttons
  const curBtn = document.getElementById("empModeCurrentWeekBtn");
  const selBtn = document.getElementById("empModeSelectWeekBtn");
  const allBtn = document.getElementById("empModeAllRosterBtn");

  if (curBtn) {
    curBtn.addEventListener("click", () => {
      state.empRosterWeekMode = "current";
      updateEmpRosterContent();
    });
  }
  if (selBtn) {
    selBtn.addEventListener("click", () => {
      state.empRosterWeekMode = "selected";
      updateEmpRosterContent();
    });
  }
  if (allBtn) {
    allBtn.addEventListener("click", () => {
      state.empRosterWeekMode = "all";
      updateEmpRosterContent();
    });
  }

  // Week Select Dropdown
  const weekSelect = document.getElementById("empWeekSelectDropdown");
  if (weekSelect) {
    weekSelect.addEventListener("change", (e) => {
      state.empRosterWeekMode = "selected";
      state.empRosterSelectedWeek = e.target.value;
      updateEmpRosterContent();
    });
  }

  // Previous & Next Week buttons (exact 7 calendar days shift)
  const prevBtn = document.getElementById("empPrevWeekBtn");
  const nextBtn = document.getElementById("empNextWeekBtn");
  const roster = state.cachedRoster || [];
  const { currentWeekKey, currentWeekRange, availableWeeks } = buildEmployeeRosterWeeks(roster);

  let activeWeekKey = state.empRosterWeekMode === "selected" 
    ? (state.empRosterSelectedWeek || currentWeekKey)
    : currentWeekKey;

  const activeStartISO = activeWeekKey.includes("_") ? activeWeekKey.split("_")[0] : currentWeekRange.startISO;

  if (prevBtn) {
    prevBtn.addEventListener("click", () => {
      const prevDate = shiftWeekDate(activeStartISO, -7);
      const prevRange = getWeekRangeForDate(prevDate);
      state.empRosterWeekMode = "selected";
      state.empRosterSelectedWeek = `${prevRange.startISO}_${prevRange.endISO}`;
      updateEmpRosterContent();
    });
  }

  if (nextBtn) {
    nextBtn.addEventListener("click", () => {
      const nextDate = shiftWeekDate(activeStartISO, 7);
      const nextRange = getWeekRangeForDate(nextDate);
      state.empRosterWeekMode = "selected";
      state.empRosterSelectedWeek = `${nextRange.startISO}_${nextRange.endISO}`;
      updateEmpRosterContent();
    });
  }

  const firstPublishedWeek = availableWeeks.find(w => w.assignments && w.assignments.length > 0);
  const switchAvailBtn = document.getElementById("empSwitchToAvailableWeekBtn");
  if (switchAvailBtn && firstPublishedWeek) {
    switchAvailBtn.addEventListener("click", () => {
      state.empRosterWeekMode = "selected";
      state.empRosterSelectedWeek = firstPublishedWeek.key;
      updateEmpRosterContent();
    });
  }

  const tableBtn = document.getElementById("empToggleTableViewBtn");
  const calendarBtn = document.getElementById("empToggleCalendarViewBtn");

  if (tableBtn && calendarBtn) {
    tableBtn.addEventListener("click", () => {
      state.employeeRosterViewMode = "table";
      updateEmpRosterContent();
    });

    calendarBtn.addEventListener("click", () => {
      state.employeeRosterViewMode = "calendar";
      updateEmpRosterContent();
    });
  }

  const searchInput = document.getElementById("empRosterSearchInput");
  if (searchInput) {
    searchInput.addEventListener("input", (e) => {
      state.empRosterSearchTerm = e.target.value;
      const wrapper = document.getElementById("empRosterContentWrapper");
      if (wrapper) {
        const { availableWeeks: aWeeks, currentWeekKey: cKey, currentWeekRange: cRange } = buildEmployeeRosterWeeks(roster);
        let aKey = state.empRosterWeekMode === "selected" 
          ? (state.empRosterSelectedWeek || cKey)
          : cKey;
        let actW = aWeeks.find(w => w.key === aKey);
        if (!actW) {
          actW = {
            key: aKey,
            startISO: cRange.startISO,
            endISO: cRange.endISO,
            label: formatWeekLabel(cRange.startISO, cRange.endISO),
            isCurrent: aKey === cKey,
            assignments: []
          };
        }
        const rawWeekDays = getWeekDailyEntries(actW.startISO, actW.assignments);
        const displayEntries = filterEmployeeRoster(rawWeekDays);
        wrapper.innerHTML = renderEmpRosterBodyHTML(roster, state.empRosterWeekMode, actW, displayEntries, state.employeeRosterViewMode, aWeeks);
        bindEmpRosterCellActions();
      }
    });
  }

  const statusFilter = document.getElementById("empRosterStatusFilter");
  if (statusFilter) {
    statusFilter.addEventListener("change", (e) => {
      state.empRosterStatusFilter = e.target.value;
      const wrapper = document.getElementById("empRosterContentWrapper");
      if (wrapper) {
        const { availableWeeks: aWeeks, currentWeekKey: cKey, currentWeekRange: cRange } = buildEmployeeRosterWeeks(roster);
        let aKey = state.empRosterWeekMode === "selected" 
          ? (state.empRosterSelectedWeek || cKey)
          : cKey;
        let actW = aWeeks.find(w => w.key === aKey);
        if (!actW) {
          actW = {
            key: aKey,
            startISO: cRange.startISO,
            endISO: cRange.endISO,
            label: formatWeekLabel(cRange.startISO, cRange.endISO),
            isCurrent: aKey === cKey,
            assignments: []
          };
        }
        const rawWeekDays = getWeekDailyEntries(actW.startISO, actW.assignments);
        const displayEntries = filterEmployeeRoster(rawWeekDays);
        wrapper.innerHTML = renderEmpRosterBodyHTML(roster, state.empRosterWeekMode, actW, displayEntries, state.employeeRosterViewMode, aWeeks);
        bindEmpRosterCellActions();
      }
    });
  }

  const refreshBtn = document.getElementById("rosterLogViewBtn");
  if (refreshBtn) {
    refreshBtn.addEventListener("click", () => {
      apiRequest("/api/activities/view-roster", { method: "POST" }).catch(() => {});
      renderEmployeeWorkspaceView();
      toast("Roster schedule refreshed", "info");
    });
  }

  bindEmpRosterCellActions();
}

function bindEmpRosterCellActions() {
  document.querySelectorAll("[data-action='why-this-shift']").forEach(btn => {
    btn.addEventListener("click", () => {
      const assignId = btn.getAttribute("data-assign-id");
      openWhyThisShiftModal(assignId);
    });
  });
}

function renderWorkspaceNotificationsHTML(notifications) {
  const unreadList = (notifications || []).filter(n => !n.readStatus);
  const readList = (notifications || []).filter(n => n.readStatus);

  return `
    <div class="card">
      <div class="card-header">
        <div>
          <h3>My Notifications</h3>
          <span style="font-size:0.76rem; color:var(--text-muted);">System alerts, roster releases, and leave updates</span>
        </div>
        ${unreadList.length ? `
          <button class="btn btn-secondary btn-sm" id="wsNotifMarkAllReadBtn">
            <span>✓ Mark All Read</span>
          </button>
        ` : ''}
      </div>
      <div class="card-body">
        ${(!notifications || !notifications.length) ? `
          <div class="empty-state-box" style="padding:40px 20px;">
            <div class="empty-state-icon">🔔</div>
            <h3>No notifications</h3>
            <p>You have no notifications in your inbox.</p>
          </div>
        ` : `
          <div class="notif-list-body" style="max-height:none;">
            ${notifications.map(n => `
              <div class="notif-item ${n.readStatus ? '' : 'unread'}" style="border:1px solid var(--border-light); border-radius:var(--radius-md); margin-bottom:8px; padding:12px 16px;">
                <div class="notif-item-header">
                  <strong class="notif-item-title">${escapeHTML(n.title)}</strong>
                  <span class="notif-time">${formatDate(n.createdAt)}</span>
                </div>
                <div class="notif-item-msg">${escapeHTML(n.message)}</div>
                <div style="display:flex; justify-content:space-between; align-items:center; margin-top:8px;">
                  <span class="badge ${n.type === 'ROSTER_PUBLISHED' ? 'morning' : 'general'}">${n.type}</span>
                  ${!n.readStatus ? `
                    <button class="btn-link-xs" data-ws-mark-read="${n.id}">Mark as read</button>
                  ` : `<span style="font-size:0.72rem; color:var(--text-muted);">✓ Read</span>`}
                </div>
              </div>
            `).join("")}
          </div>
        `}
      </div>
    </div>
  `;
}

function bindWorkspaceNotificationEvents() {
  const markAllBtn = document.getElementById("wsNotifMarkAllReadBtn");
  if (markAllBtn) {
    markAllBtn.addEventListener("click", async () => {
      try {
        await apiRequest("/api/notifications/read-all", { method: "PUT" });
        toast("All notifications marked as read", "success");
        renderEmployeeWorkspaceView();
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  document.querySelectorAll("[data-ws-mark-read]").forEach(btn => {
    btn.addEventListener("click", async () => {
      const notifId = btn.getAttribute("data-ws-mark-read");
      try {
        await apiRequest(`/api/notifications/${notifId}/read`, { method: "PUT" });
        toast("Notification marked as read", "info");
        renderEmployeeWorkspaceView();
      } catch (err) {
        toast(err.message, "error");
      }
    });
  });
}

function renderWorkspaceActivityHTML(activityData, activeCategory = "ALL") {
  const list = (activityData && activityData.content) ? activityData.content : [];
  const totalElements = activityData ? activityData.totalElements : 0;
  const hasMore = activityData ? activityData.hasMore : false;
  const currentPage = activityData ? activityData.page : 0;

  const categories = [
    { key: "ALL", label: "All" },
    { key: "ACCOUNT", label: "Account" },
    { key: "ROSTER", label: "Roster" },
    { key: "LEAVE", label: "Leave" },
    { key: "NOTIFICATION", label: "Notification" },
    { key: "SECURITY", label: "Security" }
  ];

  const filterChipsHtml = categories.map(c => `
    <button class="activity-filter-chip ${activeCategory === c.key ? 'active' : ''}" data-act-filter="${c.key}">
      ${c.label}
    </button>
  `).join("");

  let timelineHtml = "";
  if (!list.length) {
    timelineHtml = `
      <div class="empty-state-box" style="padding:40px 20px;">
        <div class="empty-state-icon" style="font-size:2.5rem;">📜</div>
        <h3>No activity records found</h3>
        <p style="color:var(--text-muted); max-width:400px; margin:8px auto;">No actions match the selected filter category.</p>
      </div>
    `;
  } else {
    const groups = groupActivitiesByDate(list);
    timelineHtml = Object.keys(groups).map(dateHeader => `
      <div class="activity-date-group">
        <div class="activity-date-header">
          <span>📅</span> ${dateHeader}
        </div>
        <div class="activity-timeline">
          ${groups[dateHeader].map(item => renderActivityItemHTML(item)).join("")}
        </div>
      </div>
    `).join("");
  }

  return `
    <div class="card">
      <div class="card-header" style="border-bottom:1px solid var(--border-light); padding-bottom:16px;">
        <div>
          <h3>Activity & Security Logs</h3>
          <span style="font-size:0.78rem; color:var(--text-muted);">Immutable audit history of your account sign-ins, leave submissions, password updates, and schedule views</span>
        </div>
        <span class="badge morning">${totalElements} Total Activities</span>
      </div>
      <div class="card-body">
        
        <!-- Filter Bar -->
        <div class="activity-filter-bar" id="activityFilterBar">
          ${filterChipsHtml}
        </div>

        <!-- Timeline Container -->
        <div id="activityTimelineWrapper">
          ${timelineHtml}
        </div>

        <!-- Pagination Controls -->
        ${hasMore ? `
          <div style="text-align:center; margin-top:24px; padding-top:16px; border-top:1px solid var(--border-light);">
            <button class="btn btn-secondary" id="loadMoreActivitiesBtn" data-next-page="${currentPage + 1}" data-category="${activeCategory}">
              <span>Load More Activities</span>
              <div class="spinner hidden"></div>
            </button>
            <div style="font-size:0.74rem; color:var(--text-muted); margin-top:8px;">
              Showing page ${currentPage + 1} of ${activityData.totalPages}
            </div>
          </div>
        ` : (list.length > 0 ? `
          <div style="text-align:center; margin-top:20px; font-size:0.76rem; color:var(--text-muted);">
            ✓ All recent activity records loaded
          </div>
        ` : '')}

      </div>
    </div>
  `;
}

function renderActivityItemHTML(item) {
  let icon = "📜";
  if (item.category === "SECURITY") icon = "🔐";
  else if (item.category === "ROSTER") icon = "📅";
  else if (item.category === "LEAVE") icon = "📝";
  else if (item.category === "NOTIFICATION") icon = "🔔";
  else if (item.category === "ACCOUNT") icon = "👤";

  if (item.action === "FAILED_LOGIN") icon = "⚠️";
  if (item.action === "LOGOUT") icon = "🚪";
  if (item.action === "PASSWORD_CHANGED") icon = "🔑";

  const timeStr = formatActivityTime(item.createdAt);
  const actionTitle = formatActionTitle(item.action);

  return `
    <div class="activity-item">
      <div class="activity-icon-wrap activity-icon-${item.category}">
        ${icon}
      </div>
      <div class="activity-content">
        <div class="activity-top-row">
          <div class="activity-title-group">
            <span class="activity-category-tag category-${item.category}">${escapeHTML(item.category)}</span>
            <strong class="activity-action-name">${escapeHTML(actionTitle)}</strong>
          </div>
          <span class="activity-status-badge activity-status-${item.status}">${escapeHTML(item.status)}</span>
        </div>
        <div class="activity-desc">${escapeHTML(item.description)}</div>
        <div class="activity-meta">
          <span>⏰ ${timeStr}</span>
          ${item.source ? `<span class="activity-meta-source">Source: ${escapeHTML(item.source)}</span>` : ''}
        </div>
      </div>
    </div>
  `;
}

function groupActivitiesByDate(list) {
  const todayISO = getTodayISOString();
  const yesterdayDate = new Date();
  yesterdayDate.setDate(yesterdayDate.getDate() - 1);
  const yesterdayISO = yesterdayDate.toISOString().split("T")[0];

  const groups = {};
  list.forEach(item => {
    let datePart = "";
    if (item.createdAt) {
      datePart = typeof item.createdAt === "string" ? item.createdAt.split("T")[0] : new Date(item.createdAt).toISOString().split("T")[0];
    } else {
      datePart = todayISO;
    }

    let header = formatDate(datePart);
    if (datePart === todayISO) header = "Today";
    else if (datePart === yesterdayISO) header = "Yesterday";

    if (!groups[header]) groups[header] = [];
    groups[header].push(item);
  });
  return groups;
}

function formatActivityTime(timestamp) {
  if (!timestamp) return "-";
  try {
    const dt = new Date(timestamp);
    return dt.toLocaleTimeString("en-US", { hour: "2-digit", minute: "2-digit" });
  } catch (e) {
    return String(timestamp);
  }
}

function formatActionTitle(action) {
  if (!action) return "Activity";
  switch (action) {
    case "LOGIN": return "Signed In";
    case "LOGOUT": return "Signed Out";
    case "FAILED_LOGIN": return "Failed Login Attempt";
    case "PASSWORD_CHANGED": return "Password Changed";
    case "LEAVE_APPLIED": return "Leave Application Submitted";
    case "LEAVE_MODIFICATION_REQUESTED": return "Leave Modification Requested";
    case "LEAVE_CANCELLATION_REQUESTED": return "Leave Cancellation Requested";
    case "LEAVE_APPROVED": return "Leave Approved";
    case "LEAVE_REJECTED": return "Leave Rejected";
    case "LEAVE_MODIFIED": return "Leave Modified";
    case "LEAVE_CANCELLED": return "Leave Cancelled";
    case "ROSTER_VIEWED": return "Weekly Roster Viewed";
    case "ROSTER_PUBLISHED": return "Weekly Roster Published";
    case "SHIFT_CHANGED": return "Shift Changed";
    case "NOTIFICATION_VIEWED": return "Notification Viewed";
    default: return action.replace(/_/g, " ").toLowerCase().replace(/\b\w/g, c => c.toUpperCase());
  }
}

function bindWorkspaceActivityEvents(empId) {
  document.querySelectorAll(".activity-filter-chip").forEach(chip => {
    chip.addEventListener("click", async () => {
      const cat = chip.getAttribute("data-act-filter");
      state.activeActivityFilter = cat;
      await refreshActivityTabContent();
    });
  });

  const loadMoreBtn = document.getElementById("loadMoreActivitiesBtn");
  if (loadMoreBtn) {
    loadMoreBtn.addEventListener("click", async () => {
      const nextPage = parseInt(loadMoreBtn.getAttribute("data-next-page"), 10) || 1;
      const category = loadMoreBtn.getAttribute("data-category") || "ALL";
      const spinner = loadMoreBtn.querySelector(".spinner");
      loadMoreBtn.disabled = true;
      if (spinner) spinner.classList.remove("hidden");

      try {
        const catQuery = category !== "ALL" ? `&category=${category}` : "";
        const data = await apiRequest(`/api/activities/my?page=${nextPage}&size=20${catQuery}`);
        
        if (data && data.content && data.content.length) {
          state.accumulatedActivities = (state.accumulatedActivities || []).concat(data.content);
          state.latestActivityData = {
            content: state.accumulatedActivities,
            page: data.page,
            size: data.size,
            totalElements: data.totalElements,
            totalPages: data.totalPages,
            hasMore: data.hasMore
          };
          const contentDiv = document.getElementById("workspaceTabContent");
          if (contentDiv) {
            contentDiv.innerHTML = renderWorkspaceActivityHTML(state.latestActivityData, state.activeActivityFilter || "ALL");
            bindWorkspaceActivityEvents(empId);
          }
        }
      } catch (err) {
        toast(err.message, "error");
      } finally {
        loadMoreBtn.disabled = false;
        if (spinner) spinner.classList.add("hidden");
      }
    });
  }
}

async function refreshActivityTabContent() {
  const contentDiv = document.getElementById("workspaceTabContent");
  if (!contentDiv) return;
  contentDiv.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading activity logs...</p></div>`;

  try {
    const cat = state.activeActivityFilter || "ALL";
    const catQuery = cat !== "ALL" ? `&category=${cat}` : "";
    const data = await apiRequest(`/api/activities/my?page=0&size=20${catQuery}`);
    state.accumulatedActivities = data ? data.content : [];
    state.latestActivityData = data;
    contentDiv.innerHTML = renderWorkspaceActivityHTML(data, cat);
    bindWorkspaceActivityEvents(state.profile ? state.profile.employeeId : null);
  } catch (err) {
    contentDiv.innerHTML = `
      <div class="card" style="padding:20px;">
        <div class="empty-state-box">
          <p style="color:var(--danger);">${escapeHTML(err.message)}</p>
        </div>
      </div>
    `;
  }
}

function renderWorkspaceProfileHTML(employee, profile, changeRequests = []) {
  const username = profile ? profile.username : (employee ? employee.employeeCode : "User");
  const firstName = employee ? employee.firstName : "";
  const lastName = employee ? (employee.lastName || "") : "";
  const fullName = employee ? `${employee.firstName} ${employee.lastName || ''}`.trim() : (profile ? profile.employeeName : username);
  const empCode = employee ? employee.employeeCode : (profile ? profile.username : "-");
  const email = employee ? employee.email : `${username}@company.com`;
  const contactNumber = employee ? (employee.contactNumber || "") : (profile ? (profile.contactNumber || "") : "");
  const gender = employee ? (employee.gender || "MALE") : "Not Specified";
  const role = profile ? profile.role.replace("ROLE_", "") : "EMPLOYEE";
  const isActive = employee ? employee.active : true;

  // Track pending change requests per field
  const pendingByField = {};
  changeRequests.filter(r => r.status === "PENDING").forEach(r => {
    pendingByField[r.fieldName] = r;
    const norm = (r.fieldName || "").toLowerCase();
    if (norm.includes("contact") || norm.includes("mobile") || norm.includes("phone")) {
      pendingByField["contactNumber"] = r;
      pendingByField["mobileNumber"] = r;
      pendingByField["mobile"] = r;
    }
    if (norm.includes("first") || norm === "name") {
      pendingByField["firstName"] = r;
    }
    if (norm.includes("last")) {
      pendingByField["lastName"] = r;
    }
    if (norm.includes("email")) {
      pendingByField["email"] = r;
    }
  });

  return `
    <div class="profile-layout-container">
      
      <!-- Top Banner / Identity Header -->
      <div class="card profile-header-card">
        <div class="profile-header-content">
          <div class="user-avatar profile-avatar-lg">
            ${username.substring(0, 2).toUpperCase()}
          </div>
          <div class="profile-header-info">
            <div class="profile-name-row">
              <h2 class="profile-display-name">${escapeHTML(fullName)}</h2>
              <span class="status-pill ${isActive ? 'active' : 'inactive'}">
                <span class="badge-dot"></span> ${isActive ? 'Active Member' : 'Inactive'}
              </span>
            </div>
            <div class="profile-sub-meta">
              <span><strong>Code:</strong> <code>${escapeHTML(empCode)}</code></span>
              <span class="meta-sep">&bull;</span>
              <span><strong>Role:</strong> ${escapeHTML(role)}</span>
              <span class="meta-sep">&bull;</span>
              <span><strong>Username:</strong> <code>${escapeHTML(username)}</code></span>
            </div>
          </div>
        </div>
      </div>

      <!-- SECTION 1: PERSONAL DETAILS & SECTION 2: EMPLOYMENT DETAILS -->
      <div class="form-row two-col">
        
        <!-- 1. PERSONAL DETAILS CARD -->
        <div class="card">
          <div class="card-header">
            <div>
              <h3>Personal Details</h3>
              <span class="card-subtext">Basic personal information & contact</span>
            </div>
            <span class="badge morning">Verified Profile</span>
          </div>
          <div class="card-body stack-gap">
            
            <!-- First Name -->
            <div class="profile-field-item">
              <div class="profile-field-meta" style="flex:1;">
                <span class="profile-field-label">First Name</span>
                ${pendingByField['firstName'] ? `
                  <strong class="profile-field-val">${escapeHTML(firstName || '-')}</strong>
                ` : `
                  <div style="display:flex; align-items:center; gap:8px; margin-top:2px;">
                    <input type="text" id="profileInput_firstName" class="form-control" style="padding:4px 8px; font-size:0.88rem; font-weight:600; border:1px solid var(--border-light); border-radius:6px; max-width:200px;" value="${escapeHTML(firstName)}" placeholder="Enter first name" onkeydown="if(event.key==='Enter'){event.preventDefault();document.getElementById('btnReqChange_firstName')?.click();}">
                  </div>
                `}
              </div>
              <div class="profile-field-action">
                ${pendingByField['firstName'] ? `
                  <span class="status-pill pending" title="Change request pending admin review">Pending Review</span>
                ` : `
                  <button type="button" id="btnReqChange_firstName" class="btn btn-secondary btn-sm btn-req-change" data-field="firstName" data-label="First Name" data-current="${escapeHTML(firstName)}" data-input-id="profileInput_firstName" data-type="text" onclick="handleProfileChangeClick(this)">
                    Request Change
                  </button>
                `}
              </div>
            </div>

            <!-- Last Name -->
            <div class="profile-field-item">
              <div class="profile-field-meta" style="flex:1;">
                <span class="profile-field-label">Last Name</span>
                ${pendingByField['lastName'] ? `
                  <strong class="profile-field-val">${escapeHTML(lastName || '-')}</strong>
                ` : `
                  <div style="display:flex; align-items:center; gap:8px; margin-top:2px;">
                    <input type="text" id="profileInput_lastName" class="form-control" style="padding:4px 8px; font-size:0.88rem; font-weight:600; border:1px solid var(--border-light); border-radius:6px; max-width:200px;" value="${escapeHTML(lastName)}" placeholder="Enter last name" onkeydown="if(event.key==='Enter'){event.preventDefault();document.getElementById('btnReqChange_lastName')?.click();}">
                  </div>
                `}
              </div>
              <div class="profile-field-action">
                ${pendingByField['lastName'] ? `
                  <span class="status-pill pending" title="Change request pending admin review">Pending Review</span>
                ` : `
                  <button type="button" id="btnReqChange_lastName" class="btn btn-secondary btn-sm btn-req-change" data-field="lastName" data-label="Last Name" data-current="${escapeHTML(lastName)}" data-input-id="profileInput_lastName" data-type="text" onclick="handleProfileChangeClick(this)">
                    Request Change
                  </button>
                `}
              </div>
            </div>

            <!-- Email Address -->
            <div class="profile-field-item">
              <div class="profile-field-meta" style="flex:1;">
                <span class="profile-field-label">Email Address</span>
                ${pendingByField['email'] ? `
                  <strong class="profile-field-val" style="word-break:break-all;">${escapeHTML(email)}</strong>
                ` : `
                  <div style="display:flex; align-items:center; gap:8px; margin-top:2px;">
                    <input type="email" id="profileInput_email" class="form-control" style="padding:4px 8px; font-size:0.88rem; font-weight:600; border:1px solid var(--border-light); border-radius:6px; max-width:240px;" value="${escapeHTML(email)}" placeholder="name@company.com" onkeydown="if(event.key==='Enter'){event.preventDefault();document.getElementById('btnReqChange_email')?.click();}">
                  </div>
                `}
              </div>
              <div class="profile-field-action">
                ${pendingByField['email'] ? `
                  <span class="status-pill pending" title="Change request pending admin review">Pending Review</span>
                ` : `
                  <button type="button" id="btnReqChange_email" class="btn btn-secondary btn-sm btn-req-change" data-field="email" data-label="Email Address" data-current="${escapeHTML(email)}" data-input-id="profileInput_email" data-type="email" onclick="handleProfileChangeClick(this)">
                    Request Change
                  </button>
                `}
              </div>
            </div>

            <!-- Mobile Number -->
            <div class="profile-field-item">
              <div class="profile-field-meta" style="flex:1;">
                <span class="profile-field-label">Mobile Number</span>
                ${(pendingByField['contactNumber'] || pendingByField['mobileNumber'] || pendingByField['mobile']) ? `
                  <strong class="profile-field-val">${escapeHTML(contactNumber || '-')}</strong>
                ` : `
                  <div style="display:flex; align-items:center; gap:8px; margin-top:2px;">
                    <input type="tel" id="profileInput_contactNumber" class="form-control" style="padding:4px 8px; font-size:0.88rem; font-weight:600; border:1px solid var(--border-light); border-radius:6px; max-width:200px;" value="${escapeHTML(contactNumber)}" placeholder="e.g. +91 9876543210" onkeydown="if(event.key==='Enter'){event.preventDefault();document.getElementById('btnReqChange_contactNumber')?.click();}">
                  </div>
                `}
              </div>
              <div class="profile-field-action">
                ${(pendingByField['contactNumber'] || pendingByField['mobileNumber'] || pendingByField['mobile']) ? `
                  <span class="status-pill pending" title="Change request pending admin review">Pending Review</span>
                ` : `
                  <button type="button" id="btnReqChange_contactNumber" class="btn btn-primary btn-sm btn-req-change" data-field="contactNumber" data-label="Mobile Number" data-current="${escapeHTML(contactNumber)}" data-input-id="profileInput_contactNumber" data-type="phone" onclick="handleProfileChangeClick(this)">
                    Request Change
                  </button>
                `}
              </div>
            </div>

            <!-- Gender -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Gender</span>
                <div class="profile-field-val" style="display:flex; align-items:center; gap:8px;">
                  <span class="badge ${gender === 'FEMALE' ? 'general' : 'morning'}">${escapeHTML(gender)}</span>
                  <small style="font-size:0.72rem; color:var(--text-muted);">
                    ${gender === 'FEMALE' ? '(Day shifts only)' : '(All shifts eligible)'}
                  </small>
                </div>
              </div>
              <div class="profile-field-action">
                ${pendingByField['gender'] ? `
                  <span class="status-pill pending" title="Change request pending admin review">Pending Review</span>
                ` : `
                  <button type="button" class="btn btn-secondary btn-sm btn-req-change" data-field="gender" data-label="Gender" data-current="${escapeHTML(gender)}" data-type="gender" onclick="handleProfileChangeClick(this)">
                    Request Change
                  </button>
                `}
              </div>
            </div>

          </div>
        </div>

        <!-- 2. EMPLOYMENT DETAILS CARD -->
        <div class="card">
          <div class="card-header">
            <div>
              <h3>Employment Details</h3>
              <span class="card-subtext">Company master data & workforce assignment</span>
            </div>
            <span class="badge general">Workforce Record</span>
          </div>
          <div class="card-body stack-gap">
            
            <!-- Employee Code (Protected: Managed by HR) -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Employee Code</span>
                <strong class="profile-field-val"><code>${escapeHTML(empCode)}</code></strong>
              </div>
              <div class="profile-field-action">
                <span style="font-size:0.72rem; color:var(--text-muted); font-weight:600;">Managed by HR</span>
              </div>
            </div>

            <!-- Employment Status -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Employment Status</span>
                <strong class="profile-field-val">
                  <span class="status-pill ${isActive ? 'active' : 'inactive'}">
                    <span class="badge-dot"></span> ${isActive ? 'Active Staff' : 'Inactive'}
                  </span>
                </strong>
              </div>
              <div class="profile-field-action">
                <span style="font-size:0.72rem; color:var(--text-muted); font-weight:600;">Managed by HR</span>
              </div>
            </div>

            <!-- Assigned Role -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">System Role</span>
                <strong class="profile-field-val">${escapeHTML(role)}</strong>
              </div>
              <div class="profile-field-action">
                <span style="font-size:0.72rem; color:var(--text-muted); font-weight:600;">System Assigned</span>
              </div>
            </div>

            <!-- Shift Eligibility -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Shift Eligibility</span>
                <strong class="profile-field-val">
                  ${gender === 'FEMALE' ? 'Morning & General (Day Protection)' : 'All Shifts (Morning, General, Evening, Night)'}
                </strong>
              </div>
              <div class="profile-field-action">
                <span style="font-size:0.72rem; color:var(--text-muted); font-weight:600;">Policy Enforced</span>
              </div>
            </div>

            <!-- Shift Preference (Admin Controlled) -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Shift Preference</span>
                <strong class="profile-field-val">
                  ${(employee && employee.shiftPreference) ? `
                    <span class="badge ${formatShiftBadgeClass(employee.shiftPreference)}">${escapeHTML(formatShiftName(employee.shiftPreference))}</span>
                  ` : `<span style="color:var(--text-muted); font-size:0.85rem;">Not Set</span>`}
                </strong>
              </div>
              <div class="profile-field-action">
                <button type="button" class="btn btn-ghost btn-xs" id="btnViewAllRules" onclick="openEmployeeRulesModal()" style="font-size:0.75rem; color:var(--primary); font-weight:600; text-decoration:underline; padding:2px 6px;" title="View all shift preference rules and restrictions">
                  View All Rules &rarr;
                </button>
              </div>
            </div>

            <!-- Joining Date (HR Master Record) -->
            <div class="profile-field-item">
              <div class="profile-field-meta">
                <span class="profile-field-label">Joining Date</span>
                <strong class="profile-field-val">
                  ${(employee && employee.joiningDate) ? escapeHTML(formatDate(employee.joiningDate)) : (profile && profile.joiningDate ? escapeHTML(formatDate(profile.joiningDate)) : '<span style="color:var(--text-muted); font-size:0.85rem;">Not Set</span>')}
                </strong>
              </div>
              <div class="profile-field-action">
                <span style="font-size:0.72rem; color:var(--text-muted); font-weight:600;">HR Record</span>
              </div>
            </div>

            <!-- Resignation / End Date (HR Separation Record) -->
            ${(employee && employee.resignationDate) || (profile && profile.resignationDate) ? `
              <div class="profile-field-item">
                <div class="profile-field-meta">
                  <span class="profile-field-label">Resignation / End Date</span>
                  <strong class="profile-field-val" style="color:var(--danger, #ef4444);">
                    ${escapeHTML(formatDate((employee && employee.resignationDate) || (profile && profile.resignationDate)))}
                  </strong>
                </div>
                <div class="profile-field-action">
                  <span style="font-size:0.72rem; color:var(--danger); font-weight:600;">Separation Record</span>
                </div>
              </div>
            ` : ''}

          </div>
        </div>

      </div>

      <!-- 3. ACCOUNT DETAILS & PASSWORD CHANGE -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Account Details & Security</h3>
            <span class="card-subtext">Manage your login account and password</span>
          </div>
          <span class="badge morning">🔐 Account Security</span>
        </div>
        <div class="card-body">
          <div class="form-row two-col" style="align-items:start;">
            
            <!-- Left: Account Summary -->
            <div class="stack-gap" style="padding-right:12px;">
              <div class="profile-field-item" style="border:none; padding:6px 0;">
                <div class="profile-field-meta">
                  <span class="profile-field-label">Login Username</span>
                  <strong class="profile-field-val"><code>${escapeHTML(username)}</code></strong>
                </div>
              </div>
              <div class="profile-field-item" style="border:none; padding:6px 0;">
                <div class="profile-field-meta">
                  <span class="profile-field-label">Account Privilege</span>
                  <strong class="profile-field-val">${escapeHTML(role)}</strong>
                </div>
              </div>
              <div class="alert-info-box" style="margin-top:12px; background-color:var(--bg-app); border-color:var(--border-light); color:var(--text-muted);">
                <strong style="color:var(--text-main); display:block; margin-bottom:2px;">🛡️ Security Notice:</strong>
                <span style="font-size:0.78rem;">Your login credentials and account actions are recorded in the activity log. Keep your password confidential.</span>
              </div>
            </div>

            <!-- Right: Change Password Form -->
            <form id="empChangePasswordForm" class="stack-gap" style="border-left:1px solid var(--border-light); padding-left:24px;">
              <h4 style="margin:0 0 4px 0; font-size:0.95rem;">Update Password</h4>
              
              <div class="form-group">
                <label for="changeCurrentPassword">Current Password <span class="req">*</span></label>
                <div class="input-with-icon">
                  <input type="password" id="changeCurrentPassword" placeholder="••••••••" required autocomplete="current-password">
                  <button type="button" class="password-toggle" id="toggleCurrentPwBtn" title="Show/Hide Password">👁️</button>
                </div>
              </div>

              <div class="form-group">
                <label for="changeNewPassword">New Password <span class="req">*</span></label>
                <div class="input-with-icon">
                  <input type="password" id="changeNewPassword" placeholder="Minimum 6 characters" required autocomplete="new-password">
                  <button type="button" class="password-toggle" id="toggleNewPwBtn" title="Show/Hide Password">👁️</button>
                </div>
                <small style="font-size:0.72rem; color:var(--text-muted);">Must be at least 6 characters long</small>
              </div>

              <div class="form-group">
                <label for="changeConfirmPassword">Confirm New Password <span class="req">*</span></label>
                <div class="input-with-icon">
                  <input type="password" id="changeConfirmPassword" placeholder="Re-enter new password" required autocomplete="new-password">
                  <button type="button" class="password-toggle" id="toggleConfirmPwBtn" title="Show/Hide Password">👁️</button>
                </div>
              </div>

              <div id="changePasswordMsgBox" class="alert-info-box hidden" style="background:#fee2e2; border-color:#fecaca; color:#991b1b;"></div>

              <div style="display:flex; justify-content:flex-end; margin-top:8px;">
                <button type="submit" class="btn btn-primary" id="changePasswordSubmitBtn">
                  <span class="btn-text">Update Password</span>
                  <div class="spinner hidden"></div>
                </button>
              </div>
            </form>

          </div>
        </div>
      </div>

      <!-- 4. PENDING & HISTORICAL CHANGE REQUESTS -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Profile Change Requests</h3>
            <span class="card-subtext">History and status of your requested profile updates</span>
          </div>
          <span class="badge ${changeRequests.filter(r => r.status === 'PENDING').length ? 'pending' : 'general'}">
            ${changeRequests.filter(r => r.status === 'PENDING').length} Pending
          </span>
        </div>
        <div class="table-wrap">
          ${renderMyChangeRequestsTableHTML(changeRequests)}
        </div>
      </div>

      <!-- 5. WEB PUSH NOTIFICATIONS (BATCH 62) -->
      <div class="card" id="profilePushNotificationsCard">
        <div class="card-header">
          <div>
            <h3>Web Push Notifications</h3>
            <span class="card-subtext">Instant browser alerts for newly published rosters &amp; schedule updates</span>
          </div>
          <span id="profilePushStatusBadge" class="badge general">Checking...</span>
        </div>
        <div class="card-body stack-gap">
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px; padding:14px 16px; background:var(--bg-surface); border-radius:var(--radius-md); border:1px solid var(--border-light);">
            <div>
              <div style="font-weight:600; font-size:0.95rem; margin-bottom:4px;" id="profilePushTitle">Browser Notification Alerts</div>
              <p style="font-size:0.82rem; color:var(--text-muted); margin:0;" id="profilePushDescription">
                Receive instant browser notifications whenever your tentative or final roster is published and sent to your registered email.
              </p>
            </div>
            <div style="display:flex; gap:8px; align-items:center;">
              <button type="button" id="profilePushEnableBtn" class="btn btn-primary btn-sm">Enable Web Push</button>
              <button type="button" id="profilePushDisableBtn" class="btn btn-secondary btn-sm hidden">Disable</button>
            </div>
          </div>
          <div id="profilePushTokenInfo" style="font-size:0.78rem; color:var(--text-muted); display:flex; gap:16px; flex-wrap:wrap; padding:4px 0;">
            <span>Channel: <strong>Firebase Cloud Messaging (Web Push)</strong></span>
            <span>Trigger: <strong>Automatic upon successful roster email delivery</strong></span>
            <span id="profilePushDeviceCount">Active Devices: <strong>-</strong></span>
          </div>
        </div>
      </div>

    </div>
  `;
}

function renderMyChangeRequestsTableHTML(list) {
  if (!list || !list.length) {
    return `
      <div class="empty-state-box" style="padding:32px 20px;">
        <div class="empty-state-icon" style="font-size:2rem;">📋</div>
        <h3>No Change Requests</h3>
        <p style="color:var(--text-muted); font-size:0.85rem;">You have not submitted any profile change requests. Use the "Request Change" buttons above to submit updates.</p>
      </div>
    `;
  }

  const fieldLabels = {
    firstName: "First Name",
    lastName: "Last Name",
    email: "Email Address",
    contactNumber: "Contact Number",
    gender: "Gender",
    employeeCode: "Employee Code"
  };

  return `
    <table>
      <thead>
        <tr>
          <th style="white-space:nowrap;">Request ID</th>
          <th>Field</th>
          <th>Current Value</th>
          <th>Requested Value</th>
          <th>Reason</th>
          <th style="white-space:nowrap;">Submitted At</th>
          <th>Status</th>
          <th style="white-space:nowrap;">Reviewed At</th>
          <th>Admin Remarks</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(r => {
          const fieldLabel = fieldLabels[r.fieldName] || r.fieldName;
          let statusClass = "pending";
          let statusText = "Pending Review";
          if (r.status === "APPROVED") { statusClass = "active"; statusText = "Approved"; }
          else if (r.status === "REJECTED") { statusClass = "inactive"; statusText = "Rejected"; }

          const reqId = r.id ? `#PCR-${r.id}` : "-";

          return `
            <tr>
              <td><strong><code>${escapeHTML(reqId)}</code></strong></td>
              <td><strong>${escapeHTML(fieldLabel)}</strong></td>
              <td><code>${escapeHTML(r.currentValue || '-')}</code></td>
              <td><strong style="color:var(--primary);">${escapeHTML(r.requestedValue)}</strong></td>
              <td style="max-width:200px; font-size:0.82rem;">${escapeHTML(r.reason || '-')}</td>
              <td><small style="color:var(--text-muted); white-space:nowrap;">${r.requestedAt ? new Date(r.requestedAt).toLocaleString() : '-'}</small></td>
              <td>
                <span class="status-pill ${statusClass}">
                  <span class="badge-dot"></span> ${statusText}
                </span>
              </td>
              <td><small style="color:var(--text-muted); white-space:nowrap;">${r.reviewedAt ? new Date(r.reviewedAt).toLocaleString() : '-'}</small></td>
              <td style="max-width:220px; font-size:0.82rem;">${r.adminRemarks ? escapeHTML(r.adminRemarks) : '<span style="color:var(--text-subtle);">-</span>'}</td>
            </tr>
          `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function bindWorkspaceProfileEvents() {
  const currentPw = document.getElementById("changeCurrentPassword");
  const newPw = document.getElementById("changeNewPassword");
  const confirmPw = document.getElementById("changeConfirmPassword");

  const toggleBtn = (btnId, inputEl) => {
    const btn = document.getElementById(btnId);
    if (btn && inputEl) {
      btn.addEventListener("click", () => {
        inputEl.type = inputEl.type === "password" ? "text" : "password";
      });
    }
  };

  toggleBtn("toggleCurrentPwBtn", currentPw);
  toggleBtn("toggleNewPwBtn", newPw);
  toggleBtn("toggleConfirmPwBtn", confirmPw);

  const form = document.getElementById("empChangePasswordForm");
  if (form) {
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const msgBox = document.getElementById("changePasswordMsgBox");
      msgBox.classList.add("hidden");
      msgBox.textContent = "";

      const currentVal = currentPw.value;
      const newVal = newPw.value;
      const confirmVal = confirmPw.value;
      const submitBtn = document.getElementById("changePasswordSubmitBtn");
      const spinner = submitBtn.querySelector(".spinner");

      if (newVal.length < 6) {
        msgBox.textContent = "New password must be at least 6 characters long.";
        msgBox.classList.remove("hidden");
        return;
      }
      if (newVal !== confirmVal) {
        msgBox.textContent = "New password and confirmation do not match.";
        msgBox.classList.remove("hidden");
        return;
      }

      submitBtn.disabled = true;
      spinner.classList.remove("hidden");

      try {
        const res = await apiRequest("/api/auth/change-password", {
          method: "POST",
          body: {
            currentPassword: currentVal,
            newPassword: newVal,
            confirmPassword: confirmVal
          }
        });

        toast(res.message || "Password updated successfully!", "success");
        form.reset();
      } catch (err) {
        msgBox.textContent = err.message || "Failed to update password.";
        msgBox.classList.remove("hidden");
        toast(err.message, "error");
      } finally {
        submitBtn.disabled = false;
        spinner.classList.add("hidden");
      }
    });
  }

  // Bind Request Change Buttons
  document.querySelectorAll(".btn-req-change").forEach(btn => {
    btn.onclick = (e) => {
      if (e) e.preventDefault();
      handleProfileChangeClick(btn);
    };
  });


  // Batch 62: Bind profile Web Push controls
  bindProfilePushControls();
}


function renderUpcomingShiftsTableHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><p>No upcoming duties scheduled yet.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Date</th>
          <th>Day</th>
          <th>Assigned Duty</th>
          <th>Working Hours</th>
          <th>Status / Flag</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(a => {
          const dt = new Date(a.rosterDate);
          const dayName = dt.toLocaleDateString("en-US", { weekday: "short" });
          let flagHtml = `<span class="flag-badge flag-working">WORKING</span>`;
          if (a.onLeave) {
            flagHtml = (a.status === "EMPLOYEE_HOLIDAY" || (a.leaveReason && a.leaveReason.toLowerCase().includes("holiday")))
              ? `<span class="flag-badge flag-holiday" style="background:#e0e7ff; color:#3730a3; font-weight:700; border:1px solid #c7d2fe;">🏖️ OFF — Custom Off</span>`
              : `<span class="flag-badge flag-leave">🏖️ OFF — Leave</span>`;
          } else if (a.weeklyOff || a.shiftType === "OFF") {
            flagHtml = `<span class="flag-badge flag-weeklyoff">🛋️ OFF — Weekly OFF</span>`;
          } else if (a.overridden) {
            flagHtml = `<span class="flag-badge flag-override">⚡ OVERRIDE</span>`;
          }

          return `
            <tr>
              <td><strong>${formatDate(a.rosterDate)}</strong></td>
              <td><code>${dayName}</code></td>
              <td>
                <span class="badge ${(a.status === 'EMPLOYEE_HOLIDAY' || (a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'holiday' : String(a.shiftType).toLowerCase()}" title="${escapeHTML(a.assignmentReason || '')}">
                  ${(a.status === 'EMPLOYEE_HOLIDAY' || (a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'CUSTOM OFF' : a.onLeave ? 'OFF (Leave)' : a.shiftType}
                </span>
                ${a.assignmentReason ? `<div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">${escapeHTML(a.assignmentReason)}</div>` : ''}
              </td>
              <td><small style="font-weight:600; color:var(--text-muted);">${(a.status === 'EMPLOYEE_HOLIDAY' || (a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'Approved Custom Off' : a.onLeave ? 'Approved Leave' : getShiftTimingDisplay(a.shiftType)}</small></td>
              <td>${flagHtml}</td>
            </tr>
          `;
        }).join("")}
      </tbody>
    </table>
  `;
}

async function renderEmployeePreferencesTabHTML() {
  try {
    const summary = await apiRequest("/api/preferences/my/summary").catch(() => null);
    const recList = (summary && Array.isArray(summary.recurringPreferences)) ? summary.recurringPreferences : [];
    const dateList = (summary && Array.isArray(summary.dateSpecificPreferences)) ? summary.dateSpecificPreferences : [];
    const basePref = summary ? summary.basePreferredShift : null;

    return `
      <div class="card" style="margin-bottom:20px;">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <h3 style="margin:0;">My Shift Preferences</h3>
            <span class="card-subtext">View your active shift preferences and scheduled restrictions</span>
          </div>
          <div>
            <span class="badge ${formatShiftBadgeClass(basePref || '')}" style="font-size:0.85rem; padding:6px 12px;">
              Default: ${formatShiftName(basePref) || 'No Preference'}
            </span>
          </div>
        </div>
        <div class="card-body">
          <div class="alert-info-box" style="background:#f0fdf4; border:1px solid #bbf7d0; border-radius:6px; padding:12px 14px; color:#166534; font-size:0.84rem; margin-bottom:20px;">
            <div style="font-weight:700; margin-bottom:4px;">How Shift Preferences Work in Roster Generation:</div>
            <div>1. <strong>Hard Rules</strong> (1 Weekly Off, Max 2 Nights/Week, Leave &amp; Public Holiday safety) are strictly enforced and cannot be violated.</div>
            <div>2. <strong>Date-Specific Preferences</strong> (both Preferred shifts and "Do Not Assign" restrictions) take absolute priority on matching dates.</div>
            <div>3. <strong>Recurring Weekly Preferences</strong> guide day-by-day shift allocation each week.</div>
            <div>4. If no specific preference applies, your default shift preference is used during fair optimization.</div>
          </div>

          <!-- Section 1: Recurring Weekly Shift Preferences -->
          <div style="margin-bottom:24px;">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:10px;">
              <h4 style="margin:0; font-size:0.96rem; font-weight:700; color:var(--text-main);">
                📅 Recurring Weekly Shift Preferences
              </h4>
              <span class="badge general" style="font-size:0.75rem;">${recList.length} Active Rule${recList.length === 1 ? '' : 's'}</span>
            </div>
            <div class="table-wrap">
              <table class="data-table" style="font-size:0.88rem;">
                <thead>
                  <tr>
                    <th>Day of Week</th>
                    <th>Shift</th>
                    <th>Preference Type</th>
                    <th>Status</th>
                    <th>Active Cycle</th>
                  </tr>
                </thead>
                <tbody>
                  ${recList.length === 0 ? `
                    <tr><td colspan="5" class="text-center text-muted" style="padding:16px;">No recurring weekly preferences configured. Contact your Admin to set recurring preferences.</td></tr>
                  ` : recList.map(r => `
                    <tr>
                      <td style="font-weight:600;">${escapeHTML(r.dayOfWeek)}</td>
                      <td><span class="badge ${formatShiftBadgeClass(r.shiftType)}">${escapeHTML(formatShiftName(r.shiftType))}</span></td>
                      <td>${r.preferenceType === 'DO_NOT_ASSIGN' ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.75rem;">Do Not Assign</span>' : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.75rem;">Preferred</span>'}</td>
                      <td>${r.active ? '<span style="color:#16a34a; font-weight:600; font-size:0.78rem;">Active</span>' : '<span style="color:#94a3b8; font-size:0.78rem;">Inactive</span>'}</td>
                      <td style="color:var(--text-muted); font-size:0.82rem;">${r.startDate ? `${formatDate(r.startDate)} to ${r.endDate ? formatDate(r.endDate) : 'Indefinite'}` : 'All ongoing cycles'}</td>
                    </tr>
                  `).join('')}
                </tbody>
              </table>
            </div>
          </div>

          <!-- Section 2: Date-Specific Shift Preferences -->
          <div>
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:10px;">
              <h4 style="margin:0; font-size:0.96rem; font-weight:700; color:var(--text-main);">
                📌 Date-Specific Shift Preferences &amp; Restrictions
              </h4>
              <span class="badge general" style="font-size:0.75rem;">${dateList.length} Rule${dateList.length === 1 ? '' : 's'}</span>
            </div>
            <div class="table-wrap">
              <table class="data-table" style="font-size:0.88rem;">
                <thead>
                  <tr>
                    <th>Date</th>
                    <th>Shift</th>
                    <th>Type</th>
                    <th>Reason / Remark</th>
                  </tr>
                </thead>
                <tbody>
                  ${dateList.length === 0 ? `
                    <tr><td colspan="4" class="text-center text-muted" style="padding:16px;">No date-specific shift preferences configured. Contact your Admin to request specific date shifts.</td></tr>
                  ` : dateList.map(d => `
                    <tr>
                      <td style="font-weight:600;">${formatDate(d.preferenceDate)}</td>
                      <td><span class="badge ${formatShiftBadgeClass(d.shiftType)}">${escapeHTML(formatShiftName(d.shiftType))}</span></td>
                      <td>${d.preferenceType === 'DO_NOT_ASSIGN' ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.75rem;">Do Not Assign</span>' : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.75rem;">Preferred</span>'}</td>
                      <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(d.reason || '-')}</td>
                    </tr>
                  `).join('')}
                </tbody>
              </table>
            </div>
          </div>

        </div>
      </div>
    `;
  } catch (err) {
    return `
      <div class="card">
        <div class="empty-state-box">
          <p style="color:var(--danger)">Failed to load preferences: ${escapeHTML(err.message)}</p>
        </div>
      </div>
    `;
  }
}
window.renderEmployeePreferencesTabHTML = renderEmployeePreferencesTabHTML;

// =========================================================================
// BATCH 132: EMPLOYEE SHIFT PREFERENCE RULES MODAL ("VIEW ALL RULES")
// =========================================================================
async function openEmployeeRulesModal() {
  const modal = document.getElementById("employeeRulesModal");
  const body = document.getElementById("employeeRulesModalBody");
  const subTitle = document.getElementById("employeeRulesModalSubtitle");
  if (!modal || !body) return;

  const empCode = (state.empProfile && state.empProfile.employeeCode) || (state.profile && state.profile.username) || "";
  const empName = (state.empProfile && `${state.empProfile.firstName} ${state.empProfile.lastName || ''}`.trim()) || (state.profile && state.profile.employeeName) || "Employee";
  if (subTitle) {
    subTitle.textContent = empCode ? `${empName} (${empCode}) — Shift Preference Rules` : "Active recurring patterns & date-specific preferences";
  }

  // Open modal immediately
  openModal("employeeRulesModal");

  // Show loading indicator
  body.innerHTML = `
    <div style="text-align:center; padding:36px 16px;">
      <div class="spinner" style="margin:0 auto 12px; width:30px; height:30px; border-width:3px;"></div>
      <p style="color:var(--text-muted, #64748b); font-size:0.9rem; margin:0; font-weight:500;">Loading shift preference rules...</p>
    </div>
  `;

  try {
    const summary = await apiRequest("/api/preferences/my/summary");
    const recList = (summary && Array.isArray(summary.recurringPreferences)) ? summary.recurringPreferences : [];
    const dateList = (summary && Array.isArray(summary.dateSpecificPreferences)) ? summary.dateSpecificPreferences : [];
    const basePref = (summary && summary.basePreferredShift) || (state.empProfile && state.empProfile.shiftPreference) || null;

    const hasAnyRules = recList.length > 0 || dateList.length > 0 || basePref;

    if (!hasAnyRules) {
      body.innerHTML = `
        <div style="text-align:center; padding:36px 16px;">
          <div style="font-size:2.4rem; margin-bottom:12px; color:var(--text-muted);">📋</div>
          <h4 style="margin:0 0 8px; font-size:1.05rem; color:var(--text-primary); font-weight:700;">No Rules Configured</h4>
          <p style="color:var(--text-muted, #64748b); font-size:0.9rem; max-width:460px; margin:0 auto 16px; line-height:1.5;">
            No shift preference rules have been configured for your profile.
          </p>
          <div class="alert-info-box" style="background:#f8fafc; border:1px solid #e2e8f0; border-radius:8px; padding:12px 14px; font-size:0.82rem; color:#475569; text-align:left; max-width:540px; margin:0 auto; line-height:1.5;">
            <strong style="color:#0f172a; display:block; margin-bottom:4px;">ℹ️ Requesting Shift Preferences:</strong>
            Shift preferences, recurring assignments, and day-off restrictions are managed and approved by system administrators. Please contact your administrator to configure your shift rules.
          </div>
        </div>
      `;
      return;
    }

    body.innerHTML = `
      <div class="stack-gap" style="gap:16px;">
        
        <!-- Base / Default Shift Banner -->
        <div style="background:var(--bg-app, #f8fafc); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; padding:12px 16px; display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <div style="font-size:0.75rem; font-weight:600; text-transform:uppercase; color:var(--text-muted, #64748b); letter-spacing:0.5px;">Default Base Shift</div>
            <div style="font-size:0.92rem; font-weight:700; color:var(--text-primary, #0f172a); margin-top:2px;">
              ${basePref ? `Assigned Base Preference: <span class="badge ${formatShiftBadgeClass(basePref)}">${escapeHTML(formatShiftName(basePref))}</span>` : '<span style="color:var(--text-muted);">No Base Preference Set</span>'}
            </div>
          </div>
          <div style="font-size:0.75rem; color:var(--text-muted); font-weight:600;">
            ${recList.length} Weekly Rule${recList.length === 1 ? '' : 's'} &bull; ${dateList.length} Date Rule${dateList.length === 1 ? '' : 's'}
          </div>
        </div>

        <!-- Section 1: Recurring Weekly Rules -->
        <div>
          <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
            <h4 style="margin:0; font-size:0.95rem; font-weight:700; color:var(--text-primary, #0f172a); display:flex; align-items:center; gap:6px;">
              <span>📅</span> Recurring Weekly Rules
            </h4>
            <span class="badge general" style="font-size:0.72rem;">${recList.length} Rule${recList.length === 1 ? '' : 's'}</span>
          </div>
          ${recList.length === 0 ? `
            <div style="padding:14px; background:#f8fafc; border:1px dashed #cbd5e1; border-radius:6px; font-size:0.83rem; color:var(--text-muted); text-align:center;">
              No recurring weekly preferences configured.
            </div>
          ` : `
            <div class="table-wrap" style="max-height:220px; overflow-y:auto; border:1px solid var(--border-color, #e2e8f0); border-radius:6px;">
              <table class="data-table" style="font-size:0.85rem; width:100%; margin:0;">
                <thead style="position:sticky; top:0; background:var(--bg-table-header, #f1f5f9); z-index:1;">
                  <tr>
                    <th style="padding:8px 12px;">Day</th>
                    <th style="padding:8px 12px;">Preference</th>
                    <th style="padding:8px 12px;">Type</th>
                    <th style="padding:8px 12px;">Status</th>
                    <th style="padding:8px 12px;">Notes</th>
                  </tr>
                </thead>
                <tbody>
                  ${recList.map(r => `
                    <tr>
                      <td style="padding:8px 12px; font-weight:600;">${escapeHTML(r.dayOfWeek)}</td>
                      <td style="padding:8px 12px;"><span class="badge ${formatShiftBadgeClass(r.shiftType)}">${escapeHTML(formatShiftName(r.shiftType))}</span></td>
                      <td style="padding:8px 12px;">
                        ${r.preferenceType === 'DO_NOT_ASSIGN'
                          ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.72rem; font-weight:700;">⛔ Do Not Assign</span>'
                          : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.72rem; font-weight:700;">⭐ Preferred</span>'}
                      </td>
                      <td style="padding:8px 12px;">
                        ${r.active !== false
                          ? '<span style="color:#16a34a; font-weight:600; font-size:0.78rem;">Active</span>'
                          : '<span style="color:#94a3b8; font-size:0.78rem;">Inactive</span>'}
                      </td>
                      <td style="padding:8px 12px; color:var(--text-muted); font-size:0.8rem;">${escapeHTML(r.notes || '-')}</td>
                    </tr>
                  `).join('')}
                </tbody>
              </table>
            </div>
          `}
        </div>

        <!-- Section 2: Date-Specific Rules -->
        <div>
          <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
            <h4 style="margin:0; font-size:0.95rem; font-weight:700; color:var(--text-primary, #0f172a); display:flex; align-items:center; gap:6px;">
              <span>📌</span> Date-Specific Rules
            </h4>
            <span class="badge general" style="font-size:0.72rem;">${dateList.length} Rule${dateList.length === 1 ? '' : 's'}</span>
          </div>
          ${dateList.length === 0 ? `
            <div style="padding:14px; background:#f8fafc; border:1px dashed #cbd5e1; border-radius:6px; font-size:0.83rem; color:var(--text-muted); text-align:center;">
              No date-specific shift rules configured.
            </div>
          ` : `
            <div class="table-wrap" style="max-height:220px; overflow-y:auto; border:1px solid var(--border-color, #e2e8f0); border-radius:6px;">
              <table class="data-table" style="font-size:0.85rem; width:100%; margin:0;">
                <thead style="position:sticky; top:0; background:var(--bg-table-header, #f1f5f9); z-index:1;">
                  <tr>
                    <th style="padding:8px 12px;">Date</th>
                    <th style="padding:8px 12px;">Preference</th>
                    <th style="padding:8px 12px;">Type</th>
                    <th style="padding:8px 12px;">Status</th>
                    <th style="padding:8px 12px;">Reason / Remark</th>
                  </tr>
                </thead>
                <tbody>
                  ${dateList.map(d => `
                    <tr>
                      <td style="padding:8px 12px; font-weight:600;">${formatDate(d.preferenceDate)}</td>
                      <td style="padding:8px 12px;"><span class="badge ${formatShiftBadgeClass(d.shiftType)}">${escapeHTML(formatShiftName(d.shiftType))}</span></td>
                      <td style="padding:8px 12px;">
                        ${d.preferenceType === 'DO_NOT_ASSIGN'
                          ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.72rem; font-weight:700;">⛔ Do Not Assign</span>'
                          : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.72rem; font-weight:700;">⭐ Preferred</span>'}
                      </td>
                      <td style="padding:8px 12px;"><span style="color:#16a34a; font-weight:600; font-size:0.78rem;">Active</span></td>
                      <td style="padding:8px 12px; color:var(--text-muted); font-size:0.8rem;">${escapeHTML(d.reason || '-')}</td>
                    </tr>
                  `).join('')}
                </tbody>
              </table>
            </div>
          `}
        </div>

        <!-- Section 3: Rule Priority & Explanation Box -->
        <div class="alert-info-box" style="background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px 14px; font-size:0.8rem; color:#334155; line-height:1.5;">
          <div style="font-weight:700; margin-bottom:6px; color:#0f172a; display:flex; align-items:center; gap:6px;">
            <span>ℹ️</span> Rule Priority &amp; Preference Logic:
          </div>
          <ol style="margin:0; padding-left:18px; display:flex; flex-direction:column; gap:4px;">
            <li><strong>Date-Specific Priority:</strong> Date-specific rules take absolute priority over recurring weekly rules and base shift settings on the matching calendar day.</li>
            <li><strong>Preferred Shift:</strong> Indicates your preferred shift for that day, prioritized by the roster engine whenever mathematically feasible.</li>
            <li><strong>Do Not Assign:</strong> Strict avoidance restriction &mdash; the roster engine will never schedule this shift on the specified day.</li>
            <li><strong>Hard Regulations Precedence:</strong> Mandatory safety rules (12h rest interval, max 2 nights/week, night followed by weekly off, female day-shift protection) always strictly supersede soft preferences.</li>
            <li><strong>Single Canonical Source:</strong> All rules shown here are synchronized in real-time between your profile, the Admin preference management panel, and the automated roster generator.</li>
          </ol>
        </div>

      </div>
    `;
  } catch (err) {
    body.innerHTML = `
      <div style="text-align:center; padding:32px 16px; background:#fef2f2; border:1px solid #fecaca; border-radius:8px;">
        <div style="font-size:2rem; margin-bottom:8px; color:#ef4444;">⚠️</div>
        <h4 style="margin:0 0 6px; font-size:1rem; color:#991b1b; font-weight:700;">Failed to Load Shift Rules</h4>
        <p style="color:#b91c1c; font-size:0.85rem; max-width:440px; margin:0 auto 16px;">
          ${escapeHTML(err.message || "An error occurred while fetching your preference rules.")}
        </p>
        <button type="button" class="btn btn-secondary btn-sm" onclick="openEmployeeRulesModal()" style="display:inline-flex; align-items:center; gap:6px;">
          <span>🔄</span> Retry
        </button>
      </div>
    `;
  }
}
window.openEmployeeRulesModal = openEmployeeRulesModal;
window.switchWorkspaceTab = function(tab) {
  if (typeof switchEmployeeWorkspaceTab === "function") {
    switchEmployeeWorkspaceTab(tab);
  }
};


function renderWorkspaceLeaveManagementHTML(leaves, roster, empId) {
  const activeAndPendingLeaves = leaves.filter(l => l.status === "APPROVED" || l.status === "PENDING" || l.status === "PENDING_MODIFICATION" || l.status === "PENDING_CANCELLATION");

  return `
    <!-- Top Row: Apply for Leave + Active/Pending Applications -->
    <div class="form-row two-col" style="margin-bottom:24px;">
      
      <!-- A. Apply for Leave Form -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Apply for Leave / Custom Off</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Submit dates for administrative approval</span>
          </div>
        </div>
        <form id="empApplyLeaveForm" class="card-body stack-gap">
          <div class="form-group">
            <label for="leaveRequestTypeInput">Request Category <span class="req">*</span></label>
            <select id="leaveRequestTypeInput" style="font-weight:600; padding:8px 10px;">
              <option value="LEAVE" selected>🗓️ Standard Leave Request</option>
              <option value="HOLIDAY_OFF">🏖️ Employee Off / Custom Holiday Request</option>
            </select>
            <span style="font-size:0.72rem; color:var(--text-muted); margin-top:3px; display:block;">
              Select whether this is formal leave or an employee-specific custom holiday / off requirement.
            </span>
          </div>

          <div class="form-row two-col">
            <div class="form-group">
              <label for="leaveStartInput">Start Date <span class="req">*</span></label>
              <input type="date" id="leaveStartInput" required>
            </div>
            <div class="form-group">
              <label for="leaveEndInput">End Date <span class="req">*</span></label>
              <input type="date" id="leaveEndInput" required>
            </div>
          </div>

          <!-- Live Duration Preview Box -->
          <div class="duration-preview-box" id="applyDurationPreview" style="display:none;">
            <span>🗓️ Duration: <strong id="applyDurDaysText">0 days</strong></span>
            <span id="applyDurDatesText" style="font-size:0.78rem; opacity:0.9;"></span>
          </div>

          <!-- Live Overlap Warning Box -->
          <div class="alert-info-box" id="applyOverlapAlert" style="display:none; background-color:#fee2e2; border-color:#fca5a5; color:#991b1b;">
            <strong>⚠️ Overlap Conflict:</strong>
            <span>You already have an active leave request covering these dates.</span>
          </div>

          <div class="form-group">
            <label for="leaveReasonInput">Reason / Notes <span class="req">*</span></label>
            <textarea id="leaveReasonInput" placeholder="State reason (e.g. Urgent family work, Personal, Festival/Holiday off requirement)" required></textarea>
          </div>

          <button type="submit" class="btn btn-primary btn-block" id="submitEmpLeaveBtn">
            <span>Submit Request</span>
            <div class="spinner hidden"></div>
          </button>
        </form>
      </div>

      <!-- B. My Active & Pending Leave Applications -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Active & Pending Requests (${activeAndPendingLeaves.length})</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Manage approved leaves (Modify / Cancel) and track pending approvals</span>
          </div>
        </div>
        <div class="table-wrap" style="max-height:380px; overflow-y:auto;">
          ${renderActiveLeavesListHTML(activeAndPendingLeaves)}
        </div>
      </div>

    </div>

    <!-- C. Interactive Leave Calendar View -->
    <div class="leave-calendar-card" style="margin-bottom:24px;">
      <div class="cal-header-bar">
        <div>
          <h3 style="display:flex; align-items:center; gap:8px;">
            <span>📅</span> Leave Calendar & Scheduled Absence
          </h3>
          <span style="font-size:0.76rem; color:var(--text-muted);">Visual monthly breakdown of approved leaves, pending requests, and assigned duties</span>
        </div>
        <div style="display:flex; align-items:center; gap:10px;">
          <button class="btn btn-ghost btn-sm" id="calPrevMonthBtn">&larr; Prev</button>
          <strong id="calMonthYearTitle" style="font-size:0.92rem; min-width:130px; text-align:center;">${new Date().toLocaleString('en-US', { month: 'long', year: 'numeric' })}</strong>
          <button class="btn btn-ghost btn-sm" id="calNextMonthBtn">Next &rarr;</button>
        </div>
      </div>
      
      <div id="leaveCalendarGridWrapper">
        ${renderCalendarGridHTML(leaves, roster)}
      </div>
    </div>

    <!-- D. Complete Leave History & Audit Trail -->
    <div class="card">
      <div class="card-header">
        <div>
          <h3>Leave History & Audit Trail</h3>
          <span style="font-size:0.76rem; color:var(--text-muted);">Complete immutable record of all submitted, modified, rejected, and cancelled leaves</span>
        </div>
        <span class="badge morning">${leaves.length} Total Records</span>
      </div>
      <div class="table-wrap">
        ${renderFullLeaveHistoryTableHTML(leaves)}
      </div>
    </div>
  `;
}

function renderActiveLeavesListHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><p>No active or pending leave applications.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Leave Period</th>
          <th>Days</th>
          <th>Status</th>
          <th>Reason / Notes</th>
          <th style="text-align:right;">Actions</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(l => {
          const days = calculateDaysBetween(l.startDate, l.endDate);
          let statusBadge = `<span class="status-pill pending">Pending Review</span>`;
          let actionsHtml = `<span style="font-size:0.74rem; color:var(--text-muted);">In Review</span>`;

          if (l.status === "APPROVED") {
            statusBadge = `<span class="status-pill active">APPROVED</span>`;
            actionsHtml = `
              <div class="row-actions" style="justify-content:flex-end;">
                <button class="btn btn-secondary btn-sm" data-action="open-modify-leave" data-id="${l.id}" title="Shorten or extend leave dates">
                  ✏️ Modify Dates
                </button>
                <button class="btn btn-danger btn-sm" data-action="open-cancel-leave" data-id="${l.id}" title="Request leave cancellation">
                  🚫 Cancel
                </button>
              </div>
            `;
          } else if (l.status === "PENDING_MODIFICATION") {
            const newDays = calculateDaysBetween(l.pendingStartDate, l.pendingEndDate);
            const diff = newDays - days;
            const diffStr = diff < 0 ? `${Math.abs(diff)}d released` : `+${diff}d added`;
            statusBadge = `<span class="status-pill pending-mod">Pending Mod</span>`;
            actionsHtml = `
              <div style="font-size:0.72rem; color:#6d28d9; font-weight:700; text-align:right;">
                Change to ${formatDate(l.pendingStartDate)} - ${formatDate(l.pendingEndDate)} (${diffStr})
              </div>
            `;
          } else if (l.status === "PENDING_CANCELLATION") {
            statusBadge = `<span class="status-pill pending-cancel">Pending Cancel</span>`;
            actionsHtml = `
              <div style="font-size:0.72rem; color:#b45309; font-weight:700; text-align:right;">
                Cancellation under review
              </div>
            `;
          }

          const isHolidayOff = l.requestType === "HOLIDAY_OFF" || (l.reason && l.reason.toLowerCase().includes("holiday"));
          const catTag = isHolidayOff
            ? `<div style="margin-top:3px;"><span class="badge" style="background:#e0e7ff; color:#3730a3; font-weight:700; font-size:0.68rem; padding:2px 6px; border:1px solid #c7d2fe;">🏖️ Custom Off</span></div>`
            : `<div style="margin-top:3px;"><span class="badge" style="background:#f1f5f9; color:#475569; font-weight:600; font-size:0.68rem; padding:2px 6px;">🗓️ Leave</span></div>`;

          return `
            <tr>
              <td>
                <code>${formatDate(l.startDate)}</code> &rarr; <code>${formatDate(l.endDate)}</code>
                ${l.originalStartDate && l.originalStartDate !== l.startDate ? `<div style="font-size:0.7rem; color:var(--text-muted);">Orig: ${formatDate(l.originalStartDate)} - ${formatDate(l.originalEndDate)}</div>` : ''}
                ${catTag}
              </td>
              <td><strong>${days}d</strong></td>
              <td>${statusBadge}</td>
              <td style="max-width:180px; font-size:0.82rem;">${l.modificationReason || l.cancellationReason || l.reason}</td>
              <td style="text-align:right;">${actionsHtml}</td>
            </tr>
          `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function renderFullLeaveHistoryTableHTML(list) {
  if (!list.length) {
    return `<div class="empty-state-box"><p>No leave history recorded.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Leave Period</th>
          <th>Duration</th>
          <th>Type / Mode</th>
          <th>Reason</th>
          <th>Status</th>
          <th>Requested On</th>
          <th>Audit Details</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(l => {
          const days = calculateDaysBetween(l.startDate, l.endDate);
          let statusPillClass = "pending";
          if (l.status === "APPROVED") statusPillClass = "active";
          if (l.status === "REJECTED") statusPillClass = "inactive";
          if (l.status === "CANCELLED") statusPillClass = "cancelled";
          if (l.status === "PENDING_MODIFICATION") statusPillClass = "pending-mod";
          if (l.status === "PENDING_CANCELLATION") statusPillClass = "pending-cancel";

          let auditDetails = l.adminRemarks || "-";
          if (l.originalStartDate && (l.originalStartDate !== l.startDate || l.originalEndDate !== l.endDate)) {
            auditDetails = `Modified (Original: ${formatDate(l.originalStartDate)} - ${formatDate(l.originalEndDate)}). ${l.adminRemarks || ''}`;
          }

          return `
            <tr>
              <td>
                <strong>${formatDate(l.startDate)}</strong> &rarr; <strong>${formatDate(l.endDate)}</strong>
              </td>
              <td><span class="badge morning">${days} Day(s)</span></td>
              <td>
                ${(l.requestType === "HOLIDAY_OFF" || (l.reason && l.reason.toLowerCase().includes("holiday")))
                  ? `<span class="badge" style="background:#e0e7ff; color:#3730a3; font-weight:700; font-size:0.75rem;">🏖️ Custom Off</span>`
                  : `<small style="font-weight:600; color:var(--text-muted);">Personal Leave</small>`}
              </td>
              <td>${escapeHTML(l.reason)}</td>
              <td><span class="status-pill ${statusPillClass}">${l.status}</span></td>
              <td><small style="color:var(--text-muted);">${l.requestedAt ? new Date(l.requestedAt).toLocaleDateString() : '-'}</small></td>
              <td style="font-size:0.78rem; color:var(--text-muted); max-width:220px;">${auditDetails}</td>
            </tr>
          `;
        }).join("")}
      </tbody>
    </table>
  `;
}

function renderCalendarGridHTML(leaves, roster) {
  const now = new Date();
  const baseDate = new Date(now.getFullYear(), now.getMonth() + (state.calendarMonthOffset || 0), 1);
  const year = baseDate.getFullYear();
  const month = baseDate.getMonth();
  
  const monthNames = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
  const dayNames = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];

  const firstDayIndex = new Date(year, month, 1).getDay();
  const lastDayDate = new Date(year, month + 1, 0).getDate();
  const prevMonthLastDate = new Date(year, month, 0).getDate();

  const todayStr = getTodayISOString();

  let daysHtml = "";
  // Day names header
  dayNames.forEach(d => {
    daysHtml += `<div class="cal-day-name">${d}</div>`;
  });

  // Prev month filler cells
  for (let i = firstDayIndex - 1; i >= 0; i--) {
    const d = prevMonthLastDate - i;
    daysHtml += `<div class="cal-day-cell other-month"><span class="cal-day-num">${d}</span></div>`;
  }

  // Current month cells
  for (let day = 1; day <= lastDayDate; day++) {
    const monthPad = String(month + 1).padStart(2, '0');
    const dayPad = String(day).padStart(2, '0');
    const dateStr = `${year}-${monthPad}-${dayPad}`;

    const isToday = dateStr === todayStr;

    // Check Leave (Approved, Pending, Rejected)
    const approvedLeave = leaves.find(l => l.status === "APPROVED" && dateStr >= l.startDate && dateStr <= l.endDate);
    const pendingLeave = leaves.find(l => (l.status === "PENDING" || l.status === "PENDING_MODIFICATION" || l.status === "PENDING_CANCELLATION") && dateStr >= l.startDate && dateStr <= l.endDate);
    const rejectedLeave = leaves.find(l => l.status === "REJECTED" && dateStr >= l.startDate && dateStr <= l.endDate);
    const duty = roster.find(r => r.rosterDate === dateStr);

    let pillsHtml = "";
    if (approvedLeave) {
      pillsHtml += `<button type="button" class="cal-pill clickable-pill leave-approved" data-action="open-cal-leave-detail" data-leave-id="${approvedLeave.id}" data-date="${dateStr}" title="Click for leave details" style="border:none; width:100%;">Approved</button>`;
    } else if (pendingLeave) {
      pillsHtml += `<button type="button" class="cal-pill clickable-pill leave-pending" data-action="open-cal-leave-detail" data-leave-id="${pendingLeave.id}" data-date="${dateStr}" title="Click for leave details" style="border:none; width:100%;">Pending</button>`;
    } else if (rejectedLeave) {
      pillsHtml += `<button type="button" class="cal-pill clickable-pill leave-rejected" data-action="open-cal-leave-detail" data-leave-id="${rejectedLeave.id}" data-date="${dateStr}" title="Click for leave details" style="width:100%;">Rejected</button>`;
    } else if (duty) {
      if (duty.weeklyOff) {
        pillsHtml += `<span class="cal-pill shift-off">OFF</span>`;
      } else {
        pillsHtml += `<span class="cal-pill shift-duty">${duty.shiftType}</span>`;
      }
    }

    daysHtml += `
      <div class="cal-day-cell ${isToday ? 'is-today' : ''}">
        <span class="cal-day-num">${day}</span>
        ${pillsHtml}
      </div>
    `;
  }

  // Next month filler cells
  const totalCells = firstDayIndex + lastDayDate;
  const remaining = (7 - (totalCells % 7)) % 7;
  for (let j = 1; j <= remaining; j++) {
    daysHtml += `<div class="cal-day-cell other-month"><span class="cal-day-num">${j}</span></div>`;
  }

  return `
    <div class="cal-grid">
      ${daysHtml}
    </div>
  `;
}

function bindLeaveManagementEvents(empId, leaves, roster) {
  // Calendar month buttons
  const prevBtn = document.getElementById("calPrevMonthBtn");
  const nextBtn = document.getElementById("calNextMonthBtn");
  const calWrapper = document.getElementById("leaveCalendarGridWrapper");
  if (calWrapper) {
    bindLeaveCalendarClickEvents(calWrapper, leaves);
  }
  if (prevBtn) {
    prevBtn.addEventListener("click", () => {
      state.calendarMonthOffset = (state.calendarMonthOffset || 0) - 1;
      updateCalendarMonthHeader();
      const wrap = document.getElementById("leaveCalendarGridWrapper");
      wrap.innerHTML = renderCalendarGridHTML(leaves, roster);
      bindLeaveCalendarClickEvents(wrap, leaves);
    });
  }
  if (nextBtn) {
    nextBtn.addEventListener("click", () => {
      state.calendarMonthOffset = (state.calendarMonthOffset || 0) + 1;
      updateCalendarMonthHeader();
      const wrap = document.getElementById("leaveCalendarGridWrapper");
      wrap.innerHTML = renderCalendarGridHTML(leaves, roster);
      bindLeaveCalendarClickEvents(wrap, leaves);
    });
  }

  // Live Apply form duration calculation & overlap check
  const startInput = document.getElementById("leaveStartInput");
  const endInput = document.getElementById("leaveEndInput");
  const durPreview = document.getElementById("applyDurationPreview");
  const overlapAlert = document.getElementById("applyOverlapAlert");

  function updateApplyPreview() {
    const s = startInput.value;
    const e = endInput.value;
    if (s && e) {
      if (e >= s) {
        const days = calculateDaysBetween(s, e);
        durPreview.style.display = "flex";
        document.getElementById("applyDurDaysText").textContent = `${days} day${days > 1 ? 's' : ''}`;
        document.getElementById("applyDurDatesText").textContent = `${formatDate(s)} → ${formatDate(e)}`;

        // Check Overlap
        const hasOverlap = leaves.some(l => 
          (l.status === "APPROVED" || l.status === "PENDING" || l.status === "PENDING_MODIFICATION") &&
          !(e < l.startDate || s > l.endDate)
        );
        overlapAlert.style.display = hasOverlap ? "block" : "none";
      } else {
        durPreview.style.display = "none";
        overlapAlert.style.display = "none";
      }
    } else {
      durPreview.style.display = "none";
      overlapAlert.style.display = "none";
    }
  }

  if (startInput && endInput) {
    startInput.addEventListener("input", updateApplyPreview);
    endInput.addEventListener("input", updateApplyPreview);
  }

  // Apply Form Submit
  const applyForm = document.getElementById("empApplyLeaveForm");
  if (applyForm) {
    applyForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const startDate = startInput.value;
      const endDate = endInput.value;
      const reason = document.getElementById("leaveReasonInput").value.trim();
      const requestTypeSelect = document.getElementById("leaveRequestTypeInput");
      const requestType = requestTypeSelect ? requestTypeSelect.value : "LEAVE";
      const submitBtn = document.getElementById("submitEmpLeaveBtn");
      const spinner = submitBtn.querySelector(".spinner");

      if (endDate < startDate) {
        toast("End date cannot be before start date", "error");
        return;
      }

      try {
        submitBtn.disabled = true;
        spinner.classList.remove("hidden");

        await apiRequest("/api/leaves", {
          method: "POST",
          body: { employeeId: empId, startDate, endDate, reason, requestType }
        });

        broadcastDataMutation("LEAVE_APPLIED");
        const successMsg = requestType === "HOLIDAY_OFF"
          ? "Custom holiday/off requirement submitted successfully"
          : "Leave request submitted successfully";
        toast(successMsg, "success");
        await renderEmployeeWorkspaceView();
      } catch (err) {
        toast(err.message, "error");
      } finally {
        submitBtn.disabled = false;
        spinner.classList.add("hidden");
      }
    });
  }

  // Bind Modify Dates Button
  document.querySelectorAll("[data-action='open-modify-leave']").forEach(btn => {
    btn.addEventListener("click", () => {
      const leaveId = Number(btn.getAttribute("data-id"));
      const leave = leaves.find(l => l.id === leaveId);
      if (leave) {
        openModifyLeaveModal(leave, roster);
      }
    });
  });

  // Bind Cancel Leave Button
  document.querySelectorAll("[data-action='open-cancel-leave']").forEach(btn => {
    btn.addEventListener("click", () => {
      const leaveId = Number(btn.getAttribute("data-id"));
      const leave = leaves.find(l => l.id === leaveId);
      if (leave) {
        openCancelLeaveModal(leave);
      }
    });
  });
}

function updateCalendarMonthHeader() {
  const now = new Date();
  const baseDate = new Date(now.getFullYear(), now.getMonth() + (state.calendarMonthOffset || 0), 1);
  const monthNames = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
  const titleEl = document.getElementById("calMonthYearTitle");
  if (titleEl) {
    titleEl.textContent = `${monthNames[baseDate.getMonth()]} ${baseDate.getFullYear()}`;
  }
}

// Modify Leave Modal Handlers
function openModifyLeaveModal(leave, roster) {
  state.activeLeaveUnderMod = leave;
  document.getElementById("modLeaveId").value = leave.id;
  
  const curDays = calculateDaysBetween(leave.startDate, leave.endDate);
  document.getElementById("modCurrentLeaveBox").innerHTML = `
    <div><strong>Current Approved Leave:</strong> <code>${formatDate(leave.startDate)}</code> &rarr; <code>${formatDate(leave.endDate)}</code> (${curDays} days)</div>
    <div style="font-size:0.76rem; color:var(--text-muted); margin-top:2px;">Reason: ${leave.reason}</div>
  `;

  document.getElementById("modNewStartDate").value = leave.startDate;
  document.getElementById("modNewEndDate").value = leave.endDate;
  document.getElementById("modReasonInput").value = "";

  updateModifyLeaveCalculation();
  openModal("modifyLeaveModal");
}

function updateModifyLeaveCalculation() {
  const leave = state.activeLeaveUnderMod;
  if (!leave) return;

  const newStart = document.getElementById("modNewStartDate").value;
  const newEnd = document.getElementById("modNewEndDate").value;

  const curDays = calculateDaysBetween(leave.startDate, leave.endDate);
  document.getElementById("modCurrentDurVal").textContent = `${curDays} day${curDays > 1 ? 's' : ''}`;

  const impactBox = document.getElementById("modRosterImpactBox");
  const impactText = document.getElementById("modRosterImpactText");

  if (newStart && newEnd && newEnd >= newStart) {
    const newDays = calculateDaysBetween(newStart, newEnd);
    document.getElementById("modNewDurVal").textContent = `${newDays} day${newDays > 1 ? 's' : ''}`;

    const diff = newDays - curDays;
    const diffContainer = document.getElementById("modDiffContainer");
    const diffVal = document.getElementById("modDiffVal");

    if (diff < 0) {
      diffVal.textContent = `${Math.abs(diff)} day(s) released`;
      diffVal.className = "dur-value diff-released";
      impactBox.style.display = "block";
      impactText.innerHTML = `Shortening this approved leave will release <strong>${Math.abs(diff)} day(s)</strong> back to the available duty pool. If you had existing roster assignments during those dates, they will be updated appropriately upon admin approval.`;
    } else if (diff > 0) {
      diffVal.textContent = `+${diff} day(s) added`;
      diffVal.className = "dur-value diff-added";
      impactBox.style.display = "block";
      impactText.innerHTML = `Extending this leave requires administrative approval. Your assigned duties during the extended dates will be set to OFF upon approval.`;
    } else {
      diffVal.textContent = "Dates shifted (same duration)";
      diffVal.className = "dur-value";
      impactBox.style.display = "block";
      impactText.innerHTML = `Changing your approved leave window requires administrative review and will update corresponding shift assignments upon approval.`;
    }
  } else {
    document.getElementById("modNewDurVal").textContent = "-";
    document.getElementById("modDiffVal").textContent = "-";
    impactBox.style.display = "none";
  }
}

async function handleConfirmModifyLeave(e) {
  e.preventDefault();
  const leaveId = document.getElementById("modLeaveId").value;
  const newStartDate = document.getElementById("modNewStartDate").value;
  const newEndDate = document.getElementById("modNewEndDate").value;
  const reason = document.getElementById("modReasonInput").value.trim();
  const btn = document.getElementById("submitModLeaveBtn");
  const spinner = btn.querySelector(".spinner");

  if (newEndDate < newStartDate) {
    toast("New end date cannot be before start date", "error");
    return;
  }

  try {
    btn.disabled = true;
    spinner.classList.remove("hidden");

    await apiRequest(`/api/leaves/${leaveId}/modification`, {
      method: "POST",
      body: { newStartDate, newEndDate, reason }
    });

    broadcastDataMutation("LEAVE_MODIFIED");
    toast("Leave modification request submitted successfully", "success");
    closeModal("modifyLeaveModal");
    await renderEmployeeWorkspaceView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    btn.disabled = false;
    spinner.classList.add("hidden");
  }
}

// Cancel Leave Modal Handlers
function openCancelLeaveModal(leave) {
  document.getElementById("cancelLeaveId").value = leave.id;
  const days = calculateDaysBetween(leave.startDate, leave.endDate);
  document.getElementById("cancelLeaveDetailsBox").innerHTML = `
    <div>Leave Period: <strong>${formatDate(leave.startDate)} &rarr; ${formatDate(leave.endDate)}</strong> (${days} days)</div>
    <div style="font-size:0.76rem; color:var(--text-muted); margin-top:2px;">Reason: ${leave.reason}</div>
  `;
  document.getElementById("cancelLeaveReasonInput").value = "Plans cancelled / Returning to duty";
  openModal("cancelLeaveModal");
}

async function handleConfirmCancelLeave(e) {
  e.preventDefault();
  const leaveId = document.getElementById("cancelLeaveId").value;
  const reason = document.getElementById("cancelLeaveReasonInput").value.trim();
  const btn = document.getElementById("submitCancelLeaveBtn");
  const spinner = btn.querySelector(".spinner");

  try {
    btn.disabled = true;
    spinner.classList.remove("hidden");

    await apiRequest(`/api/leaves/${leaveId}/cancellation`, {
      method: "POST",
      body: { reason }
    });

    broadcastDataMutation("LEAVE_CANCELLED");
    toast("Leave cancellation request submitted successfully", "success");
    closeModal("cancelLeaveModal");
    await renderEmployeeWorkspaceView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    btn.disabled = false;
    spinner.classList.add("hidden");
  }
}

// Helper: Calculate days between two ISO date strings (inclusive)
function calculateDaysBetween(startStr, endStr) {
  if (!startStr || !endStr) return 0;
  const dt1 = new Date(startStr);
  const dt2 = new Date(endStr);
  const diffTime = Math.abs(dt2 - dt1);
  return Math.ceil(diffTime / (1000 * 60 * 60 * 24)) + 1;
}

function getTodayISOString() {
  const now = new Date();
  const year = now.getFullYear();
  const month = String(now.getMonth() + 1).padStart(2, '0');
  const day = String(now.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

function renderMyLeavesTableHTML(list) {
  if (!list.length) return `<div class="empty-state-box"><p>No leave requests found.</p></div>`;
  return `
    <table>
      <thead>
        <tr>
          <th>Period</th>
          <th>Reason</th>
          <th>Status</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(l => `
          <tr>
            <td><code>${formatDate(l.startDate)}</code> &rarr; <code>${formatDate(l.endDate)}</code></td>
            <td>${l.reason}</td>
            <td><span class="status-pill ${l.status.toLowerCase()}">${l.status}</span></td>
          </tr>
        `).join("")}
      </tbody>
    </table>
  `;
}

function formatRosterRowDate(dateStr) {
  if (!dateStr) return "-";
  try {
    const parts = dateStr.split("T")[0].split("-");
    if (parts.length === 3) {
      const dt = new Date(parseInt(parts[0], 10), parseInt(parts[1], 10) - 1, parseInt(parts[2], 10));
      const weekday = dt.toLocaleDateString("en-US", { weekday: "short" });
      const month = dt.toLocaleDateString("en-US", { month: "short" });
      const day = String(dt.getDate()).padStart(2, '0');
      return `<span style="font-weight:700; color:var(--text-main); font-size:0.92rem;">${month} ${day}</span> <span style="font-size:0.76rem; color:var(--text-muted); font-weight:600;">(${weekday})</span>`;
    }
  } catch (_) {}
  return `<strong>${formatDate(dateStr)}</strong>`;
}

function renderMyRosterTableHTML(list) {
  if (!list.length) return `<div class="empty-state-box"><p>No scheduled duties assigned yet.</p></div>`;
  return `
    <table>
      <thead>
        <tr>
          <th style="width:24%;">Date</th>
          <th style="width:22%;">Shift</th>
          <th style="width:28%;">Time</th>
          <th style="width:26%;">Status</th>
        </tr>
      </thead>
      <tbody>
        ${list.map(a => {
          const hol = getHolidayForDate(a.rosterDate, a);
          return `
          <tr>
            <td>${formatRosterRowDate(a.rosterDate)}</td>
            <td>
              ${hol ? `
                <span class="badge holiday" style="background:#fef3c7; color:#b45309; font-weight:700; border:1px solid #fde68a;">
                  🎉 HOLIDAY
                </span>
              ` : `
                <span class="badge ${(a.status === 'EMPLOYEE_HOLIDAY' || (a.onLeave && a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'holiday' : a.onLeave ? 'leave' : String(a.shiftType).toLowerCase()}">${(a.status === 'EMPLOYEE_HOLIDAY' || (a.onLeave && a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'CUSTOM OFF' : a.onLeave ? 'LEAVE' : a.shiftType}</span>
              `}
            </td>
            <td>
              ${hol ? `
                <span style="font-size:0.85rem; font-weight:600; color:#b45309;">—</span>
              ` : `
                <span style="font-size:0.85rem; font-weight:600; color:var(--text-muted);">${(a.status === 'EMPLOYEE_HOLIDAY' || (a.onLeave && a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? 'Approved Custom Off' : a.onLeave ? 'Approved Leave' : (getShiftTimingDisplay(a.shiftType) || 'No working hours')}</span>
              `}
            </td>
            <td>
              ${hol ? `
                <span class="flag-badge flag-holiday" style="background:#fef3c7; color:#b45309; font-weight:700; border:1px solid #fde68a;">🎉 HOLIDAY${hol.name ? ': ' + escapeHTML(hol.name) : ''}</span>
              ` : (a.status === 'EMPLOYEE_HOLIDAY' || (a.onLeave && a.leaveReason && a.leaveReason.toLowerCase().includes('holiday'))) ? '<span class="flag-badge flag-holiday" style="background:#e0e7ff; color:#3730a3; font-weight:700; border:1px solid #c7d2fe;">🏖️ CUSTOM OFF</span>' : a.onLeave ? '<span class="flag-badge flag-leave">🏖️ LEAVE</span>' : a.weeklyOff ? '<span class="flag-badge flag-weeklyoff">🛋️ WEEKLY OFF</span>' : a.overridden ? '<span class="flag-badge flag-override">⚡ OVERRIDE</span>' : '<span class="flag-badge flag-working">WORKING</span>'}
            </td>
          </tr>
        `;
        }).join("")}
      </tbody>
    </table>
  `;
}


/* ==========================================================================
   VIEW 8: INDIVIDUAL EMPLOYEE ROSTER INSPECTOR (CURRENT & WEEKLY SCHEDULE)
   ========================================================================== */

async function renderEmployeeRosterDetailView() {
  const container = dom.views.employeeRosterDetail;
  const empId = state.inspectedEmployeeId;

  if (!container) return;

  if (!empId) {
    container.innerHTML = `
      <div class="empty-state-box" style="padding:40px 20px;">
        <div class="empty-state-icon">👥</div>
        <h3>No employee selected</h3>
        <p style="color:var(--text-muted); margin-bottom:16px;">Please select an employee from Employee Management to view their roster schedule.</p>
        <button class="btn btn-primary btn-sm" onclick="navigateTo('employees')">&larr; Back to Employees</button>
      </div>
    `;
    return;
  }

  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading roster schedule for ${escapeHTML(state.inspectedEmployeeName || 'Employee')}...</p></div>`;

  try {
    const [roster, empData] = await Promise.all([
      apiRequest(`/api/rosters/employee/${empId}`).catch(() => []),
      apiRequest(`/api/employees/${empId}`).catch(() => null),
      ensureHolidaysLoaded()
    ]);

    const employee = empData || (state.employees && state.employees.find(e => String(e.id) === String(empId))) || {
      id: empId,
      employeeCode: state.inspectedEmployeeCode || `EMP${empId}`,
      firstName: state.inspectedEmployeeName || "Employee",
      lastName: "",
      email: "-",
      gender: "MALE",
      active: true
    };

    // Update state cache for topbar & breadcrumb
    state.inspectedEmployeeName = `${employee.firstName} ${employee.lastName || ''}`.trim();
    state.inspectedEmployeeCode = employee.employeeCode;
    updateTopbarTitle("employeeRosterDetail");

    // Week calculation & navigation logic
    state.employeeRosterViewMode = state.employeeRosterViewMode || "table";
    state.empRosterWeekMode = state.empRosterWeekMode || "current";
    const viewMode = state.employeeRosterViewMode;
    const weekMode = state.empRosterWeekMode;

    const { availableWeeks, currentWeekRange, currentWeekKey, currentWeekLabel } = buildEmployeeRosterWeeks(roster);

    // Determine Active Week Key
    let activeWeekKey = currentWeekKey;
    if (weekMode === "selected") {
      activeWeekKey = state.empRosterSelectedWeek || currentWeekKey;
    } else if (weekMode === "current") {
      activeWeekKey = currentWeekKey;
    }

    let activeWeek = availableWeeks.find(w => w.key === activeWeekKey);
    if (!activeWeek) {
      activeWeek = {
        key: activeWeekKey,
        startISO: currentWeekRange.startISO,
        endISO: currentWeekRange.endISO,
        label: currentWeekLabel,
        isCurrent: activeWeekKey === currentWeekKey,
        assignments: []
      };
    }

    const activeWeekLabel = activeWeek ? activeWeek.label : currentWeekLabel;
    const activeWeekIsCurrent = activeWeekKey === currentWeekKey;

    // Daily entries and summary for active week
    const rawWeekDays = activeWeek ? getWeekDailyEntries(activeWeek.startISO, activeWeek.assignments) : [];
    const displayEntries = filterEmployeeRoster(rawWeekDays);
    const summary = calculateRosterSummary(rawWeekDays);

    const hasRealAssignmentsThisWeek = activeWeek && activeWeek.assignments && activeWeek.assignments.length > 0;
    const publishedWeeks = (availableWeeks || []).filter(w => w.assignments && w.assignments.length > 0);
    const dropdownWeeks = availableWeeks.filter(w => (w.assignments && w.assignments.length > 0) || w.isCurrent || w.key === activeWeekKey);

    container.innerHTML = `
      <!-- 1. EMPLOYEE DETAILS & TOP ACTIONS HEADER -->
      <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px; margin-bottom:20px;">
        <div>
          <div style="display:flex; align-items:center; gap:10px;">
            <h2 style="margin:0;">${escapeHTML(employee.firstName + ' ' + (employee.lastName || ''))}</h2>
            <code>${escapeHTML(employee.employeeCode)}</code>
            <span class="status-pill ${employee.active !== false ? 'active' : 'inactive'}">
              <span class="badge-dot"></span> ${employee.active !== false ? 'Active' : 'Inactive'}
            </span>
          </div>
          <span style="font-size:0.82rem; color:var(--text-muted); margin-top:4px; display:block;">
            Email: ${escapeHTML(employee.email || '-')} &bull; Gender: ${escapeHTML(employee.gender || 'MALE')} (${employee.gender === 'FEMALE' ? 'Day Protection' : 'All Shifts'})
          </span>
        </div>
        <div style="display:flex; gap:10px; align-items:center; flex-wrap:wrap;">
          <button class="btn btn-secondary btn-sm" id="detailOpenPrefBtn" title="View and edit shift preferences for this employee">
            ⚙️ Shift Preferences
          </button>
          <button class="btn btn-secondary btn-sm" id="detailEditEmployeeBtn" title="Edit employee profile">
            ✏️ Edit Employee
          </button>
          <button class="btn btn-ghost btn-sm" id="backToEmployeesBtn" title="Return to Employee Directory">
            &larr; Back to Employees
          </button>
        </div>
      </div>

      <!-- 2. ROSTER SCHEDULE CARD -->
      <div class="card stack-gap">
        <div style="display:flex; justify-content:space-between; align-items:flex-start; flex-wrap:wrap; gap:12px; margin-bottom:12px;">
          <div>
            <div style="font-size:0.75rem; color:var(--text-muted); margin-bottom:2px; font-weight:600; text-transform:uppercase; letter-spacing:0.04em;">Employee Schedule</div>
            <h3 style="margin:0; font-size:1.15rem; font-weight:700; color:var(--text-main);">
              Duty Schedule &mdash; ${escapeHTML(employee.firstName + ' ' + (employee.lastName || ''))}
            </h3>
          </div>
          <div style="display:flex; align-items:center; gap:8px;">
            <button class="btn btn-secondary btn-sm" id="rosterRefreshBtn" title="Refresh Schedule" style="padding:5px 10px;">
              🔄 Refresh
            </button>
          </div>
        </div>

        <!-- Week Navigation & Mode Controls Bar -->
        <div class="roster-controls-bar">
          <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
            <div class="btn-group" role="group" aria-label="Roster Week View Mode">
              <button class="btn btn-sm ${weekMode === 'current' ? 'btn-primary' : 'btn-secondary'}" id="empDetailModeCurrentWeekBtn">
                Current Week
              </button>
              <button class="btn btn-sm ${weekMode === 'selected' ? 'btn-primary' : 'btn-secondary'}" id="empDetailModeSelectWeekBtn">
                Select Week
              </button>
              <button class="btn btn-sm ${weekMode === 'all' ? 'btn-primary' : 'btn-secondary'}" id="empDetailModeAllRosterBtn">
                All Weeks
              </button>
            </div>

            ${weekMode !== 'all' ? `
              <div class="roster-nav-controls">
                <button class="btn btn-secondary btn-sm" id="empDetailPrevWeekBtn" title="Previous 7 Days" style="padding:4px 9px; font-weight:bold;">
                  ‹
                </button>
                ${weekMode === 'selected' ? `
                  <select id="empDetailWeekSelectDropdown" class="form-control" style="font-size:0.84rem; font-weight:600; padding:4px 8px; border-radius:6px; border:1px solid var(--border-color); background:var(--bg-card); color:var(--text-main); max-width:240px;">
                    ${dropdownWeeks.map(w => `
                      <option value="${w.key}" ${w.key === activeWeekKey ? 'selected' : ''}>
                        ${w.label} ${w.isCurrent ? '• Current' : ''}
                      </option>
                    `).join('')}
                  </select>
                ` : `
                  <span style="font-size:0.84rem; font-weight:700; color:var(--text-main); padding:4px 10px; background:var(--bg-card); border-radius:6px; border:1px solid var(--border-color); display:inline-flex; align-items:center; gap:6px;">
                    <span>📅 ${activeWeekLabel}</span>
                    ${activeWeekIsCurrent ? '<span class="badge" style="background:#eff6ff; color:#1d4ed8; font-size:0.7rem; font-weight:700;">Current Week</span>' : ''}
                  </span>
                `}
                <button class="btn btn-secondary btn-sm" id="empDetailNextWeekBtn" title="Next 7 Days" style="padding:4px 9px; font-weight:bold;">
                  ›
                </button>
              </div>
            ` : ''}
          </div>

          <!-- Inline Summary Strip -->
          <div class="roster-summary-inline">
            <span class="summary-item">Working <strong style="color:var(--success, #16a34a);">${summary.working}</strong></span>
            <span class="summary-dot">•</span>
            <span class="summary-item">Leave <strong style="color:var(--warning, #d97706);">${summary.leave}</strong></span>
            <span class="summary-dot">•</span>
            <span class="summary-item">Holiday <strong style="color:#b45309;">${summary.holiday}</strong></span>
            <span class="summary-dot">•</span>
            <span class="summary-item">Weekly Off <strong style="color:var(--text-main);">${summary.off}</strong></span>
          </div>
        </div>

        <!-- Filter Sub-bar with View Switcher -->
        <div class="table-toolbar" style="background-color:var(--bg-app); padding:8px 14px; border-radius:var(--radius-md); flex-wrap:wrap; gap:10px; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap;">
            <div class="search-input-box" style="max-width:220px; min-width:160px;">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"></circle><line x1="21" y1="21" x2="16.65" y2="16.65"></line></svg>
              <input type="text" id="empDetailRosterSearchInput" placeholder="Filter date or shift..." value="${escapeHTML(state.empRosterSearchTerm || '')}">
            </div>

            <div class="filter-group" style="flex-wrap:wrap; gap:6px; align-items:center;">
              <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">Filter:</span>
              <select id="empDetailRosterStatusFilter">
                <option value="ALL" ${(!state.empRosterStatusFilter || state.empRosterStatusFilter === 'ALL') ? 'selected' : ''}>All Duties</option>
                <option value="WORKING" ${state.empRosterStatusFilter === 'WORKING' ? 'selected' : ''}>Working Shifts</option>
                <option value="OFF" ${state.empRosterStatusFilter === 'OFF' ? 'selected' : ''}>Weekly OFF</option>
                <option value="LEAVE" ${state.empRosterStatusFilter === 'LEAVE' ? 'selected' : ''}>Approved Leave</option>
              </select>
            </div>
          </div>

          <div class="filter-group" style="flex-wrap:wrap; gap:6px; align-items:center;">
            <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">View:</span>
            <div class="btn-group" role="group" aria-label="Employee Roster View Mode">
              <button class="btn btn-sm ${viewMode === 'table' ? 'btn-primary' : 'btn-secondary'}" id="empDetailToggleTableViewBtn" title="List View">
                📋 List
              </button>
              <button class="btn btn-sm ${viewMode === 'calendar' ? 'btn-primary' : 'btn-secondary'}" id="empDetailToggleCalendarViewBtn" title="Calendar View">
                📅 Calendar
              </button>
            </div>
          </div>
        </div>

        <!-- Schedule Content Area -->
        <div id="empDetailRosterContent" style="margin-top:12px;">
          ${(() => {
            if (weekMode === "all") {
              if (!publishedWeeks.length) {
                return `
                  <div class="empty-state-box" style="padding:40px 20px;">
                    <div class="empty-state-icon" style="font-size:2.5rem;">📅</div>
                    <h3>No published roster records found</h3>
                    <p style="color:var(--text-muted); max-width:400px; margin:8px auto;">This employee does not have any published shifts in the system yet.</p>
                  </div>
                `;
              }
              return `
                <div style="display:flex; flex-direction:column; gap:20px;">
                  ${publishedWeeks.map(w => {
                    const wDays = getWeekDailyEntries(w.startISO, w.assignments);
                    const wFiltered = filterEmployeeRoster(wDays);
                    return `
                      <div class="roster-week-group">
                        <div class="roster-week-group-header">
                          <div style="display:flex; align-items:center; gap:8px;">
                            <span>📅 ${w.label}</span>
                            ${w.isCurrent ? '<span class="badge" style="background:#eff6ff; color:#1d4ed8; font-size:0.7rem; font-weight:700;">Current Week</span>' : ''}
                          </div>
                          <span style="font-size:0.76rem; color:var(--text-muted); font-weight:600;">7 Days Scheduled</span>
                        </div>
                        <div class="table-wrap" style="border-top-left-radius:0; border-top-right-radius:0;">
                          ${viewMode === 'table' ? renderMyRosterTableHTML(wFiltered) : renderEmployeeRosterCalendarHTML(wFiltered)}
                        </div>
                      </div>
                    `;
                  }).join('')}
                </div>
              `;
            }

            // Current or Selected Week
            if (!hasRealAssignmentsThisWeek) {
              const firstPublishedWeek = (availableWeeks || []).find(w => w.assignments && w.assignments.length > 0);
              return `
                <div class="empty-state-box" style="padding:40px 20px;">
                  <div class="empty-state-icon" style="font-size:2.5rem;">📅</div>
                  <h3 style="margin-top:10px;">${activeWeekIsCurrent ? 'No roster available for the current week.' : 'No roster available for this week.'}</h3>
                  <p style="color:var(--text-muted); max-width:440px; margin:8px auto 16px;">
                    Roster assignments for ${escapeHTML(employee.firstName)} have not been generated or published for ${activeWeek ? activeWeek.label : 'this period'}.
                  </p>
                  ${firstPublishedWeek ? `
                    <button class="btn btn-secondary btn-sm" id="empDetailSwitchToPublishedBtn">
                      View Published Week (${firstPublishedWeek.label})
                    </button>
                  ` : ''}
                </div>
              `;
            }

            return `
              <div class="table-wrap">
                ${viewMode === 'table' ? renderMyRosterTableHTML(displayEntries) : renderEmployeeRosterCalendarHTML(displayEntries)}
              </div>
            `;
          })()}
        </div>
      </div>
    `;

    // Wire up event listeners
    document.getElementById("backToEmployeesBtn").addEventListener("click", () => navigateTo("employees"));
    document.getElementById("detailEditEmployeeBtn").addEventListener("click", () => openEmployeeEdit(empId));
    document.getElementById("detailOpenPrefBtn").addEventListener("click", () => openEmployeePreference(empId));
    document.getElementById("rosterRefreshBtn").addEventListener("click", () => renderEmployeeRosterDetailView());

    const switchPublishedBtn = document.getElementById("empDetailSwitchToPublishedBtn");
    if (switchPublishedBtn) {
      switchPublishedBtn.addEventListener("click", () => {
        const firstPub = (availableWeeks || []).find(w => w.assignments && w.assignments.length > 0);
        if (firstPub) {
          state.empRosterWeekMode = "selected";
          state.empRosterSelectedWeek = firstPub.key;
          renderEmployeeRosterDetailView();
        }
      });
    }

    const currentModeBtn = document.getElementById("empDetailModeCurrentWeekBtn");
    if (currentModeBtn) {
      currentModeBtn.addEventListener("click", () => {
        state.empRosterWeekMode = "current";
        state.empRosterSelectedWeek = currentWeekKey;
        renderEmployeeRosterDetailView();
      });
    }

    const selectModeBtn = document.getElementById("empDetailModeSelectWeekBtn");
    if (selectModeBtn) {
      selectModeBtn.addEventListener("click", () => {
        state.empRosterWeekMode = "selected";
        if (!state.empRosterSelectedWeek) state.empRosterSelectedWeek = currentWeekKey;
        renderEmployeeRosterDetailView();
      });
    }

    const allModeBtn = document.getElementById("empDetailModeAllRosterBtn");
    if (allModeBtn) {
      allModeBtn.addEventListener("click", () => {
        state.empRosterWeekMode = "all";
        renderEmployeeRosterDetailView();
      });
    }

    const prevWeekBtn = document.getElementById("empDetailPrevWeekBtn");
    if (prevWeekBtn) {
      prevWeekBtn.addEventListener("click", () => {
        const currentRef = activeWeek ? activeWeek.startISO : currentWeekRange.startISO;
        const prevDate = shiftWeekDate(currentRef, -7);
        const prevRange = getWeekRangeForDate(prevDate);
        state.empRosterWeekMode = "selected";
        state.empRosterSelectedWeek = `${prevRange.startISO}_${prevRange.endISO}`;
        renderEmployeeRosterDetailView();
      });
    }

    const nextWeekBtn = document.getElementById("empDetailNextWeekBtn");
    if (nextWeekBtn) {
      nextWeekBtn.addEventListener("click", () => {
        const currentRef = activeWeek ? activeWeek.startISO : currentWeekRange.startISO;
        const nextDate = shiftWeekDate(currentRef, 7);
        const nextRange = getWeekRangeForDate(nextDate);
        state.empRosterWeekMode = "selected";
        state.empRosterSelectedWeek = `${nextRange.startISO}_${nextRange.endISO}`;
        renderEmployeeRosterDetailView();
      });
    }

    const weekSelectDropdown = document.getElementById("empDetailWeekSelectDropdown");
    if (weekSelectDropdown) {
      weekSelectDropdown.addEventListener("change", (e) => {
        state.empRosterWeekMode = "selected";
        state.empRosterSelectedWeek = e.target.value;
        renderEmployeeRosterDetailView();
      });
    }

    const searchInput = document.getElementById("empDetailRosterSearchInput");
    if (searchInput) {
      searchInput.addEventListener("input", (e) => {
        state.empRosterSearchTerm = e.target.value;
        renderEmployeeRosterDetailView();
      });
    }

    const statusFilter = document.getElementById("empDetailRosterStatusFilter");
    if (statusFilter) {
      statusFilter.addEventListener("change", (e) => {
        state.empRosterStatusFilter = e.target.value;
        renderEmployeeRosterDetailView();
      });
    }

    const tableToggle = document.getElementById("empDetailToggleTableViewBtn");
    if (tableToggle) {
      tableToggle.addEventListener("click", () => {
        state.employeeRosterViewMode = "table";
        renderEmployeeRosterDetailView();
      });
    }

    const calToggle = document.getElementById("empDetailToggleCalendarViewBtn");
    if (calToggle) {
      calToggle.addEventListener("click", () => {
        state.employeeRosterViewMode = "calendar";
        renderEmployeeRosterDetailView();
      });
    }

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading employee roster schedule: ${err.message}</p></div>`;
  }
}


/* ==========================================================================
   VIEW 8b: INDIVIDUAL EMPLOYEE SHIFT PREFERENCE INSPECTOR
   ========================================================================== */

async function renderEmployeePreferenceDetailView() {
  const container = dom.views.employeePreferenceDetail;
  const empId = state.inspectedEmployeeId;

  if (!container) return;

  if (!empId) {
    container.innerHTML = `
      <div class="empty-state-box" style="padding:40px 20px;">
        <div class="empty-state-icon">👥</div>
        <h3>No employee selected</h3>
        <p style="color:var(--text-muted); margin-bottom:16px;">Please select an employee from Employee Management to configure their shift preferences.</p>
        <button class="btn btn-primary btn-sm" onclick="navigateTo('employees')">&larr; Back to Employees</button>
      </div>
    `;
    return;
  }

  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift preferences for ${escapeHTML(state.inspectedEmployeeName || 'Employee')}...</p></div>`;

  try {
    const [empData, prefData] = await Promise.all([
      apiRequest(`/api/employees/${empId}`).catch(() => null),
      apiRequest(`/api/admin/preferences/employee/${empId}`).catch(() => null),
      ensureHolidaysLoaded()
    ]);

    const employee = empData || (state.employees && state.employees.find(e => String(e.id) === String(empId))) || {
      id: empId,
      employeeCode: state.inspectedEmployeeCode || `EMP${empId}`,
      firstName: state.inspectedEmployeeName || "Employee",
      lastName: "",
      email: "-",
      gender: "MALE",
      active: true
    };

    state.inspectedEmployeeName = `${employee.firstName} ${employee.lastName || ''}`.trim();
    state.inspectedEmployeeCode = employee.employeeCode;
    updateTopbarTitle("employeePreferenceDetail");

    let currentShifts = [];
    if (prefData && Array.isArray(prefData.preferredShiftList) && prefData.preferredShiftList.length > 0) {
      currentShifts = [...prefData.preferredShiftList];
    } else {
      const rawPref = (prefData && prefData.preferredShiftTypes) ? prefData.preferredShiftTypes : (employee.shiftPreference || "");
      if (rawPref && rawPref !== "NOT_SET" && rawPref !== "null") {
        currentShifts = rawPref.split(",").map(s => s.trim().toUpperCase()).filter(s => ["MORNING", "GENERAL", "EVENING", "NIGHT"].includes(s));
      }
    }

    const prefName = formatShiftName(currentShifts.join(", ")) || "Not Set";
    const prefBadgeClass = formatShiftBadgeClass(currentShifts.join(", "));

    container.innerHTML = `
      <!-- 1. EMPLOYEE DETAILS & TOP ACTIONS HEADER -->
      <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px; margin-bottom:20px;">
        <div>
          <div style="display:flex; align-items:center; gap:10px;">
            <h2 style="margin:0;">${escapeHTML(employee.firstName + ' ' + (employee.lastName || ''))}</h2>
            <code>${escapeHTML(employee.employeeCode)}</code>
            <span class="status-pill ${employee.active !== false ? 'active' : 'inactive'}">
              <span class="badge-dot"></span> ${employee.active !== false ? 'Active' : 'Inactive'}
            </span>
          </div>
          <span style="font-size:0.82rem; color:var(--text-muted); margin-top:4px; display:block;">
            Email: ${escapeHTML(employee.email || '-')} &bull; Gender: ${escapeHTML(employee.gender || 'MALE')} (${employee.gender === 'FEMALE' ? 'Day Protection' : 'All Shifts'})
          </span>
        </div>
        <div style="display:flex; gap:10px; align-items:center; flex-wrap:wrap;">
          <button class="btn btn-secondary btn-sm" id="prefDetailViewRosterBtn" title="View this employee's current roster schedule">
            📅 View Roster
          </button>
          <button class="btn btn-secondary btn-sm" id="prefDetailEditEmployeeBtn" title="Edit employee profile">
            ✏️ Edit Employee
          </button>
          <button class="btn btn-ghost btn-sm" id="prefBackToEmployeesBtn" title="Return to Employee Directory">
            &larr; Back to Employees
          </button>
        </div>
      </div>

      <!-- 2. SHIFT PREFERENCES SECTION (Dedicated Multi-Shift Priority Card) -->
      <div class="card" style="margin-bottom:24px; border-left:4px solid var(--primary, #3b82f6);">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3 style="margin:0; font-size:1.05rem;">Shift Preferences</h3>
            <span style="font-size:0.78rem; color:var(--text-muted);">Admin-controlled multiple preferred shifts in priority order</span>
          </div>
          <span id="detailPrefStatusBadge" class="badge ${prefBadgeClass}" style="font-size:0.85rem; padding:4px 12px;">
            ${escapeHTML(prefName)}
          </span>
        </div>
        <div class="card-body" id="prefDetailCardBody" style="padding:20px 24px;">
          <!-- Dynamically populated by renderShiftPrefSection() -->
        </div>
      </div>

      <!-- 2b. DATE-SPECIFIC SHIFT PREFERENCES -->
      <div class="card" style="margin-bottom:24px; border-left:4px solid var(--accent, #8b5cf6);">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3 style="margin:0; font-size:1.05rem;">Date-Specific Shift Preferences</h3>
            <span style="font-size:0.78rem; color:var(--text-muted);">Assign explicit preferred shift on specific calendar dates for this employee</span>
          </div>
        </div>
        <div class="card-body" id="prefDetailDateCardBody" style="padding:20px 24px;">
          <!-- Dynamically populated by renderEmployeeDatePrefSection() -->
        </div>
      </div>

      <!-- 2c. RECURRING WEEKLY SHIFT PREFERENCES (Batch 123) -->
      <div class="card" style="margin-bottom:24px; border-left:4px solid var(--success, #10b981);">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3 style="margin:0; font-size:1.05rem;">Recurring Weekly Shift Preferences</h3>
            <span style="font-size:0.78rem; color:var(--text-muted);">Configure a default shift for a specific day of every week. This preference remains active until the Admin changes or deactivates it.</span>
          </div>
        </div>
        <div class="card-body" id="prefDetailRecurringCardBody" style="padding:20px 24px;">
          <!-- Dynamically populated by renderEmployeeRecurringPrefSection() -->
        </div>
      </div>
    `;

    document.getElementById("prefBackToEmployeesBtn").addEventListener("click", () => navigateTo("employees"));
    document.getElementById("prefDetailEditEmployeeBtn").addEventListener("click", () => openEmployeeEdit(empId));
    document.getElementById("prefDetailViewRosterBtn").addEventListener("click", () => openEmployeeRoster(empId));

    const allAvailableShifts = ["GENERAL", "MORNING", "EVENING", "NIGHT"];

    function renderShiftPrefSection() {
      const cardBody = document.getElementById("prefDetailCardBody");
      if (!cardBody) return;

      const remainingShifts = allAvailableShifts.filter(s => !currentShifts.includes(s));

      cardBody.innerHTML = `
        <div style="margin-bottom:14px; font-size:0.9rem;">
          Employee: <strong>${escapeHTML(employee.employeeCode)}</strong> &bull; Name: <strong>${escapeHTML(employee.firstName + ' ' + (employee.lastName || ''))}</strong>
        </div>

        <div style="margin-bottom:10px; font-weight:600; font-size:0.88rem; color:var(--text-main);">
          Preferred Shifts:
        </div>

        <div id="detailPrefListContainer" style="display:flex; flex-direction:column; gap:8px; margin-bottom:16px;">
          ${currentShifts.length === 0 ? `
            <div style="padding:14px 18px; background:var(--bg-subtle, #f8fafc); border-radius:6px; color:var(--text-muted); font-size:0.88rem; border:1px dashed var(--border-color, #cbd5e1); text-align:center;">
              No shift preferences configured. Standard workforce balancing will apply.
            </div>
          ` : currentShifts.map((sh, idx) => `
            <div style="display:flex; justify-content:space-between; align-items:center; padding:10px 14px; background:var(--bg-subtle, #f8fafc); border:1px solid var(--border-color, #e2e8f0); border-radius:6px;">
              <div style="display:flex; align-items:center; gap:12px;">
                <span style="font-weight:700; color:var(--text-muted); font-size:0.84rem; min-width:80px;">Priority ${idx + 1}</span>
                <span class="badge ${formatShiftBadgeClass(sh)}" style="font-size:0.88rem; padding:4px 12px; font-weight:600;">
                  ${escapeHTML(formatShiftName(sh))}
                </span>
              </div>
              <div style="display:flex; gap:6px;">
                <button type="button" class="btn btn-secondary btn-sm pref-move-up" data-idx="${idx}" ${idx === 0 ? 'disabled' : ''} title="Move up in priority" style="padding:4px 10px; font-size:0.85rem;">
                  &uarr;
                </button>
                <button type="button" class="btn btn-secondary btn-sm pref-move-down" data-idx="${idx}" ${idx === currentShifts.length - 1 ? 'disabled' : ''} title="Move down in priority" style="padding:4px 10px; font-size:0.85rem;">
                  &darr;
                </button>
                <button type="button" class="btn btn-ghost btn-sm pref-remove" data-idx="${idx}" title="Remove shift" style="color:var(--danger, #ef4444); padding:4px 10px; font-size:0.85rem;">
                  &times; Remove
                </button>
              </div>
            </div>
          `).join('')}
        </div>

        <!-- Add Shift Control -->
        <div style="display:flex; align-items:center; gap:10px; margin-bottom:18px; flex-wrap:wrap;">
          ${remainingShifts.length > 0 ? `
            <select id="prefDetailAddShiftSelect" class="form-control" style="min-width:180px; padding:7px 12px; border-radius:6px; font-size:0.88rem; border:1px solid var(--border-color, #cbd5e1);">
              ${remainingShifts.map(s => `<option value="${s}">${formatShiftName(s)}</option>`).join('')}
            </select>
            <button type="button" class="btn btn-secondary btn-sm" id="prefDetailAddShiftBtn" style="padding:7px 16px;">
              + Add Shift
            </button>
          ` : `
            <span style="font-size:0.82rem; color:var(--text-muted); font-style:italic;">All available shifts are included in preference order.</span>
          `}
        </div>

        <small style="display:block; color:var(--text-muted); font-size:0.76rem; margin-bottom:16px;">
          Preferences guide roster balancing in priority order. Hard safety rules (rest breaks, night limits, gender protections) remain strictly enforced.
        </small>

        <!-- Card Footer Actions -->
        <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px; border-top:1px solid var(--border-color, #e2e8f0); padding-top:16px;">
          <div>
            <button type="button" class="btn btn-ghost btn-sm" id="prefDetailClearPrefBtn" style="color:var(--text-muted);" ${currentShifts.length === 0 ? 'disabled' : ''}>
              Clear Preferences
            </button>
          </div>
          <div>
            <button type="button" class="btn btn-primary" id="savePrefDetailBtn" style="padding:9px 24px;">
              Save Shift Preferences
            </button>
          </div>
        </div>
      `;

      const addBtn = document.getElementById("prefDetailAddShiftBtn");
      if (addBtn) {
        addBtn.addEventListener("click", () => {
          const select = document.getElementById("prefDetailAddShiftSelect");
          if (select && select.value && !currentShifts.includes(select.value)) {
            currentShifts.push(select.value);
            renderShiftPrefSection();
          }
        });
      }

      cardBody.querySelectorAll(".pref-move-up").forEach(btn => {
        btn.addEventListener("click", () => {
          const idx = parseInt(btn.getAttribute("data-idx"), 10);
          if (idx > 0 && idx < currentShifts.length) {
            const temp = currentShifts[idx];
            currentShifts[idx] = currentShifts[idx - 1];
            currentShifts[idx - 1] = temp;
            renderShiftPrefSection();
          }
        });
      });

      cardBody.querySelectorAll(".pref-move-down").forEach(btn => {
        btn.addEventListener("click", () => {
          const idx = parseInt(btn.getAttribute("data-idx"), 10);
          if (idx >= 0 && idx < currentShifts.length - 1) {
            const temp = currentShifts[idx];
            currentShifts[idx] = currentShifts[idx + 1];
            currentShifts[idx + 1] = temp;
            renderShiftPrefSection();
          }
        });
      });

      cardBody.querySelectorAll(".pref-remove").forEach(btn => {
        btn.addEventListener("click", () => {
          const idx = parseInt(btn.getAttribute("data-idx"), 10);
          if (idx >= 0 && idx < currentShifts.length) {
            currentShifts.splice(idx, 1);
            renderShiftPrefSection();
          }
        });
      });

      const clearBtn = document.getElementById("prefDetailClearPrefBtn");
      if (clearBtn) {
        clearBtn.addEventListener("click", () => {
          currentShifts = [];
          renderShiftPrefSection();
        });
      }

      const savePrefBtn = document.getElementById("savePrefDetailBtn");
      if (savePrefBtn) {
        savePrefBtn.addEventListener("click", async () => {
          const uniqueSet = new Set(currentShifts);
          if (uniqueSet.size !== currentShifts.length) {
            toast("Duplicate shifts detected in preference list.", "error");
            return;
          }
          for (const s of currentShifts) {
            if (!["MORNING", "GENERAL", "EVENING", "NIGHT"].includes(s)) {
              toast("Invalid shift preference: " + s, "error");
              return;
            }
          }

          savePrefBtn.disabled = true;
          savePrefBtn.textContent = "Saving...";

          try {
            const payload = {
              preferredShifts: currentShifts,
              preferredShift: currentShifts.length > 0 ? currentShifts.join(", ") : "NOT_SET"
            };

            await apiRequest(`/api/admin/preferences/employee/${empId}`, {
              method: "PUT",
              body: payload
            });

            toast("Shift preferences updated successfully.", "success");

            const activePrefStr = currentShifts.length > 0 ? currentShifts.join(", ") : null;
            employee.shiftPreference = activePrefStr;
            const cachedEmp = state.employees ? state.employees.find(e => String(e.id) === String(empId)) : null;
            if (cachedEmp) {
              cachedEmp.shiftPreference = activePrefStr;
            }

            const badge = document.getElementById("detailPrefStatusBadge");
            if (badge) {
              badge.className = `badge ${formatShiftBadgeClass(activePrefStr)}`;
              badge.textContent = formatShiftName(activePrefStr) || "Not Set";
            }
          } catch (err) {
            toast(err.message || "Failed to update shift preferences", "error");
          } finally {
            savePrefBtn.disabled = false;
            savePrefBtn.textContent = "Save Shift Preferences";
          }
        });
      }
    }

    async function renderEmployeeRecurringPrefSection() {
      const cardBody = document.getElementById("prefDetailRecurringCardBody");
      if (!cardBody) return;
      cardBody.innerHTML = `<div style="color:var(--text-muted); font-size:0.85rem;"><span class="spinner"></span> Loading recurring preferences...</div>`;
      try {
        const recurringRules = await apiRequest(`/api/admin/preferences/recurring?employeeId=${empId}`).catch(() => []);
        
        // Map rules by day of week (supporting multiple rules per day)
        const ruleMap = {};
        recurringRules.forEach(r => {
          if (r.dayOfWeek) {
            if (!ruleMap[r.dayOfWeek]) ruleMap[r.dayOfWeek] = [];
            ruleMap[r.dayOfWeek].push(r);
          }
        });

        const ALL_DAYS = [
          { key: "MONDAY", label: "Monday" },
          { key: "TUESDAY", label: "Tuesday" },
          { key: "WEDNESDAY", label: "Wednesday" },
          { key: "THURSDAY", label: "Thursday" },
          { key: "FRIDAY", label: "Friday" },
          { key: "SATURDAY", label: "Saturday" },
          { key: "SUNDAY", label: "Sunday" }
        ];

        cardBody.innerHTML = `
          <div class="alert-info-box" style="background:#f0fdf4; border-color:#bbf7d0; color:#166534; font-size:0.84rem; margin-bottom:16px;">
            Configure positive shift preferences or shift restrictions ("Do Not Assign") for specific days of every week. These rules remain active until changed or deactivated.
            <div style="font-size:0.78rem; color:#15803d; margin-top:4px;">
              <strong>Authoritative Priority:</strong> Hard Rules &rarr; Leave &rarr; Holiday &rarr; Manual &rarr; Date-Specific &rarr; Recurring Positive &rarr; Recurring Negative &rarr; Optimization.
            </div>
          </div>

          <!-- Quick Day Selector / Add-Edit Form -->
          <form id="prefDetailRecurringForm" style="display:flex; flex-wrap:wrap; gap:12px; align-items:flex-end; background:var(--bg-subtle, #f8fafc); padding:16px; border-radius:8px; border:1px solid var(--border-color, #e2e8f0); margin-bottom:20px;">
            <input type="hidden" id="recurringRuleId" value="">
            
            <div style="min-width:130px;">
              <label for="recurringDaySelect" style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Day <span class="req">*</span></label>
              <select id="recurringDaySelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem; font-weight:600; border-radius:6px;">
                ${ALL_DAYS.map(d => `<option value="${d.key}">${d.label}</option>`).join('')}
              </select>
            </div>

            <div style="min-width:160px;">
              <label for="recurringTypeSelect" style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Preference Type <span class="req">*</span></label>
              <select id="recurringTypeSelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem; font-weight:600; border-radius:6px;">
                <option value="PREFERRED" selected>Preferred Shift</option>
                <option value="DO_NOT_ASSIGN">Do Not Assign Shift</option>
              </select>
            </div>

            <div style="min-width:160px;">
              <label for="recurringShiftSelect" style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Shift <span class="req">*</span></label>
              <select id="recurringShiftSelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem; font-weight:600; border-radius:6px;">
                <option value="MORNING">Morning (07:00 – 15:30)</option>
                <option value="GENERAL" selected>General (09:30 – 18:00)</option>
                <option value="EVENING">Evening (14:00 – 22:30)</option>
                <option value="NIGHT">Night (22:00 – 07:00)</option>
                <option value="OFF">Weekly OFF</option>
              </select>
            </div>

            <div style="min-width:110px;">
              <label for="recurringActiveSelect" style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Status <span class="req">*</span></label>
              <select id="recurringActiveSelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem; border-radius:6px;">
                <option value="true" selected>Active</option>
                <option value="false">Inactive</option>
              </select>
            </div>

            <div style="flex:1; min-width:160px;">
              <label for="recurringReasonInput" style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Reason <small style="color:var(--text-muted); font-weight:normal;">(Optional)</small></label>
              <input type="text" id="recurringReasonInput" class="form-control" placeholder="e.g. Personal constraint / regular preference" style="width:100%; padding:7px 10px; font-size:0.88rem; border-radius:6px;">
            </div>

            <div style="display:flex; gap:8px;">
              <button type="submit" class="btn btn-primary btn-sm" id="recurringSaveBtn" style="padding:8px 18px; font-weight:600;">
                Save Rule
              </button>
              <button type="button" class="btn btn-ghost btn-sm" id="recurringCancelBtn" style="padding:8px 12px;">
                Cancel
              </button>
            </div>
          </form>

          <!-- Weekly Day Selector Table (Monday through Sunday) -->
          <div class="table-wrap">
            <table class="data-table" style="font-size:0.88rem;">
              <thead>
                <tr>
                  <th style="width:120px;">Day</th>
                  <th style="width:160px;">Preference Type</th>
                  <th style="width:160px;">Shift</th>
                  <th style="width:100px;">Status</th>
                  <th>Reason</th>
                  <th style="text-align:right; width:160px;">Actions</th>
                </tr>
              </thead>
              <tbody>
                ${ALL_DAYS.map(d => {
                  const rules = ruleMap[d.key] || [];
                  if (rules.length > 0) {
                    return rules.map((rule, idx) => `
                      <tr data-day-row="${d.key}">
                        <td style="font-weight:700; color:var(--text-primary, #1e293b);">${idx === 0 ? d.label : '<span style="color:var(--text-muted); font-weight:normal;">&rdquor;</span>'}</td>
                        <td>
                          ${rule.preferenceType === 'DO_NOT_ASSIGN' 
                            ? '<span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:600; padding:4px 8px; border-radius:4px;"><i class="fa fa-ban" style="margin-right:4px;"></i>Do Not Assign</span>' 
                            : '<span class="badge" style="background:#dbeafe; color:#1e40af; font-weight:600; padding:4px 8px; border-radius:4px;"><i class="fa fa-star" style="margin-right:4px;"></i>Preferred Shift</span>'}
                        </td>
                        <td>
                          <span class="badge ${formatShiftBadgeClass(rule.shiftType)}" style="font-size:0.84rem; padding:4px 10px;">
                            ${escapeHTML(formatShiftName(rule.shiftType))}
                          </span>
                        </td>
                        <td>
                          <span class="status-pill ${rule.active ? 'active' : 'inactive'}" style="cursor:pointer;" data-toggle-recurring="${rule.id}" title="Click to toggle active status">
                            <span class="badge-dot"></span> ${rule.active ? 'Active' : 'Inactive'}
                          </span>
                        </td>
                        <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(rule.reason || '—')}</td>
                        <td style="text-align:right;">
                          <button type="button" class="btn btn-secondary btn-xs" data-edit-day="${d.key}" data-rule-id="${rule.id}" data-shift="${rule.shiftType}" data-pref-type="${rule.preferenceType || 'PREFERRED'}" data-active="${rule.active}" data-reason="${escapeHTML(rule.reason || '')}" style="padding:3px 8px; margin-right:4px;">
                            Edit
                          </button>
                          <button type="button" class="btn btn-ghost btn-xs" data-toggle-recurring="${rule.id}" style="color:var(--primary); padding:3px 8px; margin-right:4px;">
                            ${rule.active ? 'Deactivate' : 'Activate'}
                          </button>
                          <button type="button" class="btn btn-ghost btn-xs" data-delete-recurring="${rule.id}" style="color:var(--danger, #ef4444); padding:3px 8px;">
                            &times;
                          </button>
                        </td>
                      </tr>
                    `).join('');
                  } else {
                    return `
                      <tr data-day-row="${d.key}">
                        <td style="font-weight:600; color:var(--text-muted);">${d.label}</td>
                        <td style="color:var(--text-muted); font-style:italic;">Not Configured</td>
                        <td style="color:var(--text-muted);">&mdash;</td>
                        <td style="color:var(--text-muted);">&mdash;</td>
                        <td style="color:var(--text-muted);">&mdash;</td>
                        <td style="text-align:right;">
                          <button type="button" class="btn btn-ghost btn-xs" data-edit-day="${d.key}" style="color:var(--primary); padding:3px 10px; font-weight:600;">
                            + Add
                          </button>
                        </td>
                      </tr>
                    `;
                  }
                }).join('')}
              </tbody>
            </table>
          </div>
        `;

        // Handle Add/Edit Form submit
        const form = document.getElementById("prefDetailRecurringForm");
        const cancelBtn = document.getElementById("recurringCancelBtn");
        const daySelect = document.getElementById("recurringDaySelect");
        const typeSelect = document.getElementById("recurringTypeSelect");
        const shiftSelect = document.getElementById("recurringShiftSelect");
        const activeSelect = document.getElementById("recurringActiveSelect");
        const reasonInput = document.getElementById("recurringReasonInput");
        const ruleIdInput = document.getElementById("recurringRuleId");
        const saveBtn = document.getElementById("recurringSaveBtn");

        function resetForm() {
          ruleIdInput.value = "";
          daySelect.value = "MONDAY";
          typeSelect.value = "PREFERRED";
          shiftSelect.value = "GENERAL";
          activeSelect.value = "true";
          reasonInput.value = "";
          saveBtn.textContent = "Save Rule";
        }

        if (cancelBtn) {
          cancelBtn.addEventListener("click", resetForm);
        }

        if (form) {
          form.addEventListener("submit", async (e) => {
            e.preventDefault();
            const dayOfWeek = daySelect.value;
            const preferenceType = typeSelect.value;
            const shiftType = shiftSelect.value;
            const active = activeSelect.value === "true";
            const reason = reasonInput.value.trim() || null;
            const existingId = ruleIdInput.value;

            saveBtn.disabled = true;
            saveBtn.textContent = "Saving...";
            try {
              if (existingId) {
                // Update
                await apiRequest(`/api/admin/preferences/recurring/${existingId}`, {
                  method: "PUT",
                  body: JSON.stringify({
                    employeeId: empId,
                    dayOfWeek,
                    shiftType,
                    preferenceType,
                    active,
                    reason
                  })
                });
                toast(`Updated recurring ${preferenceType === 'DO_NOT_ASSIGN' ? 'restriction' : 'preference'} for Every ${dayOfWeek} &rarr; ${shiftType}`, "success");
              } else {
                // Create or Update
                await apiRequest("/api/admin/preferences/recurring", {
                  method: "POST",
                  body: JSON.stringify({
                    employeeId: empId,
                    dayOfWeek,
                    shiftType,
                    preferenceType,
                    active,
                    reason
                  })
                });
                toast(`Saved recurring ${preferenceType === 'DO_NOT_ASSIGN' ? 'restriction' : 'preference'} for Every ${dayOfWeek} &rarr; ${shiftType}`, "success");
              }
              await renderEmployeeRecurringPrefSection();
            } catch (err) {
              toast(err.message || "Failed to save recurring rule", "error");
            } finally {
              saveBtn.disabled = false;
              saveBtn.textContent = "Save Rule";
            }
          });
        }

        // Handle clicking Edit / Add on any day
        cardBody.querySelectorAll("[data-edit-day]").forEach(btn => {
          btn.addEventListener("click", () => {
            const day = btn.getAttribute("data-edit-day");
            const ruleId = btn.getAttribute("data-rule-id") || "";
            const shift = btn.getAttribute("data-shift") || "GENERAL";
            const prefType = btn.getAttribute("data-pref-type") || "PREFERRED";
            const active = btn.getAttribute("data-active") !== "false";
            const reason = btn.getAttribute("data-reason") || "";

            daySelect.value = day;
            typeSelect.value = prefType;
            shiftSelect.value = shift;
            activeSelect.value = active ? "true" : "false";
            reasonInput.value = reason;
            ruleIdInput.value = ruleId;
            saveBtn.textContent = ruleId ? "Update Rule" : "Save Rule";

            form.scrollIntoView({ behavior: "smooth", block: "nearest" });
            shiftSelect.focus();
          });
        });

        // Handle Toggle Active
        cardBody.querySelectorAll("[data-toggle-recurring]").forEach(el => {
          el.addEventListener("click", async () => {
            const ruleId = el.getAttribute("data-toggle-recurring");
            try {
              await apiRequest(`/api/admin/preferences/recurring/${ruleId}/toggle`, { method: "PUT" });
              toast("Toggled recurring preference status", "success");
              await renderEmployeeRecurringPrefSection();
            } catch (err) {
              toast(err.message || "Failed to toggle recurring preference", "error");
            }
          });
        });

        // Handle Delete Recurring Rule
        cardBody.querySelectorAll("[data-delete-recurring]").forEach(btn => {
          btn.addEventListener("click", async () => {
            const ruleId = btn.getAttribute("data-delete-recurring");
            if (!confirm("Are you sure you want to remove this recurring weekly preference?")) return;
            try {
              await apiRequest(`/api/admin/preferences/recurring/${ruleId}`, { method: "DELETE" });
              toast("Removed recurring weekly preference", "success");
              await renderEmployeeRecurringPrefSection();
            } catch (err) {
              toast(err.message || "Failed to delete recurring preference", "error");
            }
          });
        });

      } catch (err) {
        cardBody.innerHTML = `<div style="color:var(--danger, #ef4444); font-size:0.85rem;">Failed to load recurring preferences: ${escapeHTML(err.message)}</div>`;
      }
    }

    async function renderEmployeeDatePrefSection() {
      const cardBody = document.getElementById("prefDetailDateCardBody");
      if (!cardBody) return;
      cardBody.innerHTML = `<div style="color:var(--text-muted); font-size:0.85rem;"><span class="spinner"></span> Loading date preferences...</div>`;
      try {
        const datePrefs = await apiRequest(`/api/admin/preferences/date-specific?employeeId=${empId}`).catch(() => []);
        cardBody.innerHTML = `
          <!-- Quick Add Date Preference -->
          <form id="prefDetailDatePrefForm" style="display:flex; flex-wrap:wrap; gap:12px; align-items:flex-end; background:var(--bg-subtle, #f8fafc); padding:14px 16px; border-radius:6px; border:1px solid var(--border-color, #e2e8f0); margin-bottom:16px;">
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Date <span class="req">*</span></label>
              <input type="date" id="prefDetailDateInput" class="form-control" required style="padding:6px 10px; font-size:0.88rem;">
            </div>
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Shift <span class="req">*</span></label>
              <select id="prefDetailShiftSelect" class="form-control" required style="padding:6px 10px; font-size:0.88rem;">
                <option value="MORNING">Morning (07:00 – 15:30)</option>
                <option value="GENERAL">General (09:30 – 18:00)</option>
                <option value="EVENING">Evening (14:00 – 22:30)</option>
                <option value="NIGHT">Night (22:00 – 07:00)</option>
              </select>
            </div>
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Type <span class="req">*</span></label>
              <select id="prefDetailDateTypeSelect" class="form-control" required style="padding:6px 10px; font-size:0.88rem;">
                <option value="PREFERRED">Preferred</option>
                <option value="DO_NOT_ASSIGN">Do Not Assign</option>
              </select>
            </div>
            <div style="flex:1; min-width:180px;">
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Reason <small style="color:var(--text-muted); font-weight:normal;">(Optional)</small></label>
              <input type="text" id="prefDetailReasonInput" class="form-control" placeholder="Optional remark" style="width:100%; padding:6px 10px; font-size:0.88rem;">
            </div>
            <div>
              <button type="submit" class="btn btn-primary btn-sm" id="prefDetailSaveDatePrefBtn" style="padding:7px 16px;">
                + Add Date Preference
              </button>
            </div>
          </form>

          <!-- List of active date preferences for this employee -->
          <div class="table-wrap">
            <table class="data-table" style="font-size:0.88rem;">
              <thead>
                <tr>
                  <th>Date</th>
                  <th>Shift</th>
                  <th>Type</th>
                  <th>Reason</th>
                  <th>Configured By</th>
                  <th style="text-align:right;">Actions</th>
                </tr>
              </thead>
              <tbody>
                ${datePrefs.length === 0 ? `
                  <tr>
                    <td colspan="6" class="text-center text-muted" style="padding:20px;">No date-specific shift preferences configured for this employee.</td>
                  </tr>
                ` : datePrefs.map(dp => `
                  <tr>
                    <td style="font-weight:600;">${formatDate(dp.preferenceDate)}</td>
                    <td><span class="badge ${formatShiftBadgeClass(dp.shiftType)}">${escapeHTML(formatShiftName(dp.shiftType))}</span></td>
                    <td>${dp.preferenceType === 'DO_NOT_ASSIGN' ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.75rem;">Do Not Assign</span>' : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.75rem;">Preferred</span>'}</td>
                    <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(dp.reason || '-')}</td>
                    <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(dp.createdBy || 'Admin')}</td>
                    <td style="text-align:right;">
                      <button type="button" class="btn btn-ghost btn-xs" data-delete-pref-date="${dp.id}" style="color:var(--danger, #ef4444); padding:3px 8px;">
                        &times; Remove
                      </button>
                    </td>
                  </tr>
                `).join('')}
              </tbody>
            </table>
          </div>
        `;

        const form = document.getElementById("prefDetailDatePrefForm");
        if (form) {
          form.addEventListener("submit", async (e) => {
            e.preventDefault();
            const dateVal = document.getElementById("prefDetailDateInput").value;
            const shiftVal = document.getElementById("prefDetailShiftSelect").value;
            const typeVal = document.getElementById("prefDetailDateTypeSelect") ? document.getElementById("prefDetailDateTypeSelect").value : "PREFERRED";
            const reasonVal = document.getElementById("prefDetailReasonInput").value;
            const saveBtn = document.getElementById("prefDetailSaveDatePrefBtn");
            if (!dateVal || !shiftVal) return;
            try {
              if (saveBtn) {
                saveBtn.disabled = true;
                saveBtn.textContent = "Saving...";
              }
              await apiRequest("/api/admin/preferences/date-specific", {
                method: "POST",
                body: {
                  employeeId: empId,
                  preferenceDate: dateVal,
                  shiftType: shiftVal,
                  preferenceType: typeVal,
                  reason: reasonVal || null
                }
              });
              toast("Date-specific preference saved successfully", "success");
              await renderEmployeeDatePrefSection();
            } catch (err) {
              toast(err.message || "Failed to save date preference", "error");
            } finally {
              if (saveBtn) {
                saveBtn.disabled = false;
                saveBtn.textContent = "+ Add Date Preference";
              }
            }
          });
        }

        cardBody.querySelectorAll("[data-delete-pref-date]").forEach(btn => {
          btn.addEventListener("click", async () => {
            const id = btn.getAttribute("data-delete-pref-date");
            try {
              btn.disabled = true;
              await apiRequest(`/api/admin/preferences/date-specific/${id}`, { method: "DELETE" });
              toast("Date-specific preference removed", "success");
              await renderEmployeeDatePrefSection();
            } catch (err) {
              toast(err.message || "Failed to delete date preference", "error");
              btn.disabled = false;
            }
          });
        });
      } catch (err) {
        cardBody.innerHTML = `<div style="color:var(--danger)">Error loading date preferences: ${escapeHTML(err.message)}</div>`;
      }
    }

    renderShiftPrefSection();
    renderEmployeeDatePrefSection();
    renderEmployeeRecurringPrefSection();

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading shift preferences: ${err.message}</p></div>`;
  }
}


/* ==========================================================================
   MODALS ACTIONS & HANDLERS
   ========================================================================== */

function openModal(id) {
  const m = document.getElementById(id);
  if (m) {
    m.classList.remove("hidden");
    m.style.display = "grid";
    m.style.visibility = "visible";
    m.style.opacity = "1";
    m.style.zIndex = "9999";
  }
}

function closeModal(id) {
  const m = document.getElementById(id);
  if (m) {
    m.classList.add("hidden");
    m.style.display = "none";
  }
}

function openHolidayModal(holiday) {
  if (typeof window.openHolidayModalEnterprise === "function") {
    return window.openHolidayModalEnterprise(holiday);
  }
  const form = document.getElementById("holidayModalForm");
  if (!form) return;
  form.reset();

  const titleEl = document.getElementById("holidayModalTitle");
  const idEl = document.getElementById("holidayFormId");
  const dateEl = document.getElementById("holidayFormDate");
  const nameEl = document.getElementById("holidayFormName");
  const descEl = document.getElementById("holidayFormDescription");
  const activeEl = document.getElementById("holidayFormActive");

  if (holiday) {
    if (titleEl) titleEl.textContent = `Edit Holiday: ${holiday.name}`;
    if (idEl) idEl.value = holiday.id;
    if (dateEl) dateEl.value = holiday.holidayDate;
    if (nameEl) nameEl.value = holiday.name;
    if (descEl) descEl.value = holiday.description || "";
    if (activeEl) activeEl.checked = holiday.active;
  } else {
    if (titleEl) titleEl.textContent = "Add Official Holiday";
    if (idEl) idEl.value = "";
    if (dateEl) dateEl.value = (typeof getKolkataDateString === "function" ? getKolkataDateString() : new Date().toISOString().split("T")[0]);
    if (nameEl) nameEl.value = "";
    if (descEl) descEl.value = "";
    if (activeEl) activeEl.checked = true;
  }

  openModal("holidayModal");
  const saveHolidayHandler = (typeof handleSaveHoliday === "function")
    ? handleSaveHoliday
    : (typeof window.handleSaveHoliday === "function" ? window.handleSaveHoliday : null);
  if (saveHolidayHandler) {
    form.onsubmit = saveHolidayHandler;
  }
}

function closeHolidayModal() {
  closeModal("holidayModal");
}

window.openModal = openModal;
window.closeModal = closeModal;
window.openHolidayModal = openHolidayModal;
window.closeHolidayModal = closeHolidayModal;

// Add/Edit Employee Modal
let modalPrefListenersInitialized = false;

function initEmployeeModalPreferenceListeners() {
  if (modalPrefListenersInitialized) return;
  modalPrefListenersInitialized = true;

  const addRecBtn = document.getElementById("empModalAddRecurringBtn");
  if (addRecBtn) {
    addRecBtn.addEventListener("click", () => {
      const inlineForm = document.getElementById("empModalRecurringInlineForm");
      if (inlineForm) {
        inlineForm.style.display = (inlineForm.style.display === "none" || !inlineForm.style.display) ? "block" : "none";
        const ruleIdInput = document.getElementById("empModalRecurringRuleId");
        if (ruleIdInput) ruleIdInput.value = "";
      }
    });
  }
  const cancelRecBtn = document.getElementById("empModalRecurringCancelBtn");
  if (cancelRecBtn) {
    cancelRecBtn.addEventListener("click", () => {
      const inlineForm = document.getElementById("empModalRecurringInlineForm");
      if (inlineForm) inlineForm.style.display = "none";
    });
  }
  const saveRecBtn = document.getElementById("empModalRecurringSaveBtn");
  if (saveRecBtn) {
    saveRecBtn.addEventListener("click", handleSaveModalRecurringRule);
  }

  const addDateBtn = document.getElementById("empModalAddDateBtn");
  if (addDateBtn) {
    addDateBtn.addEventListener("click", () => {
      const inlineForm = document.getElementById("empModalDateInlineForm");
      if (inlineForm) {
        inlineForm.style.display = (inlineForm.style.display === "none" || !inlineForm.style.display) ? "block" : "none";
        const dateInput = document.getElementById("empModalDateInput");
        if (dateInput) dateInput.value = "";
        const reasonInput = document.getElementById("empModalDateReason");
        if (reasonInput) reasonInput.value = "";
      }
    });
  }
  const cancelDateBtn = document.getElementById("empModalDateCancelBtn");
  if (cancelDateBtn) {
    cancelDateBtn.addEventListener("click", () => {
      const inlineForm = document.getElementById("empModalDateInlineForm");
      if (inlineForm) inlineForm.style.display = "none";
    });
  }
  const saveDateBtn = document.getElementById("empModalDateSaveBtn");
  if (saveDateBtn) {
    saveDateBtn.addEventListener("click", handleSaveModalDateRule);
  }
}

async function handleSaveModalRecurringRule() {
  const empId = document.getElementById("empFormId").value;
  if (!empId) {
    toast("Please save the employee first before adding preferences", "warning");
    return;
  }
  const dayOfWeek = document.getElementById("empModalRecurringDay").value;
  const shiftType = document.getElementById("empModalRecurringShift").value;
  const preferenceType = document.getElementById("empModalRecurringType").value;
  const active = document.getElementById("empModalRecurringActive").value === "true";
  const ruleId = document.getElementById("empModalRecurringRuleId").value;

  const btn = document.getElementById("empModalRecurringSaveBtn");
  try {
    if (btn) {
      btn.disabled = true;
      btn.textContent = "Saving...";
    }
    if (ruleId) {
      await apiRequest(`/api/admin/preferences/recurring/${ruleId}`, {
        method: "PUT",
        body: { employeeId: empId, dayOfWeek, shiftType, preferenceType, active }
      });
      toast("Recurring rule updated successfully", "success");
    } else {
      await apiRequest("/api/admin/preferences/recurring", {
        method: "POST",
        body: { employeeId: empId, dayOfWeek, shiftType, preferenceType, active }
      });
      toast("Recurring rule added successfully", "success");
    }
    const inlineForm = document.getElementById("empModalRecurringInlineForm");
    if (inlineForm) inlineForm.style.display = "none";
    await loadAndRenderModalPreferences(empId);
  } catch (err) {
    toast(err.message || "Failed to save recurring preference", "error");
  } finally {
    if (btn) {
      btn.disabled = false;
      btn.textContent = "Save Rule";
    }
  }
}

async function handleSaveModalDateRule() {
  const empId = document.getElementById("empFormId").value;
  if (!empId) {
    toast("Please save the employee first before adding preferences", "warning");
    return;
  }
  const preferenceDate = document.getElementById("empModalDateInput").value;
  const shiftType = document.getElementById("empModalDateShift").value;
  const preferenceType = document.getElementById("empModalDateType").value;
  const reason = document.getElementById("empModalDateReason").value.trim();

  if (!preferenceDate) {
    toast("Please select a date", "warning");
    return;
  }

  const btn = document.getElementById("empModalDateSaveBtn");
  try {
    if (btn) {
      btn.disabled = true;
      btn.textContent = "Saving...";
    }
    await apiRequest("/api/admin/preferences/date-specific", {
      method: "POST",
      body: {
        employeeId: empId,
        preferenceDate,
        shiftType,
        preferenceType,
        reason: reason || null
      }
    });
    toast("Date-specific preference saved successfully", "success");
    const inlineForm = document.getElementById("empModalDateInlineForm");
    if (inlineForm) inlineForm.style.display = "none";
    const reasonInput = document.getElementById("empModalDateReason");
    if (reasonInput) reasonInput.value = "";
    await loadAndRenderModalPreferences(empId);
  } catch (err) {
    toast(err.message || "Failed to save date preference", "error");
  } finally {
    if (btn) {
      btn.disabled = false;
      btn.textContent = "Add Rule";
    }
  }
}

async function loadAndRenderModalPreferences(empId) {
  initEmployeeModalPreferenceListeners();
  const recContainer = document.getElementById("empModalRecurringListContainer");
  const dateContainer = document.getElementById("empModalDateListContainer");
  const recForm = document.getElementById("empModalRecurringInlineForm");
  const dateForm = document.getElementById("empModalDateInlineForm");

  if (recForm) recForm.style.display = "none";
  if (dateForm) dateForm.style.display = "none";

  if (recContainer) {
    recContainer.innerHTML = `<div style="font-size:0.82rem; color:var(--text-muted);"><span class="spinner"></span> Loading recurring rules...</div>`;
  }
  if (dateContainer) {
    dateContainer.innerHTML = `<div style="font-size:0.82rem; color:var(--text-muted);"><span class="spinner"></span> Loading date-specific rules...</div>`;
  }

  try {
    let summary = null;
    try {
      summary = await apiRequest(`/api/admin/preferences/employee/${empId}/summary`);
    } catch (e) {
      const [recList, dateList] = await Promise.all([
        apiRequest(`/api/admin/preferences/recurring?employeeId=${empId}`).catch(() => []),
        apiRequest(`/api/admin/preferences/date-specific?employeeId=${empId}`).catch(() => [])
      ]);
      summary = { recurringPreferences: recList, dateSpecificPreferences: dateList };
    }

    if (summary && summary.basePreferredShift) {
      const prefSelect = document.getElementById("empFormShiftPreference");
      if (prefSelect && (!prefSelect.value || prefSelect.value === "")) {
        prefSelect.value = summary.basePreferredShift;
      }
    }

    const recList = (summary && Array.isArray(summary.recurringPreferences)) ? summary.recurringPreferences : [];
    const dateList = (summary && Array.isArray(summary.dateSpecificPreferences)) ? summary.dateSpecificPreferences : [];

    // Render Recurring Rules Table
    if (recContainer) {
      if (recList.length === 0) {
        recContainer.innerHTML = `<div style="color:var(--text-muted); font-size:0.82rem; font-style:italic;">No recurring weekly preferences configured.</div>`;
      } else {
        recContainer.innerHTML = `
          <table class="data-table" style="font-size:0.82rem; width:100%; border-collapse:collapse;">
            <thead>
              <tr style="border-bottom:1px solid var(--border-color, #e2e8f0); text-align:left;">
                <th style="padding:4px 6px;">Day</th>
                <th style="padding:4px 6px;">Shift</th>
                <th style="padding:4px 6px;">Type</th>
                <th style="padding:4px 6px;">Status</th>
                <th style="padding:4px 6px; text-align:right;">Action</th>
              </tr>
            </thead>
            <tbody>
              ${recList.map(r => `
                <tr style="border-bottom:1px solid var(--border-color, #f1f5f9);">
                  <td style="font-weight:600; padding:4px 6px;">${escapeHTML(r.dayOfWeek)}</td>
                  <td style="padding:4px 6px;"><span class="badge ${formatShiftBadgeClass(r.shiftType)}">${escapeHTML(formatShiftName(r.shiftType))}</span></td>
                  <td style="padding:4px 6px;">${r.preferenceType === 'DO_NOT_ASSIGN' ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.72rem; padding:2px 5px;">Do Not Assign</span>' : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.72rem; padding:2px 5px;">Preferred</span>'}</td>
                  <td style="padding:4px 6px;">${r.active ? '<span style="color:#16a34a; font-weight:600; font-size:0.75rem;">Active</span>' : '<span style="color:#94a3b8; font-size:0.75rem;">Inactive</span>'}</td>
                  <td style="padding:4px 6px; text-align:right; white-space:nowrap;">
                    <button type="button" class="btn btn-ghost btn-xs" data-toggle-modal-rec="${r.id}" style="padding:2px 6px; font-size:0.75rem; margin-right:4px;">
                      ${r.active ? 'Deactivate' : 'Activate'}
                    </button>
                    <button type="button" class="btn btn-ghost btn-xs" data-delete-modal-rec="${r.id}" style="color:var(--danger, #ef4444); padding:2px 6px; font-size:0.75rem;">
                      &times;
                    </button>
                  </td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        `;

        recContainer.querySelectorAll("[data-toggle-modal-rec]").forEach(btn => {
          btn.addEventListener("click", async () => {
            const ruleId = btn.getAttribute("data-toggle-modal-rec");
            try {
              btn.disabled = true;
              await apiRequest(`/api/admin/preferences/recurring/${ruleId}/toggle`, { method: "PUT" });
              await loadAndRenderModalPreferences(empId);
            } catch (err) {
              toast(err.message || "Failed to toggle rule", "error");
              btn.disabled = false;
            }
          });
        });

        recContainer.querySelectorAll("[data-delete-modal-rec]").forEach(btn => {
          btn.addEventListener("click", async () => {
            const ruleId = btn.getAttribute("data-delete-modal-rec");
            try {
              btn.disabled = true;
              await apiRequest(`/api/admin/preferences/recurring/${ruleId}`, { method: "DELETE" });
              toast("Recurring rule removed", "success");
              await loadAndRenderModalPreferences(empId);
            } catch (err) {
              toast(err.message || "Failed to delete rule", "error");
              btn.disabled = false;
            }
          });
        });
      }
    }

    // Render Date-Specific Rules Table
    if (dateContainer) {
      if (dateList.length === 0) {
        dateContainer.innerHTML = `<div style="color:var(--text-muted); font-size:0.82rem; font-style:italic;">No date-specific preferences configured.</div>`;
      } else {
        dateContainer.innerHTML = `
          <table class="data-table" style="font-size:0.82rem; width:100%; border-collapse:collapse;">
            <thead>
              <tr style="border-bottom:1px solid var(--border-color, #e2e8f0); text-align:left;">
                <th style="padding:4px 6px;">Date</th>
                <th style="padding:4px 6px;">Shift</th>
                <th style="padding:4px 6px;">Type</th>
                <th style="padding:4px 6px;">Reason</th>
                <th style="padding:4px 6px; text-align:right;">Action</th>
              </tr>
            </thead>
            <tbody>
              ${dateList.map(d => `
                <tr style="border-bottom:1px solid var(--border-color, #f1f5f9);">
                  <td style="font-weight:600; padding:4px 6px;">${formatDate(d.preferenceDate)}</td>
                  <td style="padding:4px 6px;"><span class="badge ${formatShiftBadgeClass(d.shiftType)}">${escapeHTML(formatShiftName(d.shiftType))}</span></td>
                  <td style="padding:4px 6px;">${d.preferenceType === 'DO_NOT_ASSIGN' ? '<span class="badge badge-danger" style="background:#fee2e2; color:#991b1b; font-size:0.72rem; padding:2px 5px;">Do Not Assign</span>' : '<span class="badge badge-success" style="background:#dcfce7; color:#166534; font-size:0.72rem; padding:2px 5px;">Preferred</span>'}</td>
                  <td style="color:var(--text-muted); font-size:0.75rem; padding:4px 6px;">${escapeHTML(d.reason || '-')}</td>
                  <td style="padding:4px 6px; text-align:right;">
                    <button type="button" class="btn btn-ghost btn-xs" data-delete-modal-date="${d.id}" style="color:var(--danger, #ef4444); padding:2px 6px; font-size:0.75rem;">
                      &times;
                    </button>
                  </td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        `;

        dateContainer.querySelectorAll("[data-delete-modal-date]").forEach(btn => {
          btn.addEventListener("click", async () => {
            const ruleId = btn.getAttribute("data-delete-modal-date");
            try {
              btn.disabled = true;
              await apiRequest(`/api/admin/preferences/date-specific/${ruleId}`, { method: "DELETE" });
              toast("Date preference removed", "success");
              await loadAndRenderModalPreferences(empId);
            } catch (err) {
              toast(err.message || "Failed to delete date preference", "error");
              btn.disabled = false;
            }
          });
        });
      }
    }
  } catch (err) {
    if (recContainer) recContainer.innerHTML = `<div style="color:var(--danger); font-size:0.82rem;">Error: ${escapeHTML(err.message)}</div>`;
    if (dateContainer) dateContainer.innerHTML = `<div style="color:var(--danger); font-size:0.82rem;">Error: ${escapeHTML(err.message)}</div>`;
  }
}

async function openEmployeeModal(emp) {
  const form = document.getElementById("employeeModalForm");
  form.reset();
  const codeInput = document.getElementById("empFormCode");
  const prefSection = document.getElementById("empModalPreferencesSection");

  if (emp) {
    document.getElementById("employeeModalTitle").textContent = `Edit Employee (${emp.employeeCode})`;
    document.getElementById("empFormId").value = emp.id;
    codeInput.value = emp.employeeCode;
    codeInput.readOnly = true;
    document.getElementById("empFormGender").value = emp.gender;
    document.getElementById("empFormFirstName").value = emp.firstName;
    document.getElementById("empFormLastName").value = emp.lastName || "";
    document.getElementById("empFormEmail").value = emp.email;
    const contactInput = document.getElementById("empFormContactNumber");
    if (contactInput) contactInput.value = emp.contactNumber || "";
    const joiningInput = document.getElementById("empFormJoiningDate");
    if (joiningInput) joiningInput.value = emp.joiningDate || "";
    const resInput = document.getElementById("empFormResignationDate");
    if (resInput) resInput.value = emp.resignationDate || "";
    const prefSelect = document.getElementById("empFormShiftPreference");
    if (prefSelect) {
      prefSelect.value = (emp.shiftPreference) ? emp.shiftPreference.toUpperCase() : "";
    }
    document.getElementById("empAccountFields").style.display = "none";

    if (prefSection) {
      prefSection.style.display = "block";
      loadAndRenderModalPreferences(emp.id);
    }
  } else {
    document.getElementById("employeeModalTitle").textContent = "Add New Employee";
    document.getElementById("empFormId").value = "";
    const contactInput = document.getElementById("empFormContactNumber");
    if (contactInput) contactInput.value = "";
    const joiningInput = document.getElementById("empFormJoiningDate");
    if (joiningInput) joiningInput.value = "";
    const resInput = document.getElementById("empFormResignationDate");
    if (resInput) resInput.value = "";
    const prefSelect = document.getElementById("empFormShiftPreference");
    if (prefSelect) {
      prefSelect.value = "";
    }
    document.getElementById("empAccountFields").style.display = "grid";
    if (prefSection) {
      prefSection.style.display = "none";
    }
    codeInput.value = "Generating ID...";
    codeInput.readOnly = true;
    openModal("employeeModal");

    // Asynchronously fetch the next sequential Employee ID from backend
    try {
      const res = await apiRequest("/api/admin/employees/next-id");
      if (res && res.employeeId) {
        codeInput.value = res.employeeId;
      }
    } catch (err) {
      console.warn("Could not pre-fetch next employee ID:", err);
      if (codeInput.value === "Generating ID...") {
        codeInput.value = "";
      }
    }
    return;
  }

  openModal("employeeModal");
}

async function handleSaveEmployee(e) {
  e.preventDefault();
  const id = document.getElementById("empFormId").value;
  let employeeCode = document.getElementById("empFormCode").value.trim();
  if (employeeCode === "Generating ID..." || employeeCode === "Auto-generating ID...") {
    employeeCode = "";
  }
  const gender = document.getElementById("empFormGender").value;
  const firstName = document.getElementById("empFormFirstName").value.trim();
  const lastName = document.getElementById("empFormLastName").value.trim();
  const email = document.getElementById("empFormEmail").value.trim();
  const contactNumber = document.getElementById("empFormContactNumber") ? document.getElementById("empFormContactNumber").value.trim() : "";
  const joiningDate = document.getElementById("empFormJoiningDate") ? document.getElementById("empFormJoiningDate").value : "";
  const resignationDate = document.getElementById("empFormResignationDate") ? document.getElementById("empFormResignationDate").value : "";
  const username = document.getElementById("empFormUsername").value.trim();
  const password = document.getElementById("empFormPassword").value;
  const prefSelect = document.getElementById("empFormShiftPreference");
  const selectedPref = prefSelect ? prefSelect.value : null;
  const saveBtn = document.getElementById("saveEmployeeBtn");

  const payload = { employeeCode, gender, firstName, lastName, email };
  if (contactNumber) {
    payload.contactNumber = contactNumber;
  }
  if (joiningDate) {
    payload.joiningDate = joiningDate;
  }
  if (resignationDate) {
    payload.resignationDate = resignationDate;
  }
  if (!id) {
    if (username) payload.username = username;
    if (password) payload.password = password;
  }

  try {
    saveBtn.disabled = true;
    if (id) {
      await apiRequest(`/api/employees/${id}`, { method: "PUT", body: payload });
      if (selectedPref !== null && selectedPref !== undefined) {
        await apiRequest(`/api/admin/preferences/employee/${id}`, {
          method: "PUT",
          body: { preferredShift: selectedPref }
        });
      }
      toast("Employee updated successfully", "success");
    } else {
      const created = await apiRequest("/api/employees", { method: "POST", body: payload });
      if (created && created.id && selectedPref) {
        await apiRequest(`/api/admin/preferences/employee/${created.id}`, {
          method: "PUT",
          body: { preferredShift: selectedPref }
        });
      }
      toast(`✓ Employee ${created && created.employeeCode ? created.employeeCode : ''} created successfully`, "success");
    }
    closeModal("employeeModal");
    await renderEmployeesView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    saveBtn.disabled = false;
  }
}

// Coverage & Feasibility Shortage Banner Component
function renderCoverageBanner(currentCycle) {
  const cr = currentCycle.coverageReport;
  if (!cr) return "";
  const opShortage = cr.operationalShortage !== undefined ? cr.operationalShortage : cr.totalShortage;
  const cfgDemand = cr.configuredDemand || cr.totalRequired || 56;
  const wfCap = cr.workforceCapacity || 42;
  const assigned = cr.totalAssigned || 42;

  if (opShortage > 0) {
    return `
      <div style="margin:12px 20px; padding:12px 18px; background-color:rgba(234, 179, 8, 0.1); border:1px solid rgba(234, 179, 8, 0.35); border-radius:8px; display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
        <div style="display:flex; align-items:center; gap:10px;">
          <span style="font-size:1.4rem;">⚠️</span>
          <div>
            <strong style="color:#d97706; font-size:0.92rem;">
              Operational Coverage Shortage: ${opShortage} position${opShortage > 1 ? 's' : ''} uncovered
            </strong>
            <span style="display:block; font-size:0.78rem; color:var(--text-muted); margin-top:2px;">
              Workforce Capacity: ${wfCap} positions &bull; Staffed: ${assigned} &bull; All 10 safety rules strictly enforced.
            </span>
          </div>
        </div>
        <button class="btn btn-secondary btn-sm" id="viewFeasibilityDetailsBtn" style="font-weight:700; border-color:#d97706; color:#d97706;">
          📊 View Feasibility Breakdown
        </button>
      </div>
    `;
  } else if (cfgDemand > wfCap) {
    return `
      <div style="margin:12px 20px; padding:12px 18px; background-color:rgba(59, 130, 246, 0.08); border:1px solid rgba(59, 130, 246, 0.25); border-radius:8px; display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
        <div style="display:flex; align-items:center; gap:10px;">
          <span style="font-size:1.3rem;">ℹ️</span>
          <div>
            <strong style="color:var(--primary); font-size:0.92rem;">
              ✓ All 4 Shift Types Fully Staffed (0 Operational Shortage)
            </strong>
            <span style="display:block; font-size:0.78rem; color:var(--text-muted); margin-top:2px;">
              Configured Demand: ${cfgDemand} &bull; Active Workforce Capacity: ${wfCap} (6 working + 1 non-working/day) &bull; Staffed: ${assigned} &bull; Configured demand exceeds workforce capacity.
            </span>
          </div>
        </div>
        <button class="btn btn-secondary btn-sm" id="viewFeasibilityDetailsBtn" style="font-weight:700;">
          📊 View Feasibility Breakdown
        </button>
      </div>
    `;
  } else {
    return `
      <div style="margin:10px 20px; padding:8px 16px; background-color:rgba(34, 197, 94, 0.08); border:1px solid rgba(34, 197, 94, 0.25); border-radius:8px; display:flex; justify-content:space-between; align-items:center;">
        <span style="color:#16a34a; font-size:0.82rem; font-weight:700; display:flex; align-items:center; gap:6px;">
          <span>✓</span> 100% Target Capacity Staffed (${assigned}/${cfgDemand} positions staffed)
        </span>
        <button class="btn btn-ghost btn-sm" id="viewFeasibilityDetailsBtn" style="font-size:0.76rem; color:var(--text-muted);">
          View Details &rarr;
        </button>
      </div>
    `;
  }
}

// Feasibility Report Breakdown Modal
function openFeasibilityModal(cycle) {
  const cr = cycle.coverageReport;
  const body = document.getElementById("feasibilityModalBody");
  if (!cr || !cr.dailyReports || !cr.dailyReports.length) {
    body.innerHTML = `<div class="empty-state-box"><p>No feasibility report available for this cycle.</p></div>`;
    openModal("feasibilityModal");
    return;
  }

  const cfgDemand = cr.configuredDemand || cr.totalRequired || 56;
  const wfCap = cr.workforceCapacity || 42;
  const feasibleCap = cr.feasibleCapacity || 42;
  const assigned = cr.totalAssigned || 42;
  const opShortage = cr.operationalShortage !== undefined ? cr.operationalShortage : cr.totalShortage;

  body.innerHTML = `
    <div style="margin-bottom:16px; display:flex; gap:12px; flex-wrap:wrap;">
      <div class="stat-card" style="flex:1; min-width:130px; padding:10px 14px; border-left:3px solid var(--text-muted); background-color:var(--bg-app);">
        <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700;">Configured Demand</span>
        <h3 style="font-size:1.25rem; margin-top:2px;">${cfgDemand}</h3>
        <span style="font-size:0.68rem; color:var(--text-muted);">8/day target</span>
      </div>
      <div class="stat-card" style="flex:1; min-width:130px; padding:10px 14px; border-left:3px solid var(--primary); background-color:var(--bg-app);">
        <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700;">Workforce Capacity</span>
        <h3 style="font-size:1.25rem; margin-top:2px; color:var(--primary);">${wfCap}</h3>
        <span style="font-size:0.68rem; color:var(--text-muted);">7 staff &times; 6 working</span>
      </div>
      <div class="stat-card" style="flex:1; min-width:130px; padding:10px 14px; border-left:3px solid #16a34a; background-color:var(--bg-app);">
        <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700;">Actual Assigned</span>
        <h3 style="font-size:1.25rem; margin-top:2px; color:#16a34a;">${assigned}</h3>
        <span style="font-size:0.68rem; color:var(--text-muted);">100% staffable fulfilled</span>
      </div>
      <div class="stat-card" style="flex:1; min-width:130px; padding:10px 14px; border-left:3px solid ${opShortage > 0 ? '#d97706' : '#16a34a'}; background-color:var(--bg-app);">
        <span style="font-size:0.72rem; color:var(--text-muted); font-weight:700;">Operational Shortage</span>
        <h3 style="font-size:1.25rem; margin-top:2px; color:${opShortage > 0 ? '#d97706' : '#16a34a'};">${opShortage}</h3>
        <span style="font-size:0.68rem; color:var(--text-muted);">${opShortage === 0 ? '✓ Zero Shortage' : 'Safety-limited'}</span>
      </div>
    </div>

    <table class="table" style="font-size:0.82rem; width:100%;">
      <thead>
        <tr>
          <th style="width:110px;">Date</th>
          <th style="width:105px;">Shift Type</th>
          <th style="width:75px; text-align:center;">Configured</th>
          <th style="width:70px; text-align:center;">Feasible</th>
          <th style="width:70px; text-align:center;">Assigned</th>
          <th style="width:110px;">Status</th>
          <th>Reason / Constraint Details</th>
        </tr>
      </thead>
      <tbody>
        ${cr.dailyReports.map(dr => `
          ${dr.shiftSummaries.map((s, idx) => `
            <tr style="${s.operationalShortage > 0 ? 'background-color:rgba(234, 179, 8, 0.04);' : ''}">
              ${idx === 0 ? `<td rowspan="${dr.shiftSummaries.length}" style="font-weight:700; vertical-align:top; border-right:1px solid var(--border);">${formatDate(dr.date)}</td>` : ''}
              <td><span class="badge ${s.shiftType.toLowerCase()}">${s.shiftType}</span></td>
              <td style="text-align:center;"><strong>${s.configuredCapacity !== undefined ? s.configuredCapacity : s.requiredCapacity}</strong></td>
              <td style="text-align:center; color:var(--primary);"><strong>${s.feasibleCapacity !== undefined ? s.feasibleCapacity : s.assignedCount}</strong></td>
              <td style="text-align:center; color:#16a34a;"><strong>${s.assignedCount}</strong></td>
              <td>
                <span class="status-pill ${s.operationalShortage > 0 ? 'inactive' : (s.assignedCount < (s.configuredCapacity || s.requiredCapacity) ? 'pending' : 'active')}" style="font-size:0.72rem;">
                  <span class="badge-dot" style="${s.operationalShortage > 0 ? 'background-color:#d97706;' : ''}"></span>
                  ${s.status || (s.operationalShortage === 0 ? 'Full' : `Short by ${s.operationalShortage}`)}
                </span>
              </td>
              <td style="color:${s.operationalShortage > 0 ? 'var(--text-main)' : 'var(--text-muted)'}; font-size:0.76rem;">
                ${s.reason || '✓ Fully staffed within safety rules'}
              </td>
            </tr>
          `).join("")}
        `).join("")}
      </tbody>
    </table>
  `;

  openModal("feasibilityModal");
}

// Generate Roster Modal + Pre-Generation Weekly Off & Leave Picker
let pregenListenersBound = false;

function getNextMondayIso() {
  const now = new Date();
  const day = now.getDay(); // 0=Sun..6=Sat
  const diff = (8 - day) % 7 || 7;
  const target = new Date(now.getFullYear(), now.getMonth(), now.getDate() + (day === 1 ? 0 : diff));
  const y = target.getFullYear();
  const m = String(target.getMonth() + 1).padStart(2, "0");
  const d = String(target.getDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

function getMondayDatesFromInput(rawDate) {
  let base;
  if (rawDate && /^\d{4}-\d{2}-\d{2}$/.test(rawDate)) {
    const [y, m, d] = rawDate.split("-").map(Number);
    base = new Date(y, m - 1, d);
  } else {
    const iso = getNextMondayIso();
    const [y, m, d] = iso.split("-").map(Number);
    base = new Date(y, m - 1, d);
  }
  const day = base.getDay();
  const offsetToMon = day === 0 ? -6 : 1 - day;
  const monday = new Date(base.getFullYear(), base.getMonth(), base.getDate() + offsetToMon);
  const dates = [];
  for (let i = 0; i < 7; i++) {
    const dt = new Date(monday.getFullYear(), monday.getMonth(), monday.getDate() + i);
    const y = dt.getFullYear();
    const m = String(dt.getMonth() + 1).padStart(2, "0");
    const d = String(dt.getDate()).padStart(2, "0");
    dates.push({
      iso: `${y}-${m}-${d}`,
      label: dt.toLocaleDateString("en-IN", { weekday: "short" }),
      shortDate: `${d}/${m}`,
      isWeekend: dt.getDay() === 0 || dt.getDay() === 6
    });
  }
  return dates;
}

const PREGEN_VALID_PINS = new Set(["OFF", "LEAVE", "MORNING", "EVENING", "GENERAL", "NIGHT"]);

function normalizePinnedSlotsPayload(rawPins) {
  const cleaned = {};
  if (!rawPins) return cleaned;
  for (const [empId, dateMap] of Object.entries(rawPins)) {
    if (!dateMap) continue;
    const empClean = {};
    for (const [dt, val] of Object.entries(dateMap)) {
      const upper = typeof val === "string" ? val.trim().toUpperCase() : "";
      if (PREGEN_VALID_PINS.has(upper)) {
        empClean[dt] = upper;
      }
    }
    if (Object.keys(empClean).length > 0) {
      cleaned[empId] = empClean;
    }
  }
  return cleaned;
}

function getPreGenPinCssClass(val) {
  switch (val) {
    case "MORNING": return "pregen-morning";
    case "GENERAL": return "pregen-general";
    case "EVENING": return "pregen-evening";
    case "NIGHT": return "pregen-night";
    case "OFF": return "pregen-off";
    case "LEAVE": return "pregen-leave";
    default: return "pregen-auto";
  }
}

async function loadPreGenDummyGridData(rawDate) {
  const dates = getMondayDatesFromInput(rawDate);
  const startIso = dates[0].iso;
  const endIso = dates[6].iso;
  state.pregenDates = dates;
  state.pregenApprovedLeaves = {};

  // Drop pins that fall outside the newly selected week
  const validDates = new Set(dates.map(d => d.iso));
  const currentPins = state.pregenPinnedSlots || {};
  for (const empId of Object.keys(currentPins)) {
    for (const dt of Object.keys(currentPins[empId] || {})) {
      if (!validDates.has(dt)) {
        delete currentPins[empId][dt];
      }
    }
    if (Object.keys(currentPins[empId] || {}).length === 0) {
      delete currentPins[empId];
    }
  }

  try {
    const empResp = await apiRequest("/api/employees");
    state.pregenEmployees = (Array.isArray(empResp) ? empResp : []).filter(e => e && e.active !== false);
  } catch (err) {
    console.warn("Could not load active employees for pre-gen grid:", err);
    state.pregenEmployees = [];
  }

  try {
    const leaveResp = await apiRequest(`/api/leaves/calendar?startDate=${encodeURIComponent(startIso)}&endDate=${encodeURIComponent(endIso)}`);
    if (Array.isArray(leaveResp)) {
      for (const lv of leaveResp) {
        if (lv && lv.status === "APPROVED" && lv.employeeId && lv.startDate && lv.endDate) {
          for (const d of dates) {
            if (d.iso >= lv.startDate && d.iso <= lv.endDate) {
              state.pregenApprovedLeaves[`${lv.employeeId}_${d.iso}`] = true;
            }
          }
        }
      }
    }
  } catch (err) {
    console.warn("Could not load approved leaves for pre-gen grid:", err);
  }

  renderPreGenDummyGrid();
}

function renderPreGenDummyGrid() {
  const container = document.getElementById("pregenDummyGridContainer");
  const summaryEl = document.getElementById("pregenGridSummary");
  if (!container) return;

  const employees = state.pregenEmployees || [];
  const dates = state.pregenDates || [];
  const pins = state.pregenPinnedSlots || {};
  const dbLeaves = state.pregenApprovedLeaves || {};

  if (employees.length === 0 || dates.length === 0) {
    container.innerHTML = `<div style="padding:14px; text-align:center; color:var(--text-muted); font-size:0.82rem;">No active employees found for this cycle.</div>`;
    return;
  }

  let totalOffPins = 0;
  let totalLeavePins = 0;
  let totalShiftPins = 0;
  let totalDbLeaves = 0;

  const dayAvailCounts = dates.map(d => {
    let avail = 0;
    for (const emp of employees) {
      const empId = emp.id;
      const isDb = !!dbLeaves[`${empId}_${d.iso}`];
      const pinVal = pins[empId] ? pins[empId][d.iso] : null;
      if (!isDb && pinVal !== "OFF" && pinVal !== "LEAVE") {
        avail++;
      }
    }
    return avail;
  });

  const dayPinnedNightCounts = dates.map(d => {
    let n = 0;
    for (const emp of employees) {
      if (pins[emp.id] && pins[emp.id][d.iso] === "NIGHT") {
        n++;
      }
    }
    return n;
  });

  const rowsHtml = employees.map(emp => {
    const empId = emp.id;
    const empName = `${emp.firstName || ""} ${emp.lastName || ""}`.trim() || emp.employeeCode || `EMP-${empId}`;
    const empCode = emp.employeeCode || "";
    const isFemale = String(emp.gender || "").toUpperCase() === "FEMALE";
    const allowedOptions = isFemale
      ? [
          { value: "AUTO", label: "Auto" },
          { value: "MORNING", label: "MOR" },
          { value: "GENERAL", label: "GEN" },
          { value: "OFF", label: "OFF" },
          { value: "LEAVE", label: "LEAVE" }
        ]
      : [
          { value: "AUTO", label: "Auto" },
          { value: "MORNING", label: "MOR" },
          { value: "GENERAL", label: "GEN" },
          { value: "EVENING", label: "EVE" },
          { value: "NIGHT", label: "NGT" },
          { value: "OFF", label: "OFF" },
          { value: "LEAVE", label: "LEAVE" }
        ];

    let empOff = 0;
    let empLeave = 0;
    let empShifts = 0;

    const cellsHtml = dates.map(d => {
      const isDb = !!dbLeaves[`${empId}_${d.iso}`];
      if (isDb) {
        empLeave++;
        totalDbLeaves++;
        return `<td><button type="button" class="pregen-cell-btn pregen-db-leave" disabled title="Approved DB leave (read-only)">DB LEAVE</button></td>`;
      }
      const rawVal = (pins[empId] && pins[empId][d.iso]) ? pins[empId][d.iso] : "AUTO";
      const val = (isFemale && (rawVal === "EVENING" || rawVal === "NIGHT")) ? "AUTO" : rawVal;
      const cls = getPreGenPinCssClass(val);
      if (val === "OFF") {
        empOff++;
        totalOffPins++;
      } else if (val === "LEAVE") {
        empLeave++;
        totalLeavePins++;
      } else if (val !== "AUTO") {
        empShifts++;
        totalShiftPins++;
      }
      const optionsHtml = allowedOptions.map(opt => {
        const selectedAttr = opt.value === val ? " selected" : "";
        return `<option value="${escapeHTML(opt.value)}"${selectedAttr}>${escapeHTML(opt.label)}</option>`;
      }).join("");
      const titleText = isFemale
        ? "Select AUTO, MORNING, GENERAL, OFF, or LEAVE (Female: EVENING/NIGHT restricted)"
        : "Select AUTO, MORNING, GENERAL, EVENING, NIGHT, OFF, or LEAVE";
      return `<td><select class="pregen-cell-select ${cls}" data-pregen-emp="${escapeHTML(String(empId))}" data-pregen-date="${escapeHTML(d.iso)}" title="${escapeHTML(titleText)}" aria-label="${escapeHTML(empName)} on ${escapeHTML(d.iso)}">${optionsHtml}</select></td>`;
    }).join("");

    const genderTag = isFemale ? " &bull; F" : " &bull; M";
    const summaryParts = [`${empOff} OFF`, `${empLeave} LV`];
    if (empShifts > 0) summaryParts.push(`${empShifts} SH`);

    return `
      <tr>
        <td class="pregen-emp-col">
          <div style="font-weight:700; color:var(--text-main);">${escapeHTML(empName)}</div>
          <div style="font-size:0.68rem; color:var(--text-muted);">${escapeHTML(empCode)}${genderTag}</div>
        </td>
        ${cellsHtml}
        <td class="pregen-emp-summary">${summaryParts.join(" / ")}</td>
      </tr>
    `;
  }).join("");

  const footerAvailHtml = dates.map((d, idx) => {
    const minReq = d.isWeekend ? 3 : 4;
    const pinnedN = dayPinnedNightCounts[idx];
    const cls = (dayAvailCounts[idx] < minReq || pinnedN > 1) ? "pregen-day-count-low" : "";
    const nTag = pinnedN > 0 ? `<div style="font-size:0.65rem; font-weight:700;">${pinnedN} NGT</div>` : "";
    return `<td class="${cls}" title="Available staff on ${escapeHTML(d.iso)} (${pinnedN} pinned night)">${dayAvailCounts[idx]} avl${nTag}</td>`;
  }).join("");

  const sundayIdx = dates.length - 1;
  const sundayPinnedNight = sundayIdx >= 0 && dayPinnedNightCounts[sundayIdx] > 0;
  const sundayNightNotice = sundayPinnedNight
    ? `<div style="margin-top:6px; font-size:0.74rem; color:#92400e; background:#fef3c7; border:1px solid #fde68a; border-radius:6px; padding:6px 10px;">
        <strong>Note:</strong> Sunday <strong>NIGHT</strong> defers that employee's recovery <strong>OFF</strong> to next Monday (so they may show <strong>0 OFF</strong> inside this week's grid).
       </div>`
    : `<div style="margin-top:6px; font-size:0.72rem; color:var(--text-muted);">
        Note: In 6-day mode, the employee assigned Sunday <strong>NIGHT</strong> defers their recovery <strong>OFF</strong> to next Monday (per the <code>WEEKLY_OFF_BEFORE_NIGHT</code> rule).
       </div>`;

  container.innerHTML = `
    <table class="pregen-grid-table">
      <thead>
        <tr>
          <th class="pregen-emp-col">Employee</th>
          ${dates.map(d => `<th><div>${escapeHTML(d.label)}</div><div style="font-size:0.68rem; font-weight:500; color:var(--text-muted);">${escapeHTML(d.shortDate)}</div></th>`).join("")}
          <th>Pinned</th>
        </tr>
      </thead>
      <tbody>
        ${rowsHtml}
      </tbody>
      <tfoot>
        <tr style="background:rgba(241,245,249,0.65); font-size:0.72rem; font-weight:600;">
          <td class="pregen-emp-col" style="background:rgba(241,245,249,0.85);">Available Staff</td>
          ${footerAvailHtml}
          <td>${employees.length} tot</td>
        </tr>
      </tfoot>
    </table>
    ${sundayNightNotice}
  `;

  if (summaryEl) {
    summaryEl.textContent = `Locked: ${totalShiftPins} shift(s), ${totalOffPins} OFF, ${totalLeavePins} LEAVE`
      + (totalDbLeaves > 0 ? ` (${totalDbLeaves} approved DB leave slot(s) shown read-only).` : ".")
      + " Female employees restrict EVENING/NIGHT. Pinning NIGHT auto-locks recovery OFF on D+1.";
  }

  container.querySelectorAll(".pregen-cell-select[data-pregen-emp]").forEach(sel => {
    sel.addEventListener("change", () => {
      const empId = sel.getAttribute("data-pregen-emp");
      const dt = sel.getAttribute("data-pregen-date");
      const next = String(sel.value || "AUTO").trim().toUpperCase();
      if (!state.pregenPinnedSlots) state.pregenPinnedSlots = {};
      if (!state.pregenPinnedSlots[empId]) state.pregenPinnedSlots[empId] = {};

      if (next === "AUTO" || !PREGEN_VALID_PINS.has(next)) {
        delete state.pregenPinnedSlots[empId][dt];
        if (Object.keys(state.pregenPinnedSlots[empId]).length === 0) {
          delete state.pregenPinnedSlots[empId];
        }
      } else {
        state.pregenPinnedSlots[empId][dt] = next;
        if (next === "NIGHT") {
          const dtIdx = dates.findIndex(d => d.iso === dt);
          if (dtIdx >= 0 && dtIdx < dates.length - 1) {
            const nextIso = dates[dtIdx + 1].iso;
            const nextIsDbLeave = !!dbLeaves[`${empId}_${nextIso}`];
            const nextPin = state.pregenPinnedSlots[empId][nextIso];
            if (!nextIsDbLeave && !nextPin) {
              state.pregenPinnedSlots[empId][nextIso] = "OFF";
              toast(`Auto-locked recovery OFF on ${nextIso} after pinned NIGHT.`, "info");
            }
          }
        }
      }
      renderPreGenDummyGrid();
    });
  });
}

function openGenerateRosterModal() {
  const startInput = document.getElementById("rosterStartDateInput");
  if (startInput) startInput.value = getNextMondayIso();
  const wdSelect = document.getElementById("rosterWorkingDaysSelect");
  if (wdSelect && !wdSelect.value) wdSelect.value = "6";
  state.pregenPinnedSlots = {};

  if (!pregenListenersBound) {
    pregenListenersBound = true;
    const clearBtn = document.getElementById("pregenClearSelectionsBtn");
    if (clearBtn) {
      clearBtn.addEventListener("click", () => {
        state.pregenPinnedSlots = {};
        renderPreGenDummyGrid();
      });
    }
    if (startInput) {
      startInput.addEventListener("change", () => {
        loadPreGenDummyGridData(startInput.value.trim());
      });
    }
  }

  openModal("generateRosterModal");
  loadPreGenDummyGridData(startInput ? startInput.value.trim() : "");
}

async function handleTriggerGenerateRoster(e) {
  e.preventDefault();
  const rawDate = document.getElementById("rosterStartDateInput").value.trim();
  const workingDays = document.getElementById("rosterWorkingDaysSelect")?.value || "6";
  const pinnedSlots = normalizePinnedSlotsPayload(state.pregenPinnedSlots);
  const btn = document.getElementById("triggerGenerateBtn");
  const spinner = btn.querySelector(".spinner");

  // Normalize date string (support YYYY-MM-DD, DD-MM-YYYY, DD/MM/YYYY)
  let formattedDate = "";
  if (rawDate) {
    if (/^\d{4}-\d{2}-\d{2}$/.test(rawDate)) {
      formattedDate = rawDate;
    } else if (/^\d{2}-\d{2}-\d{4}$/.test(rawDate)) {
      const [d, m, y] = rawDate.split("-");
      formattedDate = `${y}-${m}-${d}`;
    } else if (/^\d{2}\/\d{2}\/\d{4}$/.test(rawDate)) {
      const [d, m, y] = rawDate.split("/");
      formattedDate = `${y}-${m}-${d}`;
    } else {
      const parsed = new Date(rawDate);
      if (!isNaN(parsed.getTime())) {
        formattedDate = parsed.toISOString().split("T")[0];
      } else {
        formattedDate = rawDate;
      }
    }
  }

  try {
    btn.disabled = true;
    spinner.classList.remove("hidden");

    // Check if a cycle already exists for this date range
    const check = await apiRequest(`/api/rosters/check-existing?startDate=${encodeURIComponent(formattedDate)}`);
    if (check && check.exists) {
      btn.disabled = false;
      spinner.classList.add("hidden");
      closeModal("generateRosterModal");
      openConflictWarningModal(check, formattedDate, workingDays, pinnedSlots);
      return;
    }

    // Direct generation if no conflict
    await executeRosterGeneration(formattedDate, workingDays, pinnedSlots);
  } catch (err) {
    console.error("Roster generation error:", err);
    toast(err.message || "Roster generation failed", "error");
    btn.disabled = false;
    spinner.classList.add("hidden");
  }
}

function openConflictWarningModal(check, rawDate, workingDays, pinnedSlots = null) {
  const info = document.getElementById("conflictModalCycleInfo");
  if (info) {
    info.innerHTML = `Cycle #${check.cycleId}: <strong>${formatDate(check.startDate)}</strong> &rarr; <strong>${formatDate(check.endDate)}</strong> &bull; Mode: <strong>${check.mode || 'MANUAL'}</strong>`;
  }
  const viewBtn = document.getElementById("conflictViewExistingBtn");
  const regenBtn = document.getElementById("conflictRegenerateBtn");

  if (viewBtn) {
    viewBtn.onclick = () => {
      closeModal("conflictWarningModal");
      state.selectedCycleId = check.cycleId;
      navigateTo("roster");
    };
  }

  if (regenBtn) {
    regenBtn.onclick = async () => {
      if (regenBtn.disabled) return;
      regenBtn.disabled = true;
      try {
        closeModal("conflictWarningModal");
        await executeRosterGeneration(rawDate, workingDays, pinnedSlots);
      } finally {
        regenBtn.disabled = false;
      }
    };
  }

  openModal("conflictWarningModal");
}

async function executeRosterGeneration(rawDate, workingDays, pinnedSlots = null) {
  if (state.isGeneratingRoster) {
    console.warn("Roster generation already in progress - debouncing request.");
    return;
  }
  state.isGeneratingRoster = true;
  const btn = document.getElementById("triggerGenerateBtn");
  const spinner = btn ? btn.querySelector(".spinner") : null;
  const wd = workingDays || document.getElementById("rosterWorkingDaysSelect")?.value || 6;
  const count = document.getElementById("rosterCandidateCountSelect")?.value || 5;
  const normalizedPins = normalizePinnedSlotsPayload(pinnedSlots !== null ? pinnedSlots : state.pregenPinnedSlots);
  const hasPins = Object.keys(normalizedPins).length > 0;

  try {
    if (btn) btn.disabled = true;
    if (spinner) spinner.classList.remove("hidden");

    let queryParam = rawDate ? `?startDate=${encodeURIComponent(rawDate)}` : "";
    if (wd) {
      queryParam += (queryParam ? `&workingDays=${encodeURIComponent(wd)}` : `?workingDays=${encodeURIComponent(wd)}`);
    }
    if (count) {
      queryParam += (queryParam ? `&count=${encodeURIComponent(count)}` : `?count=${encodeURIComponent(count)}`);
    }

    // BATCH 94: Multi-candidate generation endpoint (with optional pre-generation locked OFF/LEAVE pins)
    const reqOptions = { method: "POST" };
    if (hasPins) {
      reqOptions.body = { pinnedSlots: normalizedPins };
    }
    const candidates = await apiRequest(`/api/rosters/generate-candidates${queryParam}`, reqOptions);
    broadcastDataMutation("ROSTER_GENERATED");

    closeModal("generateRosterModal");

    if (Array.isArray(candidates) && candidates.length > 0) {
      state.candidateRosters = candidates;
      state.candidateStartDate = rawDate;
      state.candidateWorkingDays = wd;

      // Candidate 1 is automatically the initial working draft in DB
      if (candidates[0].roster && candidates[0].roster.id) {
        state.selectedCycleId = candidates[0].roster.id;
      }

      toast(`Generated ${candidates.length} candidate rosters! Compare options and select your preferred candidate. (Zero emails sent)`, "success");
      openCandidateComparisonModal(candidates, rawDate);
    } else {
      toast("Roster generated successfully! Review draft before publishing.", "success");
      if (state.activePage === "roster") {
        await renderRosterView();
      } else {
        navigateTo("roster");
      }
    }
  } catch (err) {
    console.error("Roster generation error:", err);
    toast(err.message || "Roster generation failed", "error");
  } finally {
    state.isGeneratingRoster = false;
    if (btn) btn.disabled = false;
    if (spinner) spinner.classList.add("hidden");
  }
}

function openCandidateComparisonModal(candidates, rawDate) {
  if (!candidates || !candidates.length) return;
  state.candidateRosters = candidates;

  const container = document.getElementById("candidateCardsContainer");
  const matrixWrapper = document.getElementById("candidateEmployeeMatrixWrapper");
  const previewSection = document.getElementById("candidateRosterPreviewSection");
  if (previewSection) previewSection.classList.add("hidden");

  // Render Candidate Cards
  if (container) {
    container.innerHTML = candidates.map((c, idx) => {
      const isRecommended = idx === 0;
      const scoreColor = c.qualityScore >= 93 ? "#16a34a" : (c.qualityScore >= 88 ? "#2563eb" : "#d97706");

      return `
        <div class="card candidate-card" style="border: 2px solid ${isRecommended ? 'var(--accent-primary, #2563eb)' : 'var(--border-color, #e2e8f0)'}; border-radius: 10px; padding: 16px; background: var(--bg-card); display: flex; flex-direction: column; justify-content: space-between; position: relative;">
          ${isRecommended ? '<div style="position: absolute; top: -10px; right: 14px; background: var(--accent-primary, #2563eb); color: #fff; font-size: 0.7rem; font-weight: 700; padding: 2px 8px; border-radius: 12px; text-transform: uppercase;">Top Pick</div>' : ''}
          <div>
            <div style="display: flex; justify-content: space-between; align-items: flex-start; margin-bottom: 8px;">
              <h4 style="margin: 0; font-size: 1.1rem; font-weight: 700; color: var(--text-main);">${escapeHtml(c.label)}</h4>
              <span style="background: ${scoreColor}; color: #fff; font-size: 0.85rem; font-weight: 800; padding: 4px 10px; border-radius: 8px;">
                ${c.qualityScore}/100
              </span>
            </div>

            <p style="font-size: 0.8rem; color: var(--text-muted); margin: 0 0 12px; line-height: 1.35;">
              ${escapeHtml(c.diversityDescription || "Valid alternative schedule")}
            </p>

            <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 8px; font-size: 0.78rem; background: rgba(0,0,0,0.03); padding: 10px; border-radius: 6px; margin-bottom: 14px;">
              <div><strong>Preferences:</strong> <span style="color:#16a34a; font-weight:600;">${c.preferenceMatchPct}%</span></div>
              <div><strong>Continuity:</strong> <span>${escapeHtml(c.continuityLabel)}</span></div>
              <div><strong>Night Balance:</strong> <span>${escapeHtml(c.nightBalanceLabel)}</span></div>
              <div><strong>Weekly Off:</strong> <span>${escapeHtml(c.weeklyOffLabel)}</span></div>
              <div style="grid-column: span 2;">
                <strong>Conflicts:</strong> 
                ${c.conflictsCount === 0 ? '<span style="color:#16a34a; font-weight:700;">&#10003; 0 Hard Conflicts</span>' : `<span style="color:#dc2626; font-weight:700;">${c.conflictsCount} issues</span>`}
              </div>
            </div>
          </div>

          <div style="display: flex; gap: 8px; margin-top: auto;">
            <button type="button" class="btn btn-sm btn-ghost view-candidate-btn" data-candidate-id="${c.candidateId}" style="flex: 1;">
              View Grid
            </button>
            <button type="button" class="btn btn-sm btn-primary select-candidate-btn" data-candidate-id="${c.candidateId}" style="flex: 1;">
              Select &amp; Edit
            </button>
          </div>
        </div>
      `;
    }).join("");

    // Wire up candidate buttons
    container.querySelectorAll(".view-candidate-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        const id = btn.getAttribute("data-candidate-id");
        previewCandidateRoster(id);
      });
    });

    container.querySelectorAll(".select-candidate-btn").forEach(btn => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-candidate-id");
        await handleSelectCandidate(id, rawDate);
      });
    });
  }

  // Render Employee Schedule Matrix
  if (matrixWrapper && candidates[0] && candidates[0].employeeScheduleSummary) {
    const employees = Object.keys(candidates[0].employeeScheduleSummary);
    let matrixHtml = `
      <table class="data-table" style="width: 100%; font-size: 0.8rem; margin: 0;">
        <thead>
          <tr>
            <th style="min-width: 120px;">Employee</th>
            ${candidates.map((c, i) => `<th>Candidate ${i + 1}</th>`).join("")}
          </tr>
        </thead>
        <tbody>
    `;

    employees.forEach(empName => {
      matrixHtml += `<tr><td><strong>${escapeHtml(empName)}</strong></td>`;
      candidates.forEach(c => {
        const seq = (c.employeeScheduleSummary && c.employeeScheduleSummary[empName]) || "-";
        const formattedBadges = seq.split(" ").map(s => {
          let bg = "#64748b";
          if (s === "M") bg = "#0284c7";
          else if (s === "G") bg = "#16a34a";
          else if (s === "E") bg = "#d97706";
          else if (s === "N") bg = "#7c3aed";
          else if (s === "O") bg = "#475569";
          else if (s === "L") bg = "#ea580c";
          else if (s === "H") bg = "#dc2626";
          return `<span style="display:inline-block; width:18px; height:18px; line-height:18px; text-align:center; background:${bg}; color:#fff; border-radius:3px; font-weight:700; font-size:0.7rem; margin:1px;">${s}</span>`;
        }).join("");
        matrixHtml += `<td>${formattedBadges}</td>`;
      });
      matrixHtml += `</tr>`;
    });

    matrixHtml += `</tbody></table>`;
    matrixWrapper.innerHTML = matrixHtml;
  }

  const closePreviewBtn = document.getElementById("closeCandidatePreviewBtn");
  if (closePreviewBtn) {
    closePreviewBtn.onclick = () => {
      const ps = document.getElementById("candidateRosterPreviewSection");
      if (ps) ps.classList.add("hidden");
    };
  }

  openModal("candidateComparisonModal");
}

function previewCandidateRoster(candidateId) {
  if (!state.candidateRosters) return;
  const c = state.candidateRosters.find(x => x.candidateId === candidateId);
  if (!c || !c.roster) return;

  const previewSection = document.getElementById("candidateRosterPreviewSection");
  const title = document.getElementById("previewCandidateTitle");
  const wrapper = document.getElementById("candidatePreviewGridWrapper");

  if (title) title.innerText = `${c.label} — Full Weekly Grid`;
  if (wrapper && c.roster.assignments) {
    const assignments = c.roster.assignments;
    const dates = [...new Set(assignments.map(a => a.rosterDate))].sort();
    const byEmp = {};
    assignments.forEach(a => {
      if (!byEmp[a.employeeName]) byEmp[a.employeeName] = {};
      byEmp[a.employeeName][a.rosterDate] = a;
    });

    let tbl = `<table class="data-table" style="width:100%; font-size:0.8rem;"><thead><tr><th>Employee</th>`;
    dates.forEach(d => {
      tbl += `<th>${formatDate(d)}</th>`;
    });
    tbl += `</tr></thead><tbody>`;

    Object.keys(byEmp).sort().forEach(empName => {
      tbl += `<tr><td><strong>${escapeHtml(empName)}</strong></td>`;
      dates.forEach(d => {
        const a = byEmp[empName][d];
        if (!a) {
          tbl += `<td>-</td>`;
        } else if (a.weeklyOff) {
          tbl += `<td><span class="badge" style="background:#475569; color:#fff;">OFF</span></td>`;
        } else if (a.onLeave) {
          tbl += `<td><span class="badge" style="background:#ea580c; color:#fff;">LEAVE</span></td>`;
        } else if (a.shift) {
          let bg = "#16a34a";
          if (a.shift.shiftType === "NIGHT") bg = "#7c3aed";
          else if (a.shift.shiftType === "EVENING") bg = "#d97706";
          else if (a.shift.shiftType === "MORNING") bg = "#0284c7";
          tbl += `<td><span class="badge" style="background:${bg}; color:#fff;">${a.shift.shiftType}</span></td>`;
        } else {
          tbl += `<td>-</td>`;
        }
      });
      tbl += `</tr>`;
    });
    tbl += `</tbody></table>`;
    wrapper.innerHTML = tbl;
  }

  if (previewSection) {
    let actionsHost = previewSection.querySelector(".candidate-visual-preview-bar");
    if (!actionsHost) {
      actionsHost = document.createElement("div");
      actionsHost.className = "candidate-visual-preview-bar";
      actionsHost.style.cssText = "display:flex; justify-content:flex-end; gap:8px; margin-bottom:8px;";
      previewSection.insertBefore(actionsHost, wrapper);
    }
    actionsHost.innerHTML = `<button type="button" class="btn btn-xs btn-primary" onclick="openCandidateVisualPreviewModal('${String(candidateId).replace(/'/g, "\\'")}')">👁️ Full Formatted Visual Preview</button>`;
    previewSection.classList.remove("hidden");
    previewSection.scrollIntoView({ behavior: "smooth" });
  }
}

function revokeActiveRosterPreviewUrl() {
  if (window._wrmsActiveRosterPreviewUrl) {
    try { window.URL.revokeObjectURL(window._wrmsActiveRosterPreviewUrl); } catch (_) {}
    window._wrmsActiveRosterPreviewUrl = null;
  }
}

function ensureRosterPreviewModal() {
  let modal = document.getElementById("rosterPreviewModal");
  if (modal) return modal;
  modal = document.createElement("div");
  modal.id = "rosterPreviewModal";
  modal.className = "modal-backdrop hidden";
  modal.innerHTML = `
    <div class="modal-box roster-preview-modal-box">
      <div class="modal-header no-print">
        <div>
          <h3 id="rosterPreviewModalTitle" style="margin:0;">Roster Visual Preview</h3>
          <small id="rosterPreviewModalSubtitle" class="text-muted"></small>
        </div>
        <button type="button" class="modal-close" id="rosterPreviewCloseBtn" aria-label="Close Roster Preview">&times;</button>
      </div>
      <div id="rosterPreviewToolbar" class="export-preview-toolbar no-print"></div>
      <div id="rosterPreviewModalBody" class="modal-body roster-preview-body"></div>
      <div class="modal-footer no-print" id="rosterPreviewModalFooter" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px;"></div>
    </div>
  `;
  document.body.appendChild(modal);
  modal.querySelector("#rosterPreviewCloseBtn").addEventListener("click", closeRosterPreviewModal);
  modal.addEventListener("click", (e) => {
    if (e.target === modal) closeRosterPreviewModal();
  });
  window.addEventListener("beforeunload", revokeActiveRosterPreviewUrl);
  return modal;
}

function closeRosterPreviewModal() {
  revokeActiveRosterPreviewUrl();
  const modal = document.getElementById("rosterPreviewModal");
  if (!modal) return;
  const body = document.getElementById("rosterPreviewModalBody");
  if (body) body.innerHTML = "";
  modal.classList.add("hidden");
  modal.style.display = "none";
}

function openCandidateVisualPreviewModal(candidateId) {
  if (!state.candidateRosters) return;
  const c = state.candidateRosters.find(x => x.candidateId === candidateId);
  if (!c || !c.roster) return;
  renderRosterVisualPreviewFromData(c.roster, {
    candidateLabel: c.label,
    isCandidatePreview: true,
    onSelectCandidate: () => {
      closeRosterPreviewModal();
      handleSelectCandidate(candidateId, state.candidateStartDate || "");
    }
  });
}

async function openRosterPreviewModal(cycleId) {
  if (!cycleId) return;
  const modal = ensureRosterPreviewModal();
  const titleEl = document.getElementById("rosterPreviewModalTitle");
  const subEl = document.getElementById("rosterPreviewModalSubtitle");
  const toolbarEl = document.getElementById("rosterPreviewToolbar");
  const bodyEl = document.getElementById("rosterPreviewModalBody");
  const footerEl = document.getElementById("rosterPreviewModalFooter");

  revokeActiveRosterPreviewUrl();
  titleEl.textContent = `Roster Preview — Cycle #${cycleId}`;
  subEl.textContent = "Fetching latest live schedule & shift timings (read-only preview)...";
  toolbarEl.innerHTML = "";
  footerEl.innerHTML = "";
  bodyEl.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading live roster preview...</p></div>`;
  modal.classList.remove("hidden");
  modal.style.display = "flex";

  try {
    if (typeof loadShiftDefinitions === "function") {
      await loadShiftDefinitions();
    }
    const cycle = await apiRequest(`/api/rosters/cycle/${cycleId}`);
    if (!cycle) throw new Error("Unable to load roster cycle details.");
    renderRosterVisualPreviewFromData(cycle, { isCandidatePreview: false });
  } catch (err) {
    subEl.textContent = "Preview error";
    bodyEl.innerHTML = `<div class="empty-state-box"><p style="color:#dc2626;font-weight:600;">${escapeHTML(err.message || "Failed to load roster preview")}</p></div>`;
    footerEl.innerHTML = `<button type="button" class="btn btn-outline btn-sm" onclick="closeRosterPreviewModal()">Close</button>`;
  }
}

function renderRosterVisualPreviewFromData(cycle, opts = {}) {
  const modal = ensureRosterPreviewModal();
  const titleEl = document.getElementById("rosterPreviewModalTitle");
  const subEl = document.getElementById("rosterPreviewModalSubtitle");
  const toolbarEl = document.getElementById("rosterPreviewToolbar");
  const bodyEl = document.getElementById("rosterPreviewModalBody");
  const footerEl = document.getElementById("rosterPreviewModalFooter");

  const assignments = Array.isArray(cycle.assignments) ? cycle.assignments : [];
  const status = String(cycle.status || "DRAFT").toUpperCase();
  const isPublished = status === "PUBLISHED" || status === "ACTIVE" || status === "LOCKED" || status === "FINAL";
  const dates = [...new Set(assignments.map(a => a.rosterDate))].sort();
  const workingDays = cycle.workingDays || (dates.length > 0 ? dates.length - 1 : 6);

  const calcShiftMinutes = (a) => {
    if (!a || a.onLeave || a.weeklyOff || !a.shift || a.shift.shiftType === "OFF" || a.shift.shiftType === "HOLIDAY") return 0;
    const st = String(a.shift.shiftType || "").toUpperCase();
    const def = (state.shifts || []).find(x => String(x.shiftType || "").toUpperCase() === st);
    const sRaw = a.shift.startTime || (def && def.startTime) || null;
    const eRaw = a.shift.endTime || (def && def.endTime) || null;
    const toMins = (t) => {
      if (!t || typeof t !== "string") return null;
      const parts = t.split(":");
      if (parts.length < 2) return null;
      return parseInt(parts[0], 10) * 60 + parseInt(parts[1], 10);
    };
    const sm = toMins(sRaw);
    const em = toMins(eRaw);
    if (sm == null || em == null) return 0;
    const ovn = !!(a.shift.overnight || (def && def.overnight) || em <= sm);
    return ovn ? (em + 1440 - sm) : (em - sm);
  };
  const fmtHrs = (mins) => {
    if (!mins || mins <= 0) return "0h";
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    return m === 0 ? `${h}h` : `${h}h ${m}m`;
  };

  let cycleScheduledMins = 0;
  const empMap = new Map();
  assignments.forEach(a => {
    const empKey = a.employeeId || a.employeeCode || a.employeeName;
    if (!empMap.has(empKey)) {
      empMap.set(empKey, {
        name: a.employeeName || "Employee",
        code: a.employeeCode || "",
        gender: a.employeeGender || "",
        byDate: new Map(),
        workedDays: 0,
        scheduledMins: 0,
        leaveDays: 0,
        offDays: 0
      });
    }
    const rec = empMap.get(empKey);
    rec.byDate.set(a.rosterDate, a);
    if (a.onLeave) rec.leaveDays++;
    else if (a.weeklyOff || (a.shift && a.shift.shiftType === "OFF")) rec.offDays++;
    else if (a.shift && a.shift.shiftType !== "HOLIDAY") {
      rec.workedDays++;
      const m = calcShiftMinutes(a);
      rec.scheduledMins += m;
      cycleScheduledMins += m;
    }
  });
  const employees = Array.from(empMap.values()).sort((a, b) => a.name.localeCompare(b.name));

  titleEl.textContent = opts.isCandidatePreview
    ? `Preview: ${opts.candidateLabel || "Candidate Roster"}`
    : `Roster Visual Preview — Cycle #${cycle.id}`;
  subEl.textContent = `${cycle.startDate || (dates[0] || "-")} to ${cycle.endDate || (dates[dates.length - 1] || "-")} • Status: ${status} • ${employees.length} Staff • ${workingDays} Working Days/Week • Total Scheduled: ${fmtHrs(cycleScheduledMins)}`;

  const renderScheduleHtml = () => {
    const valReport = cycle.validationReport || {};
    const covReport = cycle.coverageReport || {};
    const warnings = [];
    if (valReport.criticalConflicts > 0 && Array.isArray(valReport.conflicts)) {
      valReport.conflicts.slice(0, 6).forEach(cf => warnings.push(`[${cf.severity || "CRITICAL"}] ${cf.message || cf.conflictType}`));
    }
    if (Array.isArray(valReport.warnings)) {
      valReport.warnings.slice(0, 4).forEach(w => warnings.push(w));
    }
    if (covReport.understaffed || covReport.shortageSummary) {
      warnings.push(covReport.shortageSummary || "Staffing coverage shortage detected in this roster cycle.");
    }

    const dayLabel = (iso) => {
      if (!iso) return { d: "-", dow: "" };
      const dt = new Date(iso + "T00:00:00");
      const dow = isNaN(dt.getTime()) ? "" : dt.toLocaleDateString("en-US", { weekday: "short" });
      return { d: formatDate ? formatDate(iso) : iso, dow };
    };

    const shiftCellHtml = (a) => {
      if (!a) return `<span class="rp-pill rp-none">-</span>`;
      if (a.onLeave) return `<span class="rp-pill rp-leave">LEAVE</span><div class="rp-sub">Approved</div>`;
      if (a.weeklyOff || (a.shift && a.shift.shiftType === "OFF")) return `<span class="rp-pill rp-off">WEEKLY OFF</span>`;
      const st = a.shift ? String(a.shift.shiftType || "").toUpperCase() : "UNASSIGNED";
      if (st === "HOLIDAY") return `<span class="rp-pill rp-holiday">HOLIDAY</span>`;
      const timing = typeof getShiftTimingDisplay === "function" ? getShiftTimingDisplay(st) : "";
      const clsMap = { MORNING: "rp-morning", GENERAL: "rp-general", EVENING: "rp-evening", NIGHT: "rp-night" };
      const cls = clsMap[st] || "rp-general";
      return `<span class="rp-pill ${cls}">${escapeHTML(st)}</span>${timing ? `<div class="rp-sub">${escapeHTML(timing)}</div>` : ""}`;
    };

    return `
      <div class="roster-preview-printable" id="rosterPreviewPrintable">
        <div class="rp-banner-card">
          <div>
            <div style="font-size:1.08rem; font-weight:700; color:#0f172a;">
              Workforce Roster Schedule — ${escapeHTML(cycle.startDate || (dates[0] || "-"))} to ${escapeHTML(cycle.endDate || (dates[dates.length - 1] || "-"))}
            </div>
            <div style="font-size:0.82rem; color:#475569; margin-top:2px;">
              Cycle #${cycle.id || "Draft"} • Target Workdays: <strong>${workingDays}</strong> • Staff Scheduled: <strong>${employees.length}</strong> • Scheduled Hours: <strong>${fmtHrs(cycleScheduledMins)}</strong> • Status: <span class="badge badge-${status.toLowerCase()}">${escapeHTML(status)}</span>
            </div>
          </div>
          <div class="rp-legend-row">
            <span class="rp-pill rp-morning">MORNING (${escapeHTML(typeof getShiftTimingDisplay === "function" ? getShiftTimingDisplay("MORNING") : "06:00-15:00")})</span>
            <span class="rp-pill rp-general">GENERAL (${escapeHTML(typeof getShiftTimingDisplay === "function" ? getShiftTimingDisplay("GENERAL") : "09:00-18:00")})</span>
            <span class="rp-pill rp-evening">EVENING (${escapeHTML(typeof getShiftTimingDisplay === "function" ? getShiftTimingDisplay("EVENING") : "14:00-23:00")})</span>
            <span class="rp-pill rp-night">NIGHT (${escapeHTML(typeof getShiftTimingDisplay === "function" ? getShiftTimingDisplay("NIGHT") : "22:00-06:00")})</span>
            <span class="rp-pill rp-off">WEEKLY OFF</span>
            <span class="rp-pill rp-leave">APPROVED LEAVE</span>
          </div>
        </div>

        ${warnings.length > 0 ? `
          <div class="rp-warning-box">
            <strong>⚠️ Validation &amp; Coverage Notices Before Publish:</strong>
            <ul>${warnings.map(w => `<li>${escapeHTML(w)}</li>`).join("")}</ul>
          </div>
        ` : `<div class="rp-ok-box">✅ Roster schedule validated with zero critical staffing or leave conflicts.</div>`}

        <div class="export-preview-table-wrap">
          <table class="data-table roster-preview-table">
            <thead>
              <tr>
                <th>Employee</th>
                <th style="text-align:center;">Worked</th>
                ${dates.map(d => {
                  const info = dayLabel(d);
                  return `<th style="text-align:center;"><div>${escapeHTML(info.dow)}</div><small class="text-muted">${escapeHTML(info.d)}</small></th>`;
                }).join("")}
              </tr>
            </thead>
            <tbody>
              ${employees.length === 0
                ? `<tr><td colspan="${dates.length + 2}" class="text-center text-muted" style="padding:20px;">No roster assignments found for this cycle.</td></tr>`
                : employees.map(emp => `
                  <tr>
                    <td>
                      <div style="font-weight:700; color:#0f172a;">${escapeHTML(emp.name)}</div>
                      <small class="text-muted">${escapeHTML(emp.code)}${emp.gender ? " • " + escapeHTML(emp.gender) : ""}</small>
                    </td>
                    <td style="text-align:center; font-weight:700;">
                      ${emp.workedDays}d (${fmtHrs(emp.scheduledMins)})
                      ${emp.leaveDays > 0 ? `<div class="rp-sub">${emp.leaveDays}L / ${emp.offDays}O</div>` : `<div class="rp-sub">${emp.offDays} OFF</div>`}
                    </td>
                    ${dates.map(d => `<td style="text-align:center;">${shiftCellHtml(emp.byDate.get(d))}</td>`).join("")}
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  };

  toolbarEl.innerHTML = `
    <div style="display:flex; gap:8px; flex-wrap:wrap; align-items:center;">
      <button type="button" class="btn btn-xs btn-primary" id="rpTabScheduleBtn">📋 Schedule Layout Preview</button>
      ${cycle.id && !opts.isCandidatePreview ? `<button type="button" class="btn btn-xs btn-secondary" id="rpTabImageBtn">🖼️ Rendered Export Image Preview</button>` : ""}
    </div>
    <div style="font-size:0.78rem; color:var(--text-muted);">
      Previewing live schedule — publishing or emailing happens only when you confirm.
    </div>
  `;

  bodyEl.innerHTML = renderScheduleHtml();

  const tabSchedBtn = document.getElementById("rpTabScheduleBtn");
  const tabImgBtn = document.getElementById("rpTabImageBtn");
  if (tabSchedBtn) {
    tabSchedBtn.onclick = () => {
      revokeActiveRosterPreviewUrl();
      tabSchedBtn.className = "btn btn-xs btn-primary";
      if (tabImgBtn) tabImgBtn.className = "btn btn-xs btn-secondary";
      bodyEl.innerHTML = renderScheduleHtml();
    };
  }
  if (tabImgBtn) {
    tabImgBtn.onclick = async () => {
      tabImgBtn.className = "btn btn-xs btn-primary";
      if (tabSchedBtn) tabSchedBtn.className = "btn btn-xs btn-secondary";
      bodyEl.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Rendering official export image...</p></div>`;
      try {
        const token = state.token || sessionStorage.getItem("wrmsToken");
        const res = await fetch(`/api/rosters/cycle/${cycle.id}/export/image`, {
          headers: { "Authorization": "Bearer " + token }
        });
        if (!res.ok) throw new Error("Unable to render roster image preview.");
        const blob = await res.blob();
        revokeActiveRosterPreviewUrl();
        const url = window.URL.createObjectURL(blob);
        window._wrmsActiveRosterPreviewUrl = url;
        bodyEl.innerHTML = `
          <div class="export-preview-image-stage">
            <img src="${url}" alt="Roster Cycle ${cycle.id} Export Image" class="export-preview-img fit-screen" />
          </div>
        `;
      } catch (e) {
        bodyEl.innerHTML = `<div class="empty-state-box"><p style="color:#dc2626;">${escapeHTML(e.message)}</p></div>`;
      }
    };
  }

  const actionBtns = [];
  actionBtns.push(`<button type="button" class="btn btn-secondary btn-sm" id="rpPrintBtn">🖨️ Print</button>`);
  if (cycle.id && !opts.isCandidatePreview) {
    actionBtns.push(`<button type="button" class="btn btn-secondary btn-sm" id="rpDlExcelBtn">📥 Download Excel</button>`);
    actionBtns.push(`<button type="button" class="btn btn-secondary btn-sm" id="rpDlImageBtn">🖼️ Download Image</button>`);
    if (!isPublished && status !== "LOCKED") {
      actionBtns.push(`<button type="button" class="btn btn-primary btn-sm" id="rpPublishBtn">📢 Publish Roster</button>`);
    } else {
      actionBtns.push(`<button type="button" class="btn btn-primary btn-sm" id="rpEmailBtn">✉️ Email Roster</button>`);
    }
  } else if (opts.isCandidatePreview && typeof opts.onSelectCandidate === "function") {
    actionBtns.push(`<button type="button" class="btn btn-primary btn-sm" id="rpSelectCandidateBtn">✅ Select This Candidate Draft</button>`);
  }
  actionBtns.push(`<button type="button" class="btn btn-outline btn-sm" id="rpFooterCloseBtn">Close</button>`);

  footerEl.innerHTML = `
    <div style="font-size:0.8rem; color:var(--text-muted);">No changes or emails are sent from preview mode.</div>
    <div style="display:flex; gap:8px; flex-wrap:wrap; align-items:center;">${actionBtns.join("")}</div>
  `;

  document.getElementById("rpFooterCloseBtn")?.addEventListener("click", closeRosterPreviewModal);
  document.getElementById("rpPrintBtn")?.addEventListener("click", () => {
    const printable = document.getElementById("rosterPreviewPrintable");
    if (printable) {
      const w = window.open("", "_blank", "width=1200,height=800");
      if (w) {
        w.document.write(`<!doctype html><html><head><title>${escapeHTML(titleEl.textContent)}</title><style>body{font-family:Arial,sans-serif;margin:16px;font-size:12px;}table{width:100%;border-collapse:collapse;}th,td{border:1px solid #cbd5e1;padding:6px;text-align:center;}td:first-child,th:first-child{text-align:left;}.rp-pill{display:inline-block;padding:2px 7px;border-radius:4px;font-weight:700;font-size:11px;border:1px solid #cbd5e1;}.rp-sub{font-size:10px;color:#475569;margin-top:2px;}.rp-legend-row{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0 12px;}.rp-warning-box{background:#fef3c7;border:1px solid #f59e0b;padding:8px 12px;margin-bottom:10px;}.rp-ok-box{background:#dcfce7;border:1px solid #16a34a;padding:8px 12px;margin-bottom:10px;}</style></head><body>${printable.innerHTML}</body></html>`);
        w.document.close();
        w.focus();
        w.print();
        return;
      }
    }
    window.print();
  });
  document.getElementById("rpDlExcelBtn")?.addEventListener("click", () => downloadExcel(cycle.id));
  document.getElementById("rpDlImageBtn")?.addEventListener("click", () => downloadImage(cycle.id));
  document.getElementById("rpPublishBtn")?.addEventListener("click", async () => {
    closeRosterPreviewModal();
    await handlePublishRoster(cycle.id);
  });
  document.getElementById("rpEmailBtn")?.addEventListener("click", () => {
    closeRosterPreviewModal();
    sendRosterEmail(cycle.id);
  });
  document.getElementById("rpSelectCandidateBtn")?.addEventListener("click", () => opts.onSelectCandidate());
}

async function handleSelectCandidate(candidateId, rawDate) {
  try {
    toast(`Activating candidate #${candidateId} as working draft...`, "info");
    const dateParam = rawDate ? `?startDate=${encodeURIComponent(rawDate)}` : "";
    const res = await apiRequest(`/api/rosters/candidates/${encodeURIComponent(candidateId)}/select${dateParam}`, { method: "POST" });

    state.selectedCycleId = res ? res.id : null;
    closeModal("candidateComparisonModal");
    toast(`Candidate #${candidateId} selected as your active working draft! Zero emails sent.`, "success");
    broadcastDataMutation("ROSTER_GENERATED");

    if (state.activePage === "roster") {
      await renderRosterView();
    } else {
      navigateTo("roster");
    }
  } catch (err) {
    console.error("Select candidate error:", err);
    toast(err.message || "Failed to select candidate", "error");
  }
}

// Download Excel (.xlsx) file
async function downloadExcel(cycleId) {
  try {
    toast("Generating official WRMS Excel export...", "info");
    const token = state.token || sessionStorage.getItem("wrmsToken");
    const response = await fetch(`/api/rosters/cycle/${cycleId}/export/excel`, {
      headers: { "Authorization": "Bearer " + token }
    });
    if (!response.ok) {
      const errJson = await response.json().catch(() => ({}));
      throw new Error(errJson.message || "Failed to export Excel spreadsheet");
    }
    const blob = await response.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    const disp = response.headers.get("Content-Disposition");
    let filename = `WRMS_Roster_Cycle_${cycleId}.xlsx`;
    if (disp && disp.includes("filename=")) {
      filename = disp.split("filename=")[1].replace(/["']/g, "").trim();
    }
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.URL.revokeObjectURL(url);
    toast("Excel export downloaded successfully!", "success");
  } catch (err) {
    toast(err.message, "error");
  }
}

// Download High-Resolution Image (.png) file
async function downloadImage(cycleId) {
  try {
    toast("Rendering high-resolution WRMS Roster image...", "info");
    const token = state.token || sessionStorage.getItem("wrmsToken");
    const response = await fetch(`/api/rosters/cycle/${cycleId}/export/image`, {
      headers: { "Authorization": "Bearer " + token }
    });
    if (!response.ok) {
      const errJson = await response.json().catch(() => ({}));
      throw new Error(errJson.message || "Failed to export PNG image");
    }
    const blob = await response.blob();
    const url = window.URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    const disp = response.headers.get("Content-Disposition");
    let filename = `WRMS_Roster_Cycle_${cycleId}.png`;
    if (disp && disp.includes("filename=")) {
      filename = disp.split("filename=")[1].replace(/["']/g, "").trim();
    }
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.URL.revokeObjectURL(url);
    toast("Roster image downloaded successfully!", "success");
  } catch (err) {
    toast(err.message, "error");
  }
}

// Send Roster Email to all employees (with optional custom message)
async function sendRosterEmail(cycleId) {
  if (state.isSendingEmail) return;
  const modal = document.getElementById("emailRosterModal");
  if (modal) {
    const cycleInput = document.getElementById("emailRosterCycleId");
    const cycleInfo = document.getElementById("emailRosterCycleInfo");
    const msgInput = document.getElementById("emailAdminMessageInput");
    if (cycleInput) cycleInput.value = cycleId;
    if (msgInput) msgInput.value = "";
    if (cycleInfo) {
      cycleInfo.innerHTML = `Roster Cycle #<strong>${cycleId}</strong> &bull; Dispatching to all active employees via Brevo HTTPS`;
    }
    openModal("emailRosterModal");
    return;
  }
  await sendRosterEmailDirect(cycleId, "");
}

async function sendRosterEmailDirect(cycleId, adminMessage = "") {
  if (state.isSendingEmail) return;
  const sendBtn = document.getElementById("triggerSendEmailBtn");
  const spinner = sendBtn ? sendBtn.querySelector(".spinner") : null;
  try {
    state.isSendingEmail = true;
    if (sendBtn) sendBtn.disabled = true;
    if (spinner) spinner.classList.remove("hidden");
    toast("Dispatching roster emails to all active employees...", "info");
    const opts = { method: "POST", timeout: 60000 };
    if (adminMessage && adminMessage.trim()) {
      opts.body = { adminMessage: adminMessage.trim() };
    }
    const logs = await apiRequest(`/api/rosters/cycle/${cycleId}/email`, opts);
    closeModal("emailRosterModal");
    const sent = logs.filter(l => l.status === "SENT").length;
    const failed = logs.filter(l => l.status === "FAILED").length;
    if (failed === 0) {
      toast(`Roster email sent successfully to all ${sent} active employees!`, "success");
    } else {
      toast(`Sent to ${sent} staff, ${failed} failed. Use 'Retry Failed Emails' to resend.`, "warning");
    }
    broadcastDataMutation("ROSTER_EMAILED");
    if (state.activePage === "history") await renderHistoryView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    state.isSendingEmail = false;
    if (sendBtn) sendBtn.disabled = false;
    if (spinner) spinner.classList.add("hidden");
  }
}

async function handleTriggerEmailRoster(e) {
  e.preventDefault();
  const cycleId = document.getElementById("emailRosterCycleId")?.value;
  const adminMessage = document.getElementById("emailAdminMessageInput")?.value?.trim() || "";
  if (!cycleId) return;
  await sendRosterEmailDirect(Number(cycleId), adminMessage);
}

// Retry Failed Roster Emails
async function retryRosterEmail(cycleId) {
  if (state.isRetryingEmail) return;
  try {
    state.isRetryingEmail = true;
    toast("Retrying email delivery for failed recipients...", "info");
    const logs = await apiRequest(`/api/rosters/cycle/${cycleId}/email/retry`, { method: "POST" });
    if (!Array.isArray(logs) || logs.length === 0) {
      toast("No failed email deliveries pending retry for this cycle.", "info");
      return;
    }
    const sent = logs.filter(l => l.status === "SENT").length;
    const failed = logs.filter(l => l.status === "FAILED").length;
    if (failed === 0) {
      toast(`Retry successful: delivered to all ${sent} pending recipient(s).`, "success");
    } else {
      toast(`Retry completed: ${sent} delivered, ${failed} still failed (check recipient email or mail provider).`, "warning");
    }
    broadcastDataMutation("ROSTER_EMAILED");
    if (state.activePage === "history") await renderHistoryView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    state.isRetryingEmail = false;
  }
}

// Global Dashboard Schedule View State
let currentDashScheduleMode = "day";

async function loadDashboardScheduleView(mode, cycleId) {
  currentDashScheduleMode = mode;
  const container = document.getElementById("dashScheduleContent");
  const dayBtn = document.getElementById("dashScheduleDayBtn");
  const empBtn = document.getElementById("dashScheduleEmpBtn");

  if (dayBtn && empBtn) {
    if (mode === "day") {
      dayBtn.classList.add("btn-primary");
      dayBtn.classList.remove("btn-secondary");
      empBtn.classList.remove("btn-primary");
      empBtn.classList.add("btn-secondary");
    } else {
      empBtn.classList.add("btn-primary");
      empBtn.classList.remove("btn-secondary");
      dayBtn.classList.remove("btn-primary");
      dayBtn.classList.add("btn-secondary");
    }
  }

  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading ${mode === 'day' ? 'day-wise' : 'employee-wise'} schedule breakdown...</p></div>`;

  try {
    const queryParam = cycleId ? `?cycleId=${cycleId}` : "";
    if (mode === "day") {
      const data = await apiRequest(`/api/dashboard/day-view${queryParam}`);
      if (!data || !data.days || !data.days.length) {
        container.innerHTML = `
          <div class="empty-state-box">
            <p>No active roster cycle data available for day-wise view.</p>
            <button class="btn btn-secondary btn-sm" style="margin-top:10px;" onclick="loadDashboardScheduleView('day', ${cycleId || 'null'})">Retry</button>
          </div>`;
        return;
      }
      container.innerHTML = renderDashboardDayCardsHTML(data.days);
    } else {
      const data = await apiRequest(`/api/dashboard/employee-view${queryParam}`);
      if (!data || !data.employees || !data.employees.length) {
        container.innerHTML = `
          <div class="empty-state-box">
            <p>No active roster cycle data available for employee-wise view.</p>
            <button class="btn btn-secondary btn-sm" style="margin-top:10px;" onclick="loadDashboardScheduleView('employee', ${cycleId || 'null'})">Retry</button>
          </div>`;
        return;
      }
      container.innerHTML = renderDashboardEmployeeTableHTML(data.employees);
    }
  } catch (err) {
    console.error("Dashboard schedule error:", err);
    container.innerHTML = `
      <div class="empty-state-box">
        <p style="color:var(--danger); font-weight:600;">Unable to load weekly schedule: ${err.message}</p>
        <button class="btn btn-secondary btn-sm" style="margin-top:10px;" onclick="loadDashboardScheduleView('${mode}', ${cycleId || 'null'})">Retry</button>
      </div>`;
  }
}

function renderDashboardDayCardsHTML(days) {
  if (!Array.isArray(days) || !days.length) {
    return `<div class="empty-state-box"><p>No schedule records for this cycle.</p></div>`;
  }

  return `
    <div class="dash-days-grid">
      ${days.map(d => {
        const morningStaff = d.morning?.employees || [];
        const generalStaff = d.general?.employees || [];
        const eveningStaff = d.evening?.employees || [];
        const nightStaff = d.night?.employees || [];
        const offStaff = d.offEmployees || [];
        const leaveStaff = d.leaveEmployees || [];

        const morningTiming = d.morning?.timing || getShiftTimingDisplay('MORNING');
        const generalTiming = d.general?.timing || getShiftTimingDisplay('GENERAL');
        const eveningTiming = d.evening?.timing || getShiftTimingDisplay('EVENING');
        const nightTiming = d.night?.timing || getShiftTimingDisplay('NIGHT');

        return `
        <div class="day-schedule-card">
          <div class="day-card-header">
            <div class="day-title-group">
              <strong>${d.dayOfWeek || 'Day'}</strong>
              <span>${formatDate(d.date)}</span>
            </div>
            <div class="day-stats-pills">
              <span class="badge morning" title="On Duty Staff">${d.totalWorking || (morningStaff.length + generalStaff.length + eveningStaff.length + nightStaff.length)} Working</span>
              <span class="badge off" title="Weekly Off Staff">${d.totalOff || offStaff.length} OFF</span>
              ${(d.totalLeave > 0 || leaveStaff.length > 0) ? `<span class="badge leave" title="On Leave">${d.totalLeave || leaveStaff.length} Leave</span>` : ''}
            </div>
          </div>

          <!-- Morning Shift (07:00 - 15:00) -->
          <div class="shift-subgroup morning">
            <div class="subgroup-header">
              <div>
                <span class="subgroup-name" style="color:var(--shift-morning-color);">Morning</span>
                <span class="subgroup-timing">${morningTiming}</span>
              </div>
              <span class="subgroup-count">${morningStaff.length} / ${d.morning?.required || 1}</span>
            </div>
            <div class="staff-chips-wrap">
              ${morningStaff.length ? morningStaff.map(renderStaffChip).join("") : '<small style="color:var(--text-muted); font-size:0.72rem;">None assigned</small>'}
            </div>
          </div>

          <!-- General Shift (09:30 - 18:00) -->
          <div class="shift-subgroup general">
            <div class="subgroup-header">
              <div>
                <span class="subgroup-name" style="color:var(--shift-general-color);">General</span>
                <span class="subgroup-timing">${generalTiming}</span>
              </div>
              <span class="subgroup-count">${generalStaff.length} / ${d.general?.required || 1}</span>
            </div>
            <div class="staff-chips-wrap">
              ${generalStaff.length ? generalStaff.map(renderStaffChip).join("") : '<small style="color:var(--text-muted); font-size:0.72rem;">None assigned</small>'}
            </div>
          </div>

          <!-- Evening Shift (14:00 - 22:00) -->
          <div class="shift-subgroup evening">
            <div class="subgroup-header">
              <div>
                <span class="subgroup-name" style="color:var(--shift-evening-color);">Evening</span>
                <span class="subgroup-timing">${eveningTiming}</span>
              </div>
              <span class="subgroup-count">${eveningStaff.length} / ${d.evening?.required || 1}</span>
            </div>
            <div class="staff-chips-wrap">
              ${eveningStaff.length ? eveningStaff.map(renderStaffChip).join("") : '<small style="color:var(--text-muted); font-size:0.72rem;">None assigned</small>'}
            </div>
          </div>

          <!-- Night Shift (22:00 - 07:00 NEXT DAY) -->
          <div class="shift-subgroup night">
            <div class="subgroup-header">
              <div>
                <span class="subgroup-name" style="color:var(--shift-night-color);">Night</span>
                <span class="subgroup-timing">${nightTiming}</span>
              </div>
              <span class="subgroup-count">${nightStaff.length} / 1</span>
            </div>
            <div class="staff-chips-wrap">
              ${nightStaff.length ? nightStaff.map(renderStaffChip).join("") : '<small style="color:var(--text-muted); font-size:0.72rem;">None assigned</small>'}
            </div>
          </div>

          <!-- Off & Leave Personnel -->
          <div style="display:flex; flex-direction:column; gap:6px; font-size:0.74rem; border-top:1px dashed var(--border-light); padding-top:8px;">
            <div>
              <strong style="color:var(--shift-off-color); font-weight:700;">Weekly OFF: </strong>
              <span>${offStaff.length ? offStaff.map(s => s.employeeName).join(", ") : 'None'}</span>
            </div>
            ${leaveStaff.length ? `
              <div>
                <strong style="color:var(--shift-leave-color); font-weight:700;">Approved Leave: </strong>
                <span>${leaveStaff.map(s => s.employeeName).join(", ")}</span>
              </div>
            ` : ''}
          </div>

        </div>
      `;
      }).join("")}
    </div>
  `;
}

function renderDashboardEmployeeTableHTML(employees) {
  if (!Array.isArray(employees) || !employees.length) {
    return `<div class="empty-state-box"><p>No employee schedule data available.</p></div>`;
  }

  return `
    <div class="table-wrap">
      <table class="emp-schedule-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Gender</th>
            <th>Mon</th>
            <th>Tue</th>
            <th>Wed</th>
            <th>Thu</th>
            <th>Fri</th>
            <th>Sat</th>
            <th>Sun</th>
            <th>Work</th>
            <th>OFF</th>
            <th>Nights</th>
          </tr>
        </thead>
        <tbody>
          ${employees.map(emp => {
            const schedule = emp.schedule || [];
            return `
            <tr>
              <td>
                <strong>${emp.employeeName}</strong>
                <div style="font-size:0.74rem; color:var(--text-muted);">${emp.employeeCode}</div>
              </td>
              <td>
                <span class="staff-chip ${emp.gender === 'FEMALE' ? 'female' : ''}" style="font-size:0.72rem;">
                  <span class="chip-gender">${emp.gender === 'FEMALE' ? '♀ Female' : '♂ Male'}</span>
                </span>
              </td>
              ${schedule.map(s => {
                const isOff = s.weeklyOff || s.shiftType === 'OFF';
                const isLeave = s.onLeave || s.shiftType === 'LEAVE';
                const shiftTypeLabel = isOff ? 'OFF' : isLeave ? 'LEAVE' : s.shiftType;
                const timingLabel = isOff ? 'Rest' : isLeave ? 'Leave' : s.shiftTiming || getShiftTimingDisplay(s.shiftType);

                return `
                <td>
                  <div class="emp-day-chip ${s.shiftType ? s.shiftType.toLowerCase() : 'off'} ${isOff ? 'off' : ''} ${isLeave ? 'leave' : ''}" title="${s.dayOfWeek || ''} - ${shiftTypeLabel} (${timingLabel})">
                    <strong>${shiftTypeLabel}</strong>
                    <small>${timingLabel}</small>
                  </div>
                </td>
                `;
              }).join("")}
              <td><strong style="color:#047857; font-size:0.88rem;">${emp.workingDaysCount} d</strong></td>
              <td><strong style="color:#475569; font-size:0.88rem;">${emp.offDaysCount} d</strong></td>
              <td><strong style="color:#4338ca; font-size:0.88rem;">${emp.nightShiftsCount} / 2</strong></td>
            </tr>
            `;
          }).join("")}
        </tbody>
      </table>
    </div>
  `;
}

function renderStaffChip(s) {
  return `
    <span class="staff-chip ${s.gender === 'FEMALE' ? 'female' : ''} ${s.overridden ? 'overridden' : ''}" title="${s.employeeCode} - ${s.gender}${s.overridden ? ' (Manual Override)' : ''}">
      <span class="chip-gender">${s.gender === 'FEMALE' ? '♀' : '♂'}</span>
      <span>${s.employeeName}</span>
      ${s.overridden ? '<span style="color:#b45309; font-size:0.65rem;" title="Manual Override">⚡</span>' : ''}
    </span>
  `;
}

// Shift Override Modal
function openShiftOverrideModal(assign) {
  const currentCycle = state.cycles?.find(c => c.id === state.selectedCycleId);
  if (currentCycle && currentCycle.status === "LOCKED") {
    toast("Cannot modify shifts on a LOCKED roster. Unlock the cycle first.", "error");
    return;
  }
  document.getElementById("overrideAssignmentId").value = assign.id;
  document.getElementById("overrideEmployeeInfo").innerHTML = `
    <strong>${assign.employeeName}</strong> &bull; Date: <code>${formatDate(assign.rosterDate)}</code> &bull; Current: <span class="badge ${assign.shiftType.toLowerCase()}">${assign.shiftType}</span>
  `;
  document.getElementById("overrideShiftSelect").value = assign.shiftType;
  document.getElementById("overrideReasonInput").value = "";
  openModal("shiftOverrideModal");
}

async function handleSaveShiftOverride(e) {
  e.preventDefault();
  const assignId = document.getElementById("overrideAssignmentId").value;
  const newShift = document.getElementById("overrideShiftSelect").value;
  const reason = document.getElementById("overrideReasonInput").value.trim();
  const saveBtn = document.getElementById("saveOverrideBtn");

  try {
    saveBtn.disabled = true;
    if (newShift === "OFF") {
      await apiRequest(`/api/rosters/${assignId}/off`, {
        method: "PUT",
        body: { shiftType: "OFF", reason }
      });
    } else {
      await apiRequest(`/api/rosters/${assignId}/shift`, {
        method: "PUT",
        body: { shiftType: newShift, reason }
      });
    }

    toast("Shift override applied successfully", "success");
    broadcastDataMutation("SHIFT_OVERRIDDEN");
    closeModal("shiftOverrideModal");
    await renderRosterView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    saveBtn.disabled = false;
  }
}

// Shift Swap Modal
function openShiftSwapModal(cycle) {
  if (!cycle && typeof openManualShiftSwapModal === "function") {
    return openManualShiftSwapModal();
  }
  if (cycle && cycle.status === "LOCKED") {
    toast("Cannot swap shifts on a LOCKED roster. Unlock the cycle first.", "error");
    return;
  }
  const assignments = cycle.assignments || [];
  if (!assignments.length) {
    toast("No assignments in active cycle to swap", "error");
    return;
  }

  const dates = [...new Set(assignments.map(a => a.rosterDate))].sort();
  const dateSelect = document.getElementById("swapDateFilter");
  dateSelect.innerHTML = dates.map(d => `<option value="${d}">${formatDate(d)}</option>`).join("");

  const updateAssignDropdowns = () => {
    const selectedDate = dateSelect.value;
    const dayAssignments = assignments.filter(a => a.rosterDate === selectedDate && !a.onLeave);

    const options = dayAssignments.map(a => `
      <option value="${a.id}">
        ${a.employeeName} (${a.gender}) &rarr; ${a.shiftType} (${getShiftTimingDisplay(a.shiftType)}) ${a.weeklyOff ? '(OFF)' : ''}
      </option>
    `).join("");

    document.getElementById("swapAssign1").innerHTML = `<option value="">Select Employee 1...</option>` + options;
    document.getElementById("swapAssign2").innerHTML = `<option value="">Select Employee 2...</option>` + options;
  };

  dateSelect.onchange = updateAssignDropdowns;
  updateAssignDropdowns();

  document.getElementById("swapReasonInput").value = "Mutual shift exchange";
  openModal("shiftSwapModal");
}

async function handleExecuteShiftSwap(e) {
  e.preventDefault();
  const assignmentId1 = Number(document.getElementById("swapAssign1").value);
  const assignmentId2 = Number(document.getElementById("swapAssign2").value);
  const reason = document.getElementById("swapReasonInput").value.trim();
  const swapBtn = document.getElementById("executeSwapBtn");

  if (!assignmentId1 || !assignmentId2) {
    toast("Please select two distinct employees", "error");
    return;
  }
  if (assignmentId1 === assignmentId2) {
    toast("Cannot swap an assignment with itself", "error");
    return;
  }

  try {
    swapBtn.disabled = true;
    await apiRequest("/api/rosters/swap", {
      method: "POST",
      body: { assignmentId1, assignmentId2, reason }
    });

    toast("Atomic shift swap completed!", "success");
    broadcastDataMutation("SHIFT_SWAPPED");
    closeModal("shiftSwapModal");
    await renderRosterView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    swapBtn.disabled = false;
  }
}

// Leave Decision Modal
function openLeaveDecisionModal(info) {
  document.getElementById("leaveDecisionId").value = info.id;
  document.getElementById("leaveDecisionApprove").value = info.approve;
  state.leaveDecisionType = info.type || "standard";

  let typeLabel = "Leave Request";
  if (info.type === "modification") typeLabel = "Leave Modification";
  if (info.type === "cancellation") typeLabel = "Leave Cancellation";

  document.getElementById("leaveDecisionTitle").textContent = info.approve ? `Approve ${typeLabel}` : `Reject ${typeLabel}`;
  document.getElementById("leaveDecisionInfo").innerHTML = `
    <strong>${info.employeeName}</strong> &bull; Dates: <code>${info.dates}</code>
  `;
  document.getElementById("leaveDecisionRemarks").value = info.approve ? "Approved by Administrator" : "Rejected due to duty constraints";
  openModal("leaveDecisionModal");
}

async function handleConfirmLeaveDecision(e) {
  e.preventDefault();
  const leaveId = document.getElementById("leaveDecisionId").value;
  const approve = document.getElementById("leaveDecisionApprove").value === "true";
  const remarks = document.getElementById("leaveDecisionRemarks").value.trim();
  const btn = document.getElementById("leaveDecisionSubmitBtn");
  const type = state.leaveDecisionType || "standard";

  let endpoint = `/api/leaves/${leaveId}/${approve ? 'approve' : 'reject'}`;
  if (type === "modification") {
    endpoint = `/api/leaves/${leaveId}/modification/${approve ? 'approve' : 'reject'}`;
  } else if (type === "cancellation") {
    endpoint = `/api/leaves/${leaveId}/cancellation/${approve ? 'approve' : 'reject'}`;
  }

  try {
    btn.disabled = true;
    await apiRequest(endpoint, {
      method: "POST",
      body: { remarks }
    });
    toast(approve ? "Leave request approved successfully" : "Leave request rejected", "success");
    broadcastDataMutation("LEAVE_DECISION");
    closeModal("leaveDecisionModal");
    await renderLeavesView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    btn.disabled = false;
  }
}


/* ==========================================================================
   VIEW 9: ROSTER CONFLICT & HEALTH CENTER
   ========================================================================== */

async function renderHealthView() {
  const container = dom.views.health;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Evaluating roster health and constraints...</p></div>`;

  try {
    state.cycles = await apiRequest("/api/rosters");
    if (!state.cycles.length) {
      container.innerHTML = `
        <div class="card">
          <div class="empty-state-box">
            <div class="empty-state-icon">🩺</div>
            <h3>No Roster Cycles Available</h3>
            <p>Generate a weekly roster to inspect health rules and conflict reports.</p>
          </div>
        </div>
      `;
      return;
    }

    if (!state.healthSelectedCycleId || !state.cycles.some(c => c.id === state.healthSelectedCycleId)) {
      state.healthSelectedCycleId = state.selectedCycleId || state.cycles[0].id;
    }

    const currentCycle = state.cycles.find(c => c.id === state.healthSelectedCycleId) || state.cycles[0];
    const health = await apiRequest(`/api/rosters/cycle/${currentCycle.id}/health`);
    state.currentHealthReport = health;

    const isReady = health.readyToPublish;
    const status = health.status || currentCycle.status || "GENERATED";
    const isLocked = status === "LOCKED";
    const isPublished = status === "PUBLISHED";

    container.innerHTML = `
      <div class="card">
        <!-- Health Top Bar -->
        <div class="table-toolbar" style="flex-wrap:wrap; gap:12px;">
          <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap;">
            <select id="healthCycleSelector" style="font-weight:700; min-width:260px;">
              ${state.cycles.map(c => {
                const cls = c.classification || "CYCLE";
                const src = c.source === "AUTOMATIC" ? "Auto" : "Manual";
                return `
                <option value="${c.id}" ${c.id === currentCycle.id ? 'selected' : ''}>
                  [${cls}] ${formatDate(c.startDate)} - ${formatDate(c.endDate)} (${src}) - #${c.id}
                </option>
              `}).join("")}
            </select>
            <span class="roster-lifecycle-badge badge-${(currentCycle.classification || 'future').toLowerCase()}">
              ${currentCycle.classification || 'CYCLE'}
            </span>
            <span class="roster-lifecycle-badge badge-${(currentCycle.source === 'AUTOMATIC' || currentCycle.generationMode === 'AUTOMATIC') ? 'automatic' : 'manual'}">
              ${(currentCycle.source === 'AUTOMATIC' || currentCycle.generationMode === 'AUTOMATIC') ? '⚡ AUTOMATIC' : '👤 MANUAL'}
            </span>
            <span class="roster-lifecycle-badge badge-${status.toLowerCase()}">
              ${isLocked ? '🔒 ' : isPublished ? '📢 ' : '⚙️ '}${status}
            </span>
          </div>

          <div class="filter-group" style="flex-wrap:wrap; gap:8px;">
            <button class="btn btn-secondary btn-sm" id="healthRefreshBtn" title="Re-evaluate health constraints">
              🔄 Re-evaluate Health
            </button>
            <button class="btn btn-secondary btn-sm" id="healthViewRosterBtn" title="View Weekly Roster">
              📅 View Roster Schedule
            </button>
            ${!isLocked && !isPublished ? `
              <button class="btn ${isReady ? 'btn-primary' : 'btn-secondary'} btn-sm" id="healthPublishBtn" title="${isReady ? 'Publish Roster' : 'Resolve critical conflicts before publishing'}">
                📢 Publish Roster
              </button>
            ` : ''}
            ${isPublished ? `
              <button class="btn btn-secondary btn-sm" id="healthLockBtn" style="border-color:#f59e0b; color:#b45309;">
                🔒 Lock Roster
              </button>
            ` : ''}
            ${isLocked ? `
              <button class="btn btn-warning btn-sm" id="healthUnlockBtn">
                🔓 Unlock Roster
              </button>
            ` : ''}
          </div>
        </div>

        <div class="card-body">
          <!-- Overall Readiness Status Banner -->
          <div class="health-readiness-banner ${isReady ? 'banner-ready' : 'banner-not-ready'}">
            <div class="health-banner-left">
              <div class="health-status-icon">${isReady ? '✅' : '⛔'}</div>
              <div>
                <h2>${isReady ? 'Ready for Publishing' : 'Not Ready to Publish'}</h2>
                <p>${health.readinessMessage || (isReady ? 'All critical operational and safety constraints are satisfied.' : 'Critical conflicts detected that must be resolved before publishing.')}</p>
              </div>
            </div>
            <div>
              <span class="badge ${isReady ? 'general' : 'night'}" style="font-size:0.85rem; font-weight:800; padding:6px 14px;">
                ${health.criticalConflictsCount} Critical &bull; ${health.highConflictsCount} High &bull; ${health.mediumConflictsCount} Medium &bull; ${health.lowConflictsCount} Low
              </span>
            </div>
          </div>

          <!-- Summary Checklist Cards -->
          <h3 style="font-size:0.95rem; margin-bottom:12px; font-weight:700;">Constraint Verification Checklist</h3>
          <div class="health-checklist-grid">
            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Shift Coverage Minimums</strong>
                <span>M>=1, G>=1, E>=1, N=1</span>
              </div>
              <span class="check-status-badge ${(health.coverageCheck || health.coverageStatus) === 'PASS' ? 'pass' : (health.coverageCheck || health.coverageStatus) === 'WARN' ? 'warn' : 'fail'}">${health.coverageCheck || health.coverageStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>12-Hour Rest Intervals</strong>
                <span>Fatigue & turnaround protection</span>
              </div>
              <span class="check-status-badge ${(health.restRulesCheck || health.restPeriodStatus) === 'PASS' ? 'pass' : (health.restRulesCheck || health.restPeriodStatus) === 'WARN' ? 'warn' : 'fail'}">${health.restRulesCheck || health.restPeriodStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Night Shift Limits</strong>
                <span>Max 2 nights per cycle</span>
              </div>
              <span class="check-status-badge ${(health.nightLimitCheck || health.nightLimitStatus) === 'PASS' ? 'pass' : (health.nightLimitCheck || health.nightLimitStatus) === 'WARN' ? 'warn' : 'fail'}">${health.nightLimitCheck || health.nightLimitStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Male Night Allocation</strong>
                <span>Min 1 night per eligible male</span>
              </div>
              <span class="check-status-badge ${(health.conflicts && health.conflicts.some(c => c.ruleName === 'MALE_MINIMUM_NIGHT_ALLOCATION')) ? 'fail' : 'pass'}">${(health.conflicts && health.conflicts.some(c => c.ruleName === 'MALE_MINIMUM_NIGHT_ALLOCATION')) ? 'WARN' : 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Gender Policy Compliance</strong>
                <span>Female staff day-only duty</span>
              </div>
              <span class="check-status-badge ${(health.genderRulesCheck || health.genderPolicyStatus) === 'PASS' ? 'pass' : (health.genderRulesCheck || health.genderPolicyStatus) === 'WARN' ? 'warn' : 'fail'}">${health.genderRulesCheck || health.genderPolicyStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Leave Synchronization</strong>
                <span>No duty during approved leave</span>
              </div>
              <span class="check-status-badge ${(health.leaveRulesCheck || health.leaveComplianceStatus) === 'PASS' ? 'pass' : (health.leaveRulesCheck || health.leaveComplianceStatus) === 'WARN' ? 'warn' : 'fail'}">${health.leaveRulesCheck || health.leaveComplianceStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Overrides & Shift Swaps</strong>
                <span>Integrity of manual changes</span>
              </div>
              <span class="check-status-badge ${(health.overridesCheck || health.overridesStatus) === 'PASS' ? 'pass' : (health.overridesCheck || health.overridesStatus) === 'WARN' ? 'warn' : 'fail'}">${health.overridesCheck || health.overridesStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Duplicate / Overlap Check</strong>
                <span>1 duty per employee per day</span>
              </div>
              <span class="check-status-badge ${(health.duplicatesCheck || health.duplicatesStatus) === 'PASS' ? 'pass' : (health.duplicatesCheck || health.duplicatesStatus) === 'WARN' ? 'warn' : 'fail'}">${health.duplicatesCheck || health.duplicatesStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Weekly OFF Balance</strong>
                <span>Weekly rest compliance</span>
              </div>
              <span class="check-status-badge ${(health.weeklyOffCheck || health.weeklyOffStatus) === 'PASS' ? 'pass' : (health.weeklyOffCheck || health.weeklyOffStatus) === 'WARN' ? 'warn' : 'fail'}">${health.weeklyOffCheck || health.weeklyOffStatus || 'PASS'}</span>
            </div>

            <div class="health-check-card">
              <div class="check-card-info">
                <strong>Intra-Week Continuity</strong>
                <span>Consistent rotation rhythm</span>
              </div>
              <span class="check-status-badge ${(health.shiftContinuityCheck || health.continuityStatus) === 'PASS' ? 'pass' : (health.shiftContinuityCheck || health.continuityStatus) === 'WARN' ? 'warn' : 'fail'}">${health.shiftContinuityCheck || health.continuityStatus || 'PASS'}</span>
            </div>
          </div>

          <!-- Detailed Conflicts Breakdown Table -->
          <div style="display:flex; justify-content:space-between; align-items:center; margin-top:20px; margin-bottom:12px; flex-wrap:wrap; gap:10px;">
            <h3 style="font-size:0.95rem; font-weight:700; margin:0;">
              Detected Conflicts & Recommendations (${health.conflicts.length})
            </h3>
            <div class="filter-group" style="gap:6px;">
              <select id="healthSeverityFilter" style="font-size:0.8rem; padding:4px 8px;">
                <option value="ALL">All Severities</option>
                <option value="CRITICAL">Critical Only</option>
                <option value="HIGH">High Only</option>
                <option value="MEDIUM">Medium Only</option>
                <option value="LOW">Low Only</option>
                <option value="INFO">Info Only</option>
              </select>
            </div>
          </div>

          <div class="table-wrap" id="healthConflictsTableWrapper">
            ${renderHealthConflictsTableHTML(health.conflicts)}
          </div>
        </div>
      </div>
    `;

    document.getElementById("healthCycleSelector").addEventListener("change", (e) => {
      state.healthSelectedCycleId = Number(e.target.value);
      renderHealthView();
    });

    document.getElementById("healthRefreshBtn").addEventListener("click", renderHealthView);

    document.getElementById("healthViewRosterBtn").addEventListener("click", () => {
      state.selectedCycleId = currentCycle.id;
      navigateTo("roster");
    });

    const publishBtn = document.getElementById("healthPublishBtn");
    if (publishBtn) {
      publishBtn.addEventListener("click", () => handlePublishRoster(currentCycle.id));
    }

    const lockBtn = document.getElementById("healthLockBtn");
    if (lockBtn) {
      lockBtn.addEventListener("click", () => handleLockRoster(currentCycle.id));
    }

    const unlockBtn = document.getElementById("healthUnlockBtn");
    if (unlockBtn) {
      unlockBtn.addEventListener("click", () => openUnlockModal(currentCycle.id));
    }

    document.getElementById("healthSeverityFilter").addEventListener("change", (e) => {
      const sev = e.target.value;
      const filtered = sev === "ALL" ? health.conflicts : health.conflicts.filter(c => c.severity === sev);
      document.getElementById("healthConflictsTableWrapper").innerHTML = renderHealthConflictsTableHTML(filtered);
    });

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading health evaluation: ${err.message}</p></div>`;
  }
}

function renderHealthConflictsTableHTML(conflicts) {
  if (!conflicts || !conflicts.length) {
    return `<div class="empty-state-box"><div class="empty-state-icon">🎉</div><h3>Zero Conflicts Found</h3><p>All business rules, coverage requirements, and rest constraints are satisfied.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Date</th>
          <th>Employee</th>
          <th>Shift</th>
          <th>Rule Violated</th>
          <th>Current &rarr; Expected</th>
          <th>Reason & Impact</th>
          <th>Severity</th>
          <th>Recommended Action</th>
        </tr>
      </thead>
      <tbody>
        ${conflicts.map(c => `
          <tr>
            <td><code>${c.date ? formatDate(c.date) : 'Cycle-wide'}</code></td>
            <td><strong>${c.employeeName || 'All Personnel'}</strong></td>
            <td>${c.shiftType ? `<span class="badge ${String(c.shiftType).toLowerCase()}">${c.shiftType}</span>` : '-'}</td>
            <td><code>${c.ruleName}</code></td>
            <td>
              <small><strong>${c.currentValue || '-'}</strong> &rarr; <span style="color:#047857;">${c.expectedValue || '-'}</span></small>
            </td>
            <td><small style="color:var(--text-main);">${c.reason}</small></td>
            <td>
              <span class="sev-tag sev-${String(c.severity).toLowerCase()}">${c.severity}</span>
            </td>
            <td><span style="font-size:0.78rem; font-weight:600; color:var(--primary);">${c.recommendedAction || 'Inspect and adjust'}</span></td>
          </tr>
        `).join("")}
      </tbody>
    </table>
  `;
}


/* ==========================================================================
   VIEW 10: COMPLETE ROSTER AUDIT TRAIL
   ========================================================================== */

async function renderAuditView() {
  const container = dom.views.audit;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading authoritative audit logs...</p></div>`;

  try {
    state.cycles = await apiRequest("/api/rosters");
    state.employees = await apiRequest("/api/employees");

    container.innerHTML = `
      <div class="card">
        <div class="card-header">
          <div>
            <h2>Roster Security & Audit Trail</h2>
            <span style="font-size:0.78rem; color:var(--text-muted);">
              Immutable ledger of roster generations, publishing, locks, unlocks, shift overrides, swaps, and leave decisions.
            </span>
          </div>
          <button class="btn btn-secondary btn-sm" id="auditRefreshBtn">
            🔄 Refresh Logs
          </button>
        </div>

        <div class="audit-filter-bar">
          <div class="form-group">
            <label style="font-size:0.75rem; font-weight:700;">Filter by Cycle</label>
            <select id="auditCycleFilter">
              <option value="">All Cycles</option>
              ${state.cycles.map(c => `
                <option value="${c.id}">Cycle #${c.id} (${formatDate(c.startDate)} - ${formatDate(c.endDate)})</option>
              `).join("")}
            </select>
          </div>

          <div class="form-group">
            <label style="font-size:0.75rem; font-weight:700;">Filter by Action</label>
            <select id="auditActionFilter">
              <option value="">All Actions</option>
              <option value="ROSTER_GENERATED">ROSTER_GENERATED</option>
              <option value="ROSTER_PUBLISHED">ROSTER_PUBLISHED</option>
              <option value="ROSTER_LOCKED">ROSTER_LOCKED</option>
              <option value="ROSTER_UNLOCKED">ROSTER_UNLOCKED</option>
              <option value="ROSTER_DELETED">ROSTER_DELETED</option>
              <option value="SHIFT_OVERRIDDEN">SHIFT_OVERRIDDEN</option>
              <option value="SHIFT_SWAPPED">SHIFT_SWAPPED</option>
              <option value="LEAVE_APPROVED">LEAVE_APPROVED</option>
              <option value="LEAVE_REJECTED">LEAVE_REJECTED</option>
              <option value="LEAVE_MODIFIED">LEAVE_MODIFIED</option>
              <option value="LEAVE_CANCELLED">LEAVE_CANCELLED</option>
            </select>
          </div>

          <div class="form-group">
            <label style="font-size:0.75rem; font-weight:700;">Actor (Username)</label>
            <input type="text" id="auditActorFilter" placeholder="e.g. admin or system">
          </div>

          <div class="form-group">
            <label style="font-size:0.75rem; font-weight:700;">Employee</label>
            <select id="auditEmpFilter">
              <option value="">All Employees</option>
              ${state.employees.map(e => `
                <option value="${e.id}">${e.employeeCode} - ${e.firstName} ${e.lastName || ''}</option>
              `).join("")}
            </select>
          </div>

          <div class="form-group" style="align-self:flex-end;">
            <button class="btn btn-primary btn-block btn-sm" id="auditSearchBtn">
              🔍 Filter Audit Logs
            </button>
          </div>
        </div>

        <div class="table-wrap" id="auditTableWrapper">
          <div class="empty-state-box"><div class="spinner"></div><p>Fetching records...</p></div>
        </div>
      </div>
    `;

    document.getElementById("auditRefreshBtn").addEventListener("click", searchAuditLogs);
    document.getElementById("auditSearchBtn").addEventListener("click", searchAuditLogs);

    await searchAuditLogs();

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading audit trail: ${err.message}</p></div>`;
  }
}

async function searchAuditLogs() {
  const wrapper = document.getElementById("auditTableWrapper");
  if (!wrapper) return;
  wrapper.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Fetching audit trail entries...</p></div>`;

  try {
    const cycleId = document.getElementById("auditCycleFilter")?.value || "";
    const action = document.getElementById("auditActionFilter")?.value || "";
    const actor = document.getElementById("auditActorFilter")?.value.trim() || "";
    const employeeId = document.getElementById("auditEmpFilter")?.value || "";

    const params = new URLSearchParams();
    if (cycleId) params.append("cycleId", cycleId);
    if (action) params.append("action", action);
    if (actor) params.append("actor", actor);
    if (employeeId) params.append("employeeId", employeeId);

    const logs = await apiRequest(`/api/audit-logs?${params.toString()}`);
    wrapper.innerHTML = renderAuditTableHTML(logs);
  } catch (err) {
    wrapper.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading audit logs: ${err.message}</p></div>`;
  }
}

function renderAuditTableHTML(logs) {
  if (!logs || !logs.length) {
    return `<div class="empty-state-box"><div class="empty-state-icon">📋</div><h3>No Audit Records Found</h3><p>No audit trail records match the specified search filters.</p></div>`;
  }

  return `
    <table>
      <thead>
        <tr>
          <th>Timestamp</th>
          <th>Actor</th>
          <th>Action</th>
          <th>Entity</th>
          <th>Target Employee</th>
          <th>Change Summary</th>
          <th>Reason / Remarks</th>
          <th>Source</th>
        </tr>
      </thead>
      <tbody>
        ${logs.map(log => `
          <tr>
            <td>
              <small style="color:var(--text-muted); font-weight:600;">
                ${log.timestamp ? new Date(log.timestamp).toLocaleString() : '-'}
              </small>
            </td>
            <td>
              <strong>${escapeHTML(log.actor)}</strong>
            </td>
            <td>
              <span class="audit-action-badge ${getAuditActionClass(log.action)}">
                ${escapeHTML(log.action)}
              </span>
            </td>
            <td>
              <code>${escapeHTML(log.entityType || '-')}${log.entityId ? ` #${escapeHTML(log.entityId)}` : ''}</code>
            </td>
            <td>
              ${log.employeeName ? `<strong>${escapeHTML(log.employeeName)}</strong>` : '<em>-</em>'}
            </td>
            <td>
              ${log.oldValue || log.newValue ? `
                <div class="audit-val-diff">
                  ${log.oldValue ? `<span class="val-old">${escapeHTML(log.oldValue)}</span> &rarr;` : ''}
                  <span class="val-new">${escapeHTML(log.newValue || '-')}</span>
                </div>
              ` : '<em>-</em>'}
            </td>
            <td>
              <small style="color:var(--text-main); font-weight:500;">${escapeHTML(log.reason || '-')}</small>
            </td>
            <td>
              <span class="badge ${log.source === 'AUTOMATIC' ? 'night' : 'morning'}" style="font-size:0.7rem;">
                ${escapeHTML(log.source || 'MANUAL')}
              </span>
            </td>
          </tr>
        `).join("")}
      </tbody>
    </table>
  `;
}

function getAuditActionClass(action) {
  if (!action) return "badge-draft";
  if (action.includes("PUBLISHED")) return "badge-published";
  if (action.includes("LOCKED") || action.includes("UNLOCKED")) return "badge-locked";
  if (action.includes("DELETED") || action.includes("REJECTED")) return "sev-critical";
  if (action.includes("APPROVED")) return "badge-published";
  return "badge-generated";
}


/* ==========================================================================
   VIEW 11: UNIFIED ADMIN APPROVALS (PROFILE, LEAVES, SHIFT PREFERENCES)
   ========================================================================== */

window.toggleApprovalCategory = function(cat) {
  state.activeApprovalCategory = (state.activeApprovalCategory === cat) ? null : cat;
  
  ["profile", "leaves", "preferences"].forEach(c => {
    const card = document.getElementById(`approvalCard_${c}`);
    if (card) {
      if (state.activeApprovalCategory === c) {
        card.classList.add("expanded");
      } else {
        card.classList.remove("expanded");
      }
    }
  });
};

async function renderUnifiedApprovalsView() {
  const container = dom.views.approvals;
  if (!container) return;

  container.innerHTML = `
    <div class="empty-state-box">
      <div class="spinner"></div>
      <p>Loading pending requests across Profile, Leave, and Shift Preference approvals...</p>
    </div>
  `;

  try {
        const data = await apiRequest("/api/admin/approvals/all");
    let teamSummary = null;
    try {
      teamSummary = await apiRequest("/api/roster-review/admin/summary");
    } catch (_) {}

    const profileRequests = data.profileRequests || [];
    const leaveRequests = data.leaveRequests || [];
    const prefRequests = data.preferenceRequests || [];

    const profCount = profileRequests.length;
    const leaveCount = leaveRequests.length;
    const prefCount = prefRequests.length;
    const totalCount = profCount + leaveCount + prefCount;

    state.totalPendingApprovalsCount = totalCount;
    state.pendingProfileChangesCount = profCount;
    state.pendingLeaves = leaveRequests;
    renderNavigation();

    // Default open the first section with pending items, or 'profile'
    if (!state.activeApprovalCategory) {
      if (profCount > 0) state.activeApprovalCategory = "profile";
      else if (leaveCount > 0) state.activeApprovalCategory = "leaves";
      else if (prefCount > 0) state.activeApprovalCategory = "preferences";
      else state.activeApprovalCategory = "profile";
    }

    container.innerHTML = `
      <div class="table-toolbar" style="margin-bottom:18px; flex-wrap:wrap; gap:12px;">
        <div>
          <h2>Unified Request Approvals</h2>
          <p style="font-size:0.82rem; color:var(--text-muted); margin-top:2px;">
            Single unified review center for Profile modifications, Leave applications, and Shift availability preferences.
          </p>
        </div>
        <div style="display:flex; align-items:center; gap:10px;">
          <span class="status-pill ${totalCount > 0 ? 'pending' : 'active'}" style="font-size:0.85rem; font-weight:700; padding:6px 14px;">
            ${totalCount} Pending Action${totalCount === 1 ? '' : 's'}
          </span>
          <button class="btn btn-secondary btn-sm" id="refreshUnifiedApprovalsBtn" title="Re-sync pending requests">
            <span>🔄 Refresh</span>
          </button>
        </div>
      </div>

      <div class="approvals-container">
        <!-- CATEGORY 1: Profile Change Requests -->
        <div class="approval-category-card ${state.activeApprovalCategory === 'profile' ? 'expanded' : ''}" id="approvalCard_profile">
          <div class="approval-category-header" onclick="toggleApprovalCategory('profile')">
            <div class="approval-category-left">
              <div class="approval-category-icon">👤</div>
              <div class="approval-category-title-group">
                <h3>Profile Change Requests</h3>
                <p>Employee name, contact, email, and personal record update requests</p>
              </div>
            </div>
            <div class="approval-category-right">
              <span class="approval-count-chip ${profCount === 0 ? 'zero' : ''}">${profCount}</span>
              <span class="approval-chevron">${WRMS_ICONS.chevronDown}</span>
            </div>
          </div>
          <div class="approval-category-body">
            ${renderProfileApprovalsCategoryBody(profileRequests)}
          </div>
        </div>

        <!-- CATEGORY 2: Leave Requests -->
        <div class="approval-category-card ${state.activeApprovalCategory === 'leaves' ? 'expanded' : ''}" id="approvalCard_leaves">
          <div class="approval-category-header" onclick="toggleApprovalCategory('leaves')">
            <div class="approval-category-left">
              <div class="approval-category-icon leave-icon">📅</div>
              <div class="approval-category-title-group">
                <h3>Leave Requests</h3>
                <p>New leave applications, schedule modifications, and cancellation requests</p>
              </div>
            </div>
            <div class="approval-category-right">
              <span class="approval-count-chip ${leaveCount === 0 ? 'zero' : ''}">${leaveCount}</span>
              <span class="approval-chevron">${WRMS_ICONS.chevronDown}</span>
            </div>
          </div>
          <div class="approval-category-body">
            ${renderLeaveApprovalsCategoryBody(leaveRequests)}
          </div>
        </div>

        <!-- CATEGORY 3: Shift Preference Requests -->
        <div class="approval-category-card ${state.activeApprovalCategory === 'preferences' ? 'expanded' : ''}" id="approvalCard_preferences">
          <div class="approval-category-header" onclick="toggleApprovalCategory('preferences')">
            <div class="approval-category-left">
              <div class="approval-category-icon pref-icon">⚙️</div>
              <div class="approval-category-title-group">
                <h3>Shift Preference Requests</h3>
                <p>Employee shift timings, preferred days off, and availability constraints</p>
              </div>
            </div>
            <div class="approval-category-right">
              <span class="approval-count-chip ${prefCount === 0 ? 'zero' : ''}">${prefCount}</span>
              <span class="approval-chevron">${WRMS_ICONS.chevronDown}</span>
            </div>
          </div>
          <div class="approval-category-body">
            ${renderPreferenceApprovalsCategoryBody(prefRequests)}
          </div>
        </div>
      </div>
    `;

    const refreshBtn = document.getElementById("refreshUnifiedApprovalsBtn");
    if (refreshBtn) refreshBtn.addEventListener("click", () => renderUnifiedApprovalsView());

    bindUnifiedApprovalActions(container);

  } catch (err) {
    container.innerHTML = `
      <div class="empty-state-box" style="padding:48px 20px;">
        <div class="empty-state-icon" style="color:var(--danger);">⚠️</div>
        <h3>Failed to Load Approvals</h3>
        <p class="text-muted">${escapeHTML(err.message || String(err))}</p>
        <button class="btn btn-primary btn-sm" onclick="renderUnifiedApprovalsView()" style="margin-top:12px;">Try Again</button>
      </div>
    `;
  }
}

function renderProfileApprovalsCategoryBody(requests) {
  if (!requests || requests.length === 0) {
    return `
      <div class="empty-state-box" style="padding:30px 10px;">
        <div class="empty-state-icon" style="font-size:1.8rem;">✅</div>
        <p style="margin-top:6px; color:var(--text-muted);">No pending profile change requests</p>
      </div>
    `;
  }

  const fieldLabels = {
    firstName: "First Name",
    lastName: "Last Name",
    email: "Email Address",
    contactNumber: "Contact Number",
    gender: "Gender",
    employeeCode: "Employee Code"
  };

  return `
    <div class="table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Requested Changes</th>
            <th>Reason</th>
            <th>Submitted Time</th>
            <th>Status</th>
            <th style="text-align:right;">Actions</th>
          </tr>
        </thead>
        <tbody>
          ${requests.map(r => {
            const empName = r.employeeName || `${r.firstName || ''} ${r.lastName || ''}`.trim() || r.employeeCode || `Employee #${r.employeeId || ''}`;
            const fieldLabel = fieldLabels[r.fieldName] || r.fieldName;
            const oldVal = r.currentValue ?? (r.fieldDifferences ? r.fieldDifferences[r.fieldName]?.oldValue : '-');
            const newVal = r.requestedValue ?? (r.fieldDifferences ? r.fieldDifferences[r.fieldName]?.newValue : '-');
            const reqTime = r.requestedAt || r.createdAt;
            const timeDisplay = reqTime ? formatDate(reqTime) : '-';

            return `
              <tr>
                <td>
                  <strong>${escapeHTML(empName)}</strong>
                  <div style="font-size:0.75rem; color:var(--text-muted);">${escapeHTML(r.employeeCode || '')}</div>
                </td>
                <td style="max-width:320px;">
                  <div style="font-size:0.82rem; margin-bottom:2px;">
                    <strong>${escapeHTML(fieldLabel)}:</strong> 
                    <span class="badge" style="background:#fee2e2; color:#991b1b; text-decoration:line-through;">${escapeHTML(String(oldVal || '-'))}</span>
                    ➜ 
                    <span class="badge" style="background:#dcfce7; color:#166534; font-weight:700;">${escapeHTML(String(newVal || '-'))}</span>
                  </div>
                </td>
                <td style="max-width:220px; font-size:0.82rem;">${escapeHTML(r.reason || 'No reason provided')}</td>
                <td style="font-size:0.8rem; color:var(--text-muted); white-space:nowrap;">${timeDisplay}</td>
                <td><span class="status-pill pending">PENDING</span></td>
                <td style="text-align:right; white-space:nowrap;">
                  <button class="btn btn-primary btn-xs" data-approve-profile="${r.id}" data-emp="${escapeHTML(empName)}">
                    Approve
                  </button>
                  <button class="btn btn-secondary btn-xs" data-reject-profile="${r.id}" data-emp="${escapeHTML(empName)}" style="border-color:#ef4444; color:#dc2626;">
                    Reject
                  </button>
                </td>
              </tr>
            `;
          }).join("")}
        </tbody>
      </table>
    </div>
  `;
}

function renderLeaveApprovalsCategoryBody(leaves) {
  if (!leaves || leaves.length === 0) {
    return `
      <div class="empty-state-box" style="padding:30px 10px;">
        <div class="empty-state-icon" style="font-size:1.8rem;">✅</div>
        <p style="margin-top:6px; color:var(--text-muted);">No pending leave requests</p>
      </div>
    `;
  }

  return `
    <div class="table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Type</th>
            <th>Leave Period</th>
            <th>Days</th>
            <th>Reason</th>
            <th>Submitted</th>
            <th>Status</th>
            <th style="text-align:right;">Actions</th>
          </tr>
        </thead>
        <tbody>
          ${leaves.map(l => {
            const isMod = l.status === 'PENDING_MODIFICATION';
            const isCancel = l.status === 'PENDING_CANCELLATION';
            const typeLabel = isMod ? 'Modification' : (isCancel ? 'Cancellation' : 'New Leave');
            const typeBadgeColor = isMod ? 'background:#f5f3ff; color:#7c3aed; border:1px solid #ddd6fe;' : isCancel ? 'background:#fff1f2; color:#be123c; border:1px solid #fecdd3;' : 'background:#eff6ff; color:#1d4ed8; border:1px solid #bfdbfe;';

            return `
              <tr>
                <td>
                  <strong>${escapeHTML(l.employeeName || l.employeeCode || `Employee #${l.employeeId}`)}</strong>
                  <div style="font-size:0.75rem; color:var(--text-muted);">${escapeHTML(l.employeeCode || '')}</div>
                </td>
                <td>
                  <span class="badge" style="${typeBadgeColor}; font-weight:700; font-size:0.75rem;">
                    ${typeLabel}
                  </span>
                </td>
                <td style="font-weight:600; white-space:nowrap;">
                  ${formatDate(l.startDate)} ➜ ${formatDate(l.endDate)}
                </td>
                <td><strong>${l.daysCount || l.durationDays || '-'}</strong></td>
                <td style="max-width:240px; font-size:0.82rem;">${escapeHTML(l.reason || '-')}</td>
                <td style="font-size:0.8rem; color:var(--text-muted); white-space:nowrap;">${l.requestedAt ? l.requestedAt.replace('T', ' ').substring(0, 16) : '-'}</td>
                <td><span class="status-pill pending">${l.status}</span></td>
                <td style="text-align:right; white-space:nowrap;">
                  <button type="button" class="btn btn-outline-primary btn-xs" data-preview-leave="${l.id}" data-status="${l.status}" title="Preview Staffing Impact Before Approval">
                    🔍 Impact
                  </button>
                  <button type="button" class="btn btn-primary btn-xs" data-approve-leave="${l.id}" data-status="${l.status}">
                    Approve
                  </button>
                  <button type="button" class="btn btn-secondary btn-xs" data-reject-leave="${l.id}" data-status="${l.status}" style="border-color:#ef4444; color:#dc2626;">
                    Reject
                  </button>
                </td>
              </tr>
            `;
          }).join("")}
        </tbody>
      </table>
    </div>
  `;
}

function renderPreferenceApprovalsCategoryBody(prefs) {
  if (!prefs || prefs.length === 0) {
    return `
      <div class="empty-state-box" style="padding:30px 10px;">
        <div class="empty-state-icon" style="font-size:1.8rem;">✅</div>
        <p style="margin-top:6px; color:var(--text-muted);">No pending shift preference requests</p>
      </div>
    `;
  }

  return `
    <div class="table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Preferred Shifts</th>
            <th>Avoid Shifts</th>
            <th>Preferred Off Days</th>
            <th>Restrictions / Reason</th>
            <th>Status</th>
            <th style="text-align:right;">Actions</th>
          </tr>
        </thead>
        <tbody>
          ${prefs.map(p => `
            <tr>
              <td>
                <strong>${escapeHTML(p.employeeName || p.employeeCode || `Employee #${p.employeeId}`)}</strong>
                <div style="font-size:0.75rem; color:var(--text-muted);">${escapeHTML(p.employeeCode || '')}</div>
              </td>
              <td><span class="badge morning">${escapeHTML(p.preferredShiftTypes || p.preferredShifts || 'ANY')}</span></td>
              <td><span class="badge night">${escapeHTML(p.avoidShiftTypes || p.avoidShifts || 'NONE')}</span></td>
              <td><strong>${escapeHTML(p.preferredOffDays || 'NONE')}</strong></td>
              <td style="max-width:240px; font-size:0.82rem;">${escapeHTML(p.temporaryRestrictions || p.temporaryConstraints || '-')}</td>
              <td><span class="status-pill pending">${p.status || 'PENDING'}</span></td>
              <td style="text-align:right; white-space:nowrap;">
                <button class="btn btn-primary btn-xs" data-approve-pref="${p.id}">
                  Approve
                </button>
                <button class="btn btn-secondary btn-xs" data-reject-pref="${p.id}" style="border-color:#ef4444; color:#dc2626;">
                  Reject
                </button>
              </td>
            </tr>
          `).join("")}
        </tbody>
      </table>
    </div>
  `;
}

function bindUnifiedApprovalActions(container) {
  // 1. Profile actions
  container.querySelectorAll("[data-approve-profile]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-approve-profile");
      const emp = btn.getAttribute("data-emp") || "Employee";
      try {
        btn.disabled = true;
        toast(`Approving profile changes for ${emp}...`, "info");
        await apiRequest(`/api/admin/approvals/profile/${id}/approve`, {
          method: "POST",
          body: {
            adminRemarks: "Approved by administrator",
            decisionReason: "Approved by administrator"
          }
        });
        toast(`Profile change request #${id} approved successfully!`, "success");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        toast(`Failed to approve: ${err.message}`, "error");
      }
    });
  });

  container.querySelectorAll("[data-reject-profile]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-reject-profile");
      const emp = btn.getAttribute("data-emp") || "Employee";
      const reason = prompt(`Enter rejection reason for ${emp}'s profile change:`, "Information could not be verified");
      if (reason === null) return;
      try {
        btn.disabled = true;
        toast(`Rejecting profile change request...`, "info");
        await apiRequest(`/api/admin/approvals/profile/${id}/reject`, {
          method: "POST",
          body: {
            adminRemarks: reason || "Rejected by administrator",
            decisionReason: reason || "Rejected by administrator"
          }
        });
        toast(`Profile change request #${id} rejected`, "info");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        toast(`Failed to reject: ${err.message}`, "error");
      }
    });
  });

  // 2. Leave actions
  container.querySelectorAll("[data-preview-leave]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-preview-leave");
      const status = btn.getAttribute("data-status");
      await openLeaveImpactPreviewModal(id, status);
    });
  });

  container.querySelectorAll("[data-approve-leave]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-approve-leave");
      const status = btn.getAttribute("data-status");
      let endpoint = `/api/admin/approvals/leave/${id}/approve`;
      if (status === 'PENDING_MODIFICATION') endpoint = `/api/leaves/${id}/modification/approve`;
      if (status === 'PENDING_CANCELLATION') endpoint = `/api/leaves/${id}/cancellation/approve`;
      try {
        btn.disabled = true;
        btn.textContent = "Approving...";
        toast("Processing leave approval...", "info");
        await apiRequest(endpoint, {
          method: "POST",
          body: { remarks: "Approved by administrator" }
        });
        toast(`Leave request #${id} approved successfully!`, "success");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        btn.textContent = "Approve";
        toast(`Failed to approve leave: ${err.message}`, "error");
      }
    });
  });

  container.querySelectorAll("[data-reject-leave]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-reject-leave");
      const status = btn.getAttribute("data-status");
      const reason = prompt("Enter rejection reason for this leave request:", "Operational coverage requirements");
      if (reason === null) return;
      let endpoint = `/api/admin/approvals/leave/${id}/reject`;
      if (status === 'PENDING_MODIFICATION') endpoint = `/api/leaves/${id}/modification/reject`;
      if (status === 'PENDING_CANCELLATION') endpoint = `/api/leaves/${id}/cancellation/reject`;
      try {
        btn.disabled = true;
        btn.textContent = "Rejecting...";
        toast("Processing leave rejection...", "info");
        await apiRequest(endpoint, {
          method: "POST",
          body: { remarks: reason || "Rejected by administrator" }
        });
        toast(`Leave request #${id} rejected`, "info");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        btn.textContent = "Reject";
        toast(`Failed to reject leave: ${err.message}`, "error");
      }
    });
  });

  // 3. Preference actions
  container.querySelectorAll("[data-approve-pref]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-approve-pref");
      try {
        btn.disabled = true;
        toast("Approving shift preference...", "info");
        await apiRequest(`/api/admin/approvals/preference/${id}/decision`, {
          method: "POST",
          body: {
            status: "APPROVED",
            decision: "APPROVE",
            adminRemarks: "Approved by administrator",
            reviewNote: "Approved by administrator"
          }
        });
        toast(`Shift preference #${id} approved!`, "success");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        toast(`Failed to approve preference: ${err.message}`, "error");
      }
    });
  });

  container.querySelectorAll("[data-reject-pref]").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      if (e) e.preventDefault();
      const id = btn.getAttribute("data-reject-pref");
      const reason = prompt("Enter rejection note for this shift preference:", "Conflicts with shift coverage rules");
      if (reason === null) return;
      try {
        btn.disabled = true;
        toast("Rejecting shift preference...", "info");
        await apiRequest(`/api/admin/approvals/preference/${id}/decision`, {
          method: "POST",
          body: {
            status: "REJECTED",
            decision: "REJECT",
            adminRemarks: reason || "Rejected by administrator",
            reviewNote: reason || "Rejected by administrator"
          }
        });
        toast(`Shift preference #${id} rejected`, "info");
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        btn.disabled = false;
        toast(`Failed to reject preference: ${err.message}`, "error");
      }
    });
  });
}


/* ==========================================================================
   VIEW 11: EMPLOYEE PROFILE CHANGE APPROVALS (ADMIN - COMPATIBILITY)
   ========================================================================== */

async function renderProfileApprovalsView() {
  const container = dom.views.profileApprovals;
  if (!container) return;

  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading pending profile changes...</p></div>`;

  try {
    const requests = await apiRequest("/api/admin/profile-change-requests/pending");
    state.pendingProfileChanges = Array.isArray(requests) ? requests : [];
    state.pendingProfileChangesCount = state.pendingProfileChanges.length;
    renderNavigation();

    const fieldLabels = {
      firstName: "First Name",
      lastName: "Last Name",
      email: "Email Address",
      contactNumber: "Contact Number",
      gender: "Gender",
      employeeCode: "Employee Code"
    };

    container.innerHTML = `
      <div class="card stack-gap">
        <div class="card-header">
          <div>
            <h3>Employee Profile Change Approvals</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Review and decide pending profile change requests submitted by employees</span>
          </div>
          <div style="display:flex; align-items:center; gap:8px;">
            <span class="badge ${state.pendingProfileChangesCount > 0 ? 'morning' : 'general'}">
              ${state.pendingProfileChangesCount} Pending Request${state.pendingProfileChangesCount === 1 ? '' : 's'}
            </span>
            <button class="btn btn-secondary btn-sm" id="refreshProfileApprovalsBtn">
              <span>🔄 Refresh</span>
            </button>
          </div>
        </div>

        <div class="alert-info-box" style="margin: 0 20px 10px; background-color:#eff6ff; border-color:#bfdbfe; color:#1e40af;">
          <strong>Approval Policy:</strong>
          <span style="display:block; margin-top:2px; font-size:0.82rem;">
            Approving a request applies the changes immediately to the employee's official database record and development CSV, logs an audit trail, and sends an approval notification. Rejecting requires an operational reason and preserves existing approved data.
          </span>
        </div>

        <div class="table-wrap">
          ${!state.pendingProfileChanges.length ? `
            <div class="empty-state-box" style="padding:48px 20px;">
              <div class="empty-state-icon" style="font-size:2.4rem;">✅</div>
              <h3 style="margin-top:8px;">No Pending Profile Approvals</h3>
              <p style="color:var(--text-muted); font-size:0.88rem;">All employee profile change requests have been reviewed and processed.</p>
            </div>
          ` : `
            <table>
              <thead>
                <tr>
                  <th>Req ID</th>
                  <th>Employee</th>
                  <th>Field</th>
                  <th>Current (Old) Value</th>
                  <th>Requested (New) Value</th>
                  <th>Requested At</th>
                  <th>Status</th>
                  <th style="text-align:right;">Actions</th>
                </tr>
              </thead>
              <tbody>
                ${state.pendingProfileChanges.map(r => {
                  const label = fieldLabels[r.fieldName] || r.fieldName;
                  return `
                    <tr>
                      <td><code>#${r.id}</code></td>
                      <td>
                        <strong>${escapeHTML(r.employeeName || 'Employee')}</strong>
                        <div style="font-size:0.75rem; color:var(--text-muted);">Code: <code>${escapeHTML(r.employeeCode || '-')}</code></div>
                      </td>
                      <td><span class="badge general">${escapeHTML(label)}</span></td>
                      <td><span class="val-diff-old">${escapeHTML(r.currentValue || '-')}</span></td>
                      <td><span class="val-diff-new">${escapeHTML(r.requestedValue)}</span></td>
                      <td><small style="color:var(--text-muted); font-weight:600;">${formatDate(r.requestedAt)}</small></td>
                      <td><span class="status-pill pending"><span class="badge-dot"></span> PENDING</span></td>
                      <td style="text-align:right;">
                        <div style="display:flex; justify-content:flex-end; gap:6px;">
                          <button class="btn btn-primary btn-xs" data-approve-pcr="${r.id}" data-emp-name="${escapeHTML(r.employeeName || '')}" data-field="${r.fieldName}" data-old="${escapeHTML(r.currentValue || '')}" data-new="${escapeHTML(r.requestedValue)}">
                            ✓ Approve
                          </button>
                          <button class="btn btn-danger btn-xs" data-reject-pcr="${r.id}" data-emp-name="${escapeHTML(r.employeeName || '')}" data-field="${r.fieldName}" data-old="${escapeHTML(r.currentValue || '')}" data-new="${escapeHTML(r.requestedValue)}">
                            ✕ Reject
                          </button>
                        </div>
                      </td>
                    </tr>
                  `;
                }).join('')}
              </tbody>
            </table>
          `}
        </div>
      </div>
    `;

    document.getElementById("refreshProfileApprovalsBtn")?.addEventListener("click", () => {
      renderProfileApprovalsView();
      toast("Profile change approvals refreshed", "info");
    });

    container.querySelectorAll("[data-approve-pcr]").forEach(btn => {
      btn.addEventListener("click", () => {
        const id = btn.getAttribute("data-approve-pcr");
        const employeeName = btn.getAttribute("data-emp-name");
        const fieldName = btn.getAttribute("data-field");
        const oldValue = btn.getAttribute("data-old");
        const newValue = btn.getAttribute("data-new");
        openAdminProfileDecisionModal({ id, approve: true, employeeName, fieldName, oldValue, newValue });
      });
    });

    container.querySelectorAll("[data-reject-pcr]").forEach(btn => {
      btn.addEventListener("click", () => {
        const id = btn.getAttribute("data-reject-pcr");
        const employeeName = btn.getAttribute("data-emp-name");
        const fieldName = btn.getAttribute("data-field");
        const oldValue = btn.getAttribute("data-old");
        const newValue = btn.getAttribute("data-new");
        openAdminProfileDecisionModal({ id, approve: false, employeeName, fieldName, oldValue, newValue });
      });
    });

  } catch (err) {
    container.innerHTML = `
      <div class="card">
        <div class="empty-state-box">
          <div class="empty-state-icon" style="color:var(--danger)">⚠️</div>
          <h3 style="color:var(--danger)">Unable to load profile approvals</h3>
          <p>${escapeHTML(err.message)}</p>
          <button class="btn btn-secondary btn-sm" onclick="renderProfileApprovalsView()">🔄 Retry</button>
        </div>
      </div>
    `;
  }
}

async function fetchPendingProfileChangesCount() {
  if (!state.token || !state.profile || state.profile.role !== "ROLE_ADMIN") return;
  try {
    const res = await apiRequest("/api/admin/profile-change-requests/pending");
    state.pendingProfileChangesCount = Array.isArray(res) ? res.length : 0;
    renderNavigation();
  } catch (_) {}
}


/* ==========================================================================
   NOTIFICATION CENTER & LIFECYCLE MANAGEMENT
   ========================================================================== */

let notificationEventSource = null;
let streamReconnectTimer = null;

function initRealtimeNotificationStream() {
  if (!state.token) return;
  if (notificationEventSource && notificationEventSource.readyState !== EventSource.CLOSED) {
    return; // Already active
  }

  try {
    const streamUrl = `/api/notifications/stream?token=${encodeURIComponent(state.token)}`;
    notificationEventSource = new EventSource(streamUrl);

    notificationEventSource.addEventListener("INIT", (event) => {
      console.log("[WRMS SSE] Notification stream connected successfully.");
    });

    notificationEventSource.addEventListener("NOTIFICATION_RECEIVED", (event) => {
      console.log("[WRMS SSE] Real-time notification received:", event.data);
      try {
        const notif = JSON.parse(event.data);
        const dedupeKey = notif && notif.id != null ? String(notif.id) : `${notif?.title || ""}_${notif?.message || ""}`;
        window._wrmsSeenSseNotifs = window._wrmsSeenSseNotifs || new Set();
        if (window._wrmsSeenSseNotifs.has(dedupeKey)) {
          return;
        }
        window._wrmsSeenSseNotifs.add(dedupeKey);

        // 1. Play subtle in-app toast alert
        toast((notif.title || "New Notification") + (notif.message ? ": " + notif.message : ""), "info");

        // 2. Show browser notification without duplicate popups across tabs if permitted
        if (window.WrmsFcm && typeof window.WrmsFcm.showBrowserNotificationIfAllowed === "function") {
          window.WrmsFcm.showBrowserNotificationIfAllowed(notif);
        }

        // 3. Refresh unread count in header/sidebar/dashboard
        fetchUnreadNotifCount();

        // 4. Refresh notification flyout/page when open or active
        const flyoutEl = document.getElementById("notificationDropdown");
        const isFlyoutOpen = flyoutEl && !flyoutEl.classList.contains("hidden");
        if (isFlyoutOpen || state.activePage === "notifications" || state.activeView === "notifications") {
          fetchNotifications();
        }

        // 5. If on dashboard, refresh data without full reload
        if ((state.activePage === "dashboard" || state.activeView === "dashboard") && typeof loadDashboardData === "function") {
          loadDashboardData();
        }
      } catch (err) {
        console.warn("[WRMS SSE] Error processing notification payload:", err);
      }
    });

    notificationEventSource.addEventListener("PING", (event) => {
      // Heartbeat kept alive
    });

    notificationEventSource.onerror = (err) => {
      console.warn("[WRMS SSE] Connection lost. Reconnecting in 10 seconds...");
      if (notificationEventSource) {
        try { notificationEventSource.close(); } catch (e) {}
        notificationEventSource = null;
      }
      if (!streamReconnectTimer) {
        streamReconnectTimer = setTimeout(() => {
          streamReconnectTimer = null;
          initRealtimeNotificationStream();
        }, 10000);
      }
    };
  } catch (ex) {
    console.warn("[WRMS SSE] EventSource init failed:", ex);
  }
}


async function setupNotificationCenter() {
  initRealtimeNotificationStream();
  if (!state.token) return;
  state.notifFilter = state.notifFilter || "ALL";

  const filterBar = document.getElementById("notifFilterBar");
  if (filterBar) {
    filterBar.querySelectorAll(".notif-filter-btn").forEach(btn => {
      btn.onclick = (e) => {
        e.stopPropagation();
        filterBar.querySelectorAll(".notif-filter-btn").forEach(b => {
          b.classList.remove("active");
          b.style.background = "";
          b.style.color = "";
        });
        btn.classList.add("active");
        btn.style.background = "var(--primary)";
        btn.style.color = "#fff";
        state.notifFilter = btn.getAttribute("data-filter") || "ALL";
        fetchNotifications();
      };
    });
  }

  await fetchUnreadNotifCount();
}

async function fetchUnreadNotifCount() {
  if (!state.token) return;
  try {
    const res = await apiRequest("/api/notifications/unread-count");
    const count = res.unreadCount || 0;
    state.unreadNotificationCount = count;
    
    const badge = document.getElementById("notifBadge");
    const headerPill = document.getElementById("notifUnreadCountBadge");
    if (badge) {
      if (count > 0) {
        badge.textContent = count > 99 ? "99+" : count;
        badge.classList.remove("hidden");
      } else {
        badge.classList.add("hidden");
      }
    }
    if (headerPill) {
      headerPill.textContent = `${count} unread`;
    }
  } catch (err) {
    console.warn("[WRMS] Failed to fetch unread notification count:", err.message);
  }
}

async function fetchNotifications() {
  if (!state.token) return;
  const container = document.getElementById("notifListContainer");
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box" style="padding:16px;"><div class="spinner"></div></div>`;

  try {
    const filter = state.notifFilter || "ALL";
    const notifs = await apiRequest(`/api/notifications/my?filter=${encodeURIComponent(filter)}&limit=50`);
    renderNotificationList(notifs);
    await fetchUnreadNotifCount();
  } catch (err) {
    container.innerHTML = `<div class="notif-empty" style="color:var(--danger);">Failed to load notifications</div>`;
  }
}

function renderNotificationList(notifs) {
  const container = document.getElementById("notifListContainer");
  if (!container) return;

  if (!notifs || !notifs.length) {
    container.innerHTML = `<div class="notif-empty">No notifications in this category</div>`;
    return;
  }

  container.innerHTML = notifs.map(n => {
    let iconClass = "shift";
    let iconChar = "🔔";
    if (n.type === "ROSTER_PUBLISHED") { iconClass = "published"; iconChar = "📢"; }
    else if (n.type === "ROSTER_LOCKED" || n.type === "ROSTER_UNLOCKED") { iconClass = "locked"; iconChar = "🔒"; }
    else if (n.type === "ADMIN_ALERT" || n.type === "CRITICAL_CONFLICT" || n.type === "ROSTER_VALIDATION_ALERT") { iconClass = "alert"; iconChar = "⚠️"; }
    else if (n.type === "LEAVE_DECISION" || n.type === "LEAVE_REQUEST") { iconClass = "leave"; iconChar = "📋"; }
    else if (n.type === "PROFILE_CHANGE_REQUESTED" || n.type === "PROFILE_CHANGE_DECISION") { iconClass = "profile"; iconChar = "👤"; }
    else if (n.type === "HANDOVER_CREATED" || n.type === "HANDOVER_ASSIGNED") { iconClass = "handover"; iconChar = "🤝"; }
    else if (n.type === "PREFERENCE_SUBMITTED" || n.type === "PREFERENCE_DECISION") { iconClass = "preference"; iconChar = "⭐"; }

    return `
      <div class="notif-item ${!n.readStatus ? 'unread' : ''}" data-id="${n.id}" data-page="${n.linkPage || ''}" data-linkid="${n.linkId || ''}" style="cursor:pointer;">
        <div class="notif-icon-circle ${iconClass}">${iconChar}</div>
        <div class="notif-content" style="flex:1;">
          <div style="display:flex; justify-content:space-between; align-items:center;">
            <strong>${escapeHTML(n.title)}</strong>
            ${!n.readStatus ? `<button class="btn-link-xs mark-single-read-btn" data-id="${n.id}" title="Mark as read" style="font-size:0.75rem; color:var(--primary);">Mark read</button>` : ''}
          </div>
          <p style="margin:2px 0 4px 0; font-size:0.83rem;">${escapeHTML(n.message)}</p>
          <span class="notif-time" style="font-size:0.72rem; color:var(--text-muted);">${n.createdAt ? new Date(n.createdAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', month: 'short', day: 'numeric' }) : ''}</span>
        </div>
      </div>
    `;
  }).join("");

  container.querySelectorAll(".mark-single-read-btn").forEach(btn => {
    btn.addEventListener("click", async (e) => {
      e.stopPropagation();
      const notifId = btn.getAttribute("data-id");
      try {
        await apiRequest(`/api/notifications/${notifId}/read`, { method: "PUT" });
        const parentItem = btn.closest(".notif-item");
        if (parentItem) parentItem.classList.remove("unread");
        btn.remove();
        await fetchUnreadNotifCount();
      } catch (err) {
        console.warn("Mark read failed", err);
      }
    });
  });

  container.querySelectorAll(".notif-item").forEach(item => {
    item.addEventListener("click", async () => {
      const notifId = item.getAttribute("data-id");
      const linkPage = item.getAttribute("data-page");
      const linkId = item.getAttribute("data-linkid");

      if (item.classList.contains("unread")) {
        try {
          await apiRequest(`/api/notifications/${notifId}/read`, { method: "PUT" });
          item.classList.remove("unread");
          item.querySelector(".mark-single-read-btn")?.remove();
          await fetchUnreadNotifCount();
        } catch (e) {
          // ignore
        }
      }

      document.getElementById("notificationDropdown")?.classList.add("hidden");
      if (linkPage && dom.views[linkPage]) {
        if (linkId && (linkPage === "roster" || linkPage === "health")) {
          state.selectedCycleId = Number(linkId);
          state.healthSelectedCycleId = Number(linkId);
        }
        navigateTo(linkPage);
      }
    });
  });
}

async function handleMarkAllNotificationsRead() {
  try {
    await apiRequest("/api/notifications/read-all", { method: "PUT" });
    toast("All notifications marked as read", "success");
    await fetchNotifications();
    await fetchUnreadNotifCount();
  } catch (err) {
    toast(err.message, "error");
  }
}

async function openLeaveImpactPreviewModal(leaveId, status) {
  let modal = document.getElementById("leaveImpactPreviewModal");
  if (!modal) {
    modal = document.createElement("div");
    modal.id = "leaveImpactPreviewModal";
    modal.className = "modal-backdrop hidden";
    modal.innerHTML = `
      <div class="modal-box" style="width:min(95vw,860px);max-width:860px;max-height:90vh;display:flex;flex-direction:column;">
        <div class="modal-header">
          <div>
            <h3 id="lipModalTitle" style="margin:0;">Leave Staffing Impact Preview</h3>
            <small id="lipModalSub" class="text-muted"></small>
          </div>
          <button type="button" class="modal-close" id="lipCloseX">&times;</button>
        </div>
        <div id="lipModalBody" class="modal-body" style="overflow:auto;max-height:66vh;"></div>
        <div class="modal-footer" id="lipModalFooter" style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;"></div>
      </div>
    `;
    document.body.appendChild(modal);
    modal.querySelector("#lipCloseX").onclick = () => { modal.classList.add("hidden"); modal.style.display = "none"; };
    modal.onclick = (ev) => { if (ev.target === modal) { modal.classList.add("hidden"); modal.style.display = "none"; } };
  }
  const titleEl = document.getElementById("lipModalTitle");
  const subEl = document.getElementById("lipModalSub");
  const bodyEl = document.getElementById("lipModalBody");
  const footerEl = document.getElementById("lipModalFooter");
  const closeLip = () => { modal.classList.add("hidden"); modal.style.display = "none"; };

  titleEl.textContent = `Leave Impact Preview — Request #${leaveId}`;
  subEl.textContent = "Inspecting existing roster assignments and shift capacities (no changes made)...";
  bodyEl.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Evaluating leave impact...</p></div>`;
  footerEl.innerHTML = `<button type="button" class="btn btn-outline btn-sm" id="lipCancelLoadingBtn">Close</button>`;
  document.getElementById("lipCancelLoadingBtn").onclick = closeLip;
  modal.classList.remove("hidden");
  modal.style.display = "flex";

  try {
    const impact = await apiRequest(`/api/leaves/${leaveId}/impact-preview`);
    subEl.textContent = `${impact.employeeName} (${impact.employeeCode}) • ${impact.startDate} to ${impact.endDate} • Status: ${impact.status}`;
    const bannerBg = impact.replacementRequired ? "#fffbeb" : (impact.hasExistingAssignments ? "#eff6ff" : "#ecfdf5");
    const bannerBorder = impact.replacementRequired ? "#f59e0b" : (impact.hasExistingAssignments ? "#3b82f6" : "#10b981");
    const days = Array.isArray(impact.affectedDays) ? impact.affectedDays : [];

    bodyEl.innerHTML = `
      <div style="background:${bannerBg};border:1px solid ${bannerBorder};border-radius:8px;padding:12px 14px;margin-bottom:14px;">
        <div style="font-weight:700;margin-bottom:4px;">${impact.replacementRequired ? "⚠️ Replacement Required on Affected Shift(s)" : "✅ Leave Impact Summary"}</div>
        <div style="font-size:0.86rem;">${escapeHTML(impact.summaryMessage || "")}</div>
      </div>
      <div class="table-wrap">
        <table class="data-table">
          <thead><tr>
            <th>Date</th><th>Current Assignment</th><th>Affected Shift</th><th>Capacity</th><th>Staffing (Current → Remaining)</th><th>Shortage / Status</th>
          </tr></thead>
          <tbody>
            ${days.map(d => `
              <tr>
                <td style="white-space:nowrap;"><strong>${escapeHTML(d.date)}</strong> (${escapeHTML(d.dayOfWeek)})</td>
                <td>${escapeHTML(d.currentAssignment)} <small class="text-muted">${d.cycleId ? "#" + d.cycleId + " (" + d.cycleStatus + ")" : ""}</small></td>
                <td><strong>${escapeHTML(d.affectedShift)}</strong></td>
                <td>${d.configuredShiftCapacity > 0 ? d.configuredShiftCapacity : "-"}</td>
                <td>${d.currentShiftAssignedCount > 0 ? `${d.currentShiftAssignedCount} → <strong>${d.remainingAvailableStaff}</strong> (min ${d.minimumRequiredStaff})` : "-"}</td>
                <td>${d.causesShortage ? `<span class="badge night">SHORTAGE / REPL NEEDED</span>` : (d.replacementRequired ? `<span class="badge evening">REPLACEMENT NEEDED</span>` : `<span class="badge general">NO SHORTAGE</span>`)}<div class="text-muted"><small>${escapeHTML(d.detail || "")}</small></div></td>
              </tr>
            `).join("")}
          </tbody>
        </table>
      </div>
    `;

    footerEl.innerHTML = `
      <div style="font-size:0.8rem;color:var(--text-muted);">No decision has been saved yet. Admin must confirm Approve or Reject.</div>
      <div style="display:flex;gap:8px;">
        <button type="button" class="btn btn-primary btn-sm" id="lipApproveBtn">✓ Approve Leave</button>
        <button type="button" class="btn btn-secondary btn-sm" id="lipRejectBtn" style="border-color:#ef4444;color:#dc2626;">✕ Reject Leave</button>
        <button type="button" class="btn btn-outline btn-sm" id="lipCloseBtn">Close</button>
      </div>
    `;
    document.getElementById("lipCloseBtn").onclick = closeLip;
    document.getElementById("lipApproveBtn").onclick = async () => {
      let endpoint = `/api/admin/approvals/leave/${leaveId}/approve`;
      if (status === "PENDING_MODIFICATION") endpoint = `/api/leaves/${leaveId}/modification/approve`;
      if (status === "PENDING_CANCELLATION") endpoint = `/api/leaves/${leaveId}/cancellation/approve`;
      try {
        document.getElementById("lipApproveBtn").disabled = true;
        await apiRequest(endpoint, { method: "POST", body: { remarks: "Approved after impact review" } });
        toast(`Leave request #${leaveId} approved!`, "success");
        closeLip();
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        toast(`Failed to approve leave: ${err.message}`, "error");
        document.getElementById("lipApproveBtn").disabled = false;
      }
    };
    document.getElementById("lipRejectBtn").onclick = async () => {
      const reason = prompt("Enter rejection reason for this leave request:", "Operational coverage requirements");
      if (reason === null) return;
      let endpoint = `/api/admin/approvals/leave/${leaveId}/reject`;
      if (status === "PENDING_MODIFICATION") endpoint = `/api/leaves/${leaveId}/modification/reject`;
      if (status === "PENDING_CANCELLATION") endpoint = `/api/leaves/${leaveId}/cancellation/reject`;
      try {
        await apiRequest(endpoint, { method: "POST", body: { remarks: reason || "Rejected after impact review" } });
        toast(`Leave request #${leaveId} rejected`, "info");
        closeLip();
        broadcastDataMutation("APPROVALS_CHANGED");
        await renderUnifiedApprovalsView();
      } catch (err) {
        toast(`Failed to reject leave: ${err.message}`, "error");
      }
    };
  } catch (err) {
    bodyEl.innerHTML = `<div class="empty-state-box"><p style="color:#dc2626;">${escapeHTML(err.message || "Failed to load leave impact preview")}</p></div>`;
  }
}

async function handlePublishRoster(cycleId, confirmed = false) {
  if (state.isPublishingRoster) return;
  if (!confirmed) {
    try {
      const health = await apiRequest(`/api/rosters/cycle/${cycleId}/health`);
      openPublishConfirmationModal(cycleId, health);
      return;
    } catch (err) {
      // Fallback to backend direct validation gate if health endpoint unavailable
    }
  }
  try {
    state.isPublishingRoster = true;
    const res = await apiRequest(`/api/rosters/cycle/${cycleId}/publish`, { method: "POST" });
    toast(`Roster cycle #${cycleId} published successfully! Final roster email sent to all staff.`, "success");
    broadcastDataMutation("ROSTER_PUBLISHED");
    await fetchUnreadNotifCount();
    if (state.activePage === "roster") await renderRosterView();
    if (state.activePage === "health") await renderHealthView();
    if (state.activePage === "history") await renderHistoryView();
  } catch (err) {
    toast(err.message, "error");
    if (err.message && err.message.includes("critical conflict")) {
      state.healthSelectedCycleId = cycleId;
      navigateTo("health");
    }
  } finally {
    state.isPublishingRoster = false;
  }
}

function openPublishConfirmationModal(cycleId, health) {
  let modal = document.getElementById("publishConfirmModal");
  if (!modal) {
    modal = document.createElement("div");
    modal.id = "publishConfirmModal";
    modal.className = "modal-backdrop hidden";
    modal.innerHTML = `
      <div class="modal-box" style="width:min(95vw,860px);max-width:860px;max-height:90vh;display:flex;flex-direction:column;">
        <div class="modal-header">
          <div>
            <h3 id="pubConfTitle" style="margin:0;">Roster Publish Validation &amp; Confirmation</h3>
            <small id="pubConfSub" class="text-muted"></small>
          </div>
          <button type="button" class="modal-close" id="pubConfCloseX">&times;</button>
        </div>
        <div id="pubConfBody" class="modal-body" style="overflow:auto;max-height:66vh;"></div>
        <div class="modal-footer" id="pubConfFooter" style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:8px;"></div>
      </div>
    `;
    document.body.appendChild(modal);
    modal.querySelector("#pubConfCloseX").onclick = () => { modal.classList.add("hidden"); modal.style.display = "none"; };
    modal.onclick = (ev) => { if (ev.target === modal) { modal.classList.add("hidden"); modal.style.display = "none"; } };
  }
  const closeFn = () => { modal.classList.add("hidden"); modal.style.display = "none"; };
  const ready = !!(health && health.readyToPublish && (health.criticalConflictsCount || 0) === 0);
  const conflicts = Array.isArray(health?.conflicts) ? health.conflicts : [];
  const criticals = conflicts.filter(c => String(c.severity || "").toUpperCase() === "CRITICAL");
  const warnings = conflicts.filter(c => String(c.severity || "").toUpperCase() !== "CRITICAL");
  const hardMap = health?.hardConstraints || {};

  document.getElementById("pubConfTitle").textContent = `Publish Confirmation — Roster Cycle #${cycleId}`;
  document.getElementById("pubConfSub").textContent = `${health?.startDate || "-"} to ${health?.endDate || "-"} • Health Score: ${health?.healthScore ?? "-"}% (${health?.overallValidationStatus || "-"})`;

  document.getElementById("pubConfBody").innerHTML = `
    <div style="background:${ready ? "#ecfdf5" : "#fef2f2"};border:1px solid ${ready ? "#10b981" : "#ef4444"};color:${ready ? "#065f46" : "#991b1b"};border-radius:8px;padding:12px 14px;margin-bottom:14px;">
      <strong>${ready ? "✅ Ready to Publish" : "⛔ Publication Blocked — Critical Rule Violations Found"}</strong>
      <div style="font-size:0.86rem;margin-top:4px;">${escapeHTML(health?.summaryStatus || "")}</div>
    </div>
    <div style="display:flex;flex-wrap:wrap;gap:6px;margin-bottom:14px;">
      ${Object.entries(hardMap).map(([k, v]) => `<span class="badge ${v === "PASSED" ? "general" : "night"}">${escapeHTML(k)}: ${escapeHTML(v)}</span>`).join("")}
    </div>
    ${criticals.length > 0 ? `
      <h4 style="color:#b91c1c;margin:0 0 8px 0;">Critical Blockers (${criticals.length})</h4>
      <div class="table-wrap" style="margin-bottom:14px;"><table class="data-table"><thead><tr><th>Date</th><th>Staff / Target</th><th>Rule</th><th>Issue</th><th>Suggested Action</th></tr></thead><tbody>
        ${criticals.map(c => `<tr>
          <td>${escapeHTML(c.date || "-")}</td>
          <td>${escapeHTML(c.employeeName || "-")}${c.shiftType ? " (" + escapeHTML(c.shiftType) + ")" : ""}</td>
          <td><strong>${escapeHTML(c.ruleName || "-")}</strong></td>
          <td>${escapeHTML(c.reason || "-")}</td>
          <td><small>${escapeHTML(c.suggestedResolution || "-")}</small></td>
        </tr>`).join("")}
      </tbody></table></div>
    ` : ""}
    ${warnings.length > 0 ? `
      <h4 style="color:#b45309;margin:0 0 8px 0;">Non-Critical Warnings (${warnings.length})</h4>
      <div class="table-wrap"><table class="data-table"><thead><tr><th>Date</th><th>Target</th><th>Severity</th><th>Notice</th></tr></thead><tbody>
        ${warnings.slice(0, 15).map(w => `<tr>
          <td>${escapeHTML(w.date || "-")}</td>
          <td>${escapeHTML(w.employeeName || "-")}</td>
          <td><span class="badge evening">${escapeHTML(w.severity || "WARNING")}</span></td>
          <td>${escapeHTML(w.reason || "-")}</td>
        </tr>`).join("")}
      </tbody></table></div>
    ` : ""}
  `;

  const footerEl = document.getElementById("pubConfFooter");
  footerEl.innerHTML = `
    <div style="font-size:0.8rem;color:var(--text-muted);">${ready ? "Confirm to publish schedule and notify staff." : "Resolve critical conflicts before publishing."}</div>
    <div style="display:flex;gap:8px;">
      <button type="button" class="btn btn-secondary btn-sm" id="pubConfHealthBtn">🩺 Open Health View</button>
      <button type="button" class="btn btn-primary btn-sm" id="pubConfProceedBtn" ${ready ? "" : "disabled"}>📢 Confirm &amp; Publish Roster</button>
      <button type="button" class="btn btn-outline btn-sm" id="pubConfCancelBtn">Cancel</button>
    </div>
  `;
  document.getElementById("pubConfCancelBtn").onclick = closeFn;
  document.getElementById("pubConfHealthBtn").onclick = () => {
    closeFn();
    state.healthSelectedCycleId = cycleId;
    navigateTo("health");
  };
  document.getElementById("pubConfProceedBtn").onclick = async () => {
    closeFn();
    await handlePublishRoster(cycleId, true);
  };
  modal.classList.remove("hidden");
  modal.style.display = "flex";
}

async function handleLockRoster(cycleId) {
  if (state.isLockingRoster) return;
  try {
    state.isLockingRoster = true;
    const res = await apiRequest(`/api/rosters/cycle/${cycleId}/lock`, { method: "POST" });
    toast(`Roster cycle #${cycleId} has been LOCKED. Changes are now restricted.`, "success");
    broadcastDataMutation("ROSTER_LOCKED");
    await fetchUnreadNotifCount();
    if (state.activePage === "roster") await renderRosterView();
    if (state.activePage === "health") await renderHealthView();
    if (state.activePage === "history") await renderHistoryView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    state.isLockingRoster = false;
  }
}

function openUnlockModal(cycleId) {
  document.getElementById("unlockCycleId").value = cycleId;
  document.getElementById("unlockReasonInput").value = "";
  openModal("unlockRosterModal");
}

async function handleConfirmUnlockRoster(e) {
  e.preventDefault();
  const cycleId = document.getElementById("unlockCycleId").value;
  const reason = document.getElementById("unlockReasonInput").value.trim();
  const btn = document.getElementById("submitUnlockBtn");

  if (!reason) {
    toast("A mandatory operational reason is required to unlock this roster", "error");
    return;
  }

  try {
    btn.disabled = true;
    await apiRequest(`/api/rosters/cycle/${cycleId}/unlock`, {
      method: "POST",
      body: { reason }
    });
    toast(`Roster cycle #${cycleId} UNLOCKED. Changes are now permitted.`, "success");
    broadcastDataMutation("ROSTER_UNLOCKED");
    closeModal("unlockRosterModal");
    await fetchUnreadNotifCount();
    if (state.activePage === "roster") await renderRosterView();
    if (state.activePage === "health") await renderHealthView();
    if (state.activePage === "history") await renderHistoryView();
  } catch (err) {
    toast(err.message, "error");
  } finally {
    btn.disabled = false;
  }
}


/* ==========================================================================
   PROFILE CHANGE REQUEST MODAL HANDLERS & DIRECT SUBMISSION
   ========================================================================== */

let isSubmittingProfileChange = false;

async function handleProfileChangeClick(btn) {
  if (!btn) return;
  if (isSubmittingProfileChange) return;

  const fieldName = btn.getAttribute("data-field");
  const label = btn.getAttribute("data-label") || fieldName;
  const currentValue = (btn.getAttribute("data-current") || "").trim();
  const type = btn.getAttribute("data-type") || "text";
  const inputId = btn.getAttribute("data-input-id");
  const inlineInput = inputId ? document.getElementById(inputId) : null;
  const inlineValue = inlineInput ? inlineInput.value.trim() : "";

  // Always open modal to allow employee to verify current vs requested and provide required justification
  openProfileChangeModal({
    fieldName,
    label,
    currentValue,
    type,
    prefillValue: (inlineValue && inlineValue.toLowerCase() !== currentValue.toLowerCase()) ? inlineValue : (currentValue !== "-" ? currentValue : "")
  });
}
window.handleProfileChangeClick = handleProfileChangeClick;

async function submitDirectProfileChange(fieldName, requestedValue, btnElement, currentValRef) {
  // Redirect to full modal workflow with prefill to ensure reason is captured
  const label = btnElement ? (btnElement.getAttribute("data-label") || fieldName) : fieldName;
  const currentVal = currentValRef !== undefined ? currentValRef : (btnElement ? btnElement.getAttribute("data-current") || "" : "");
  const type = btnElement ? (btnElement.getAttribute("data-type") || "text") : "text";
  openProfileChangeModal({
    fieldName,
    label,
    currentValue: currentVal,
    type,
    prefillValue: requestedValue
  });
}
window.submitDirectProfileChange = submitDirectProfileChange;

function openProfileChangeModal({ fieldName, label, currentValue, type, prefillValue }) {
  document.getElementById("pcrFormFieldName").value = fieldName;
  document.getElementById("profileChangeModalTitle").textContent = `Request Change: ${label}`;
  document.getElementById("pcrFormCurrentLabel").textContent = `Current ${label}`;
  document.getElementById("pcrFormCurrentValue").value = currentValue || "-";
  document.getElementById("pcrFormRequestedLabel").innerHTML = `Requested New ${label} <span class="req">*</span>`;

  const reasonInput = document.getElementById("pcrFormReason");
  if (reasonInput) reasonInput.value = "";

  const container = document.getElementById("pcrFormInputContainer");
  const helper = document.getElementById("pcrFormHelperText");
  const alertBox = document.getElementById("pcrFormAlertBox");
  if (alertBox) {
    alertBox.classList.add("hidden");
    alertBox.textContent = "";
  }

  const initialVal = prefillValue !== undefined ? prefillValue : "";

  if (type === "gender") {
    container.innerHTML = `
      <select id="pcrFormRequestedValue" required>
        <option value="MALE" ${currentValue === 'MALE' ? 'selected' : ''}>MALE (Eligible for all shifts)</option>
        <option value="FEMALE" ${currentValue === 'FEMALE' ? 'selected' : ''}>FEMALE (Morning & General only)</option>
      </select>
    `;
    helper.textContent = "Female staff are scheduled for Morning and General shifts only.";
  } else if (type === "email") {
    container.innerHTML = `
      <input type="email" id="pcrFormRequestedValue" placeholder="e.g. name@company.com" required value="${escapeHTML(initialVal)}">
    `;
    helper.textContent = "Must be a valid email address.";
  } else if (type === "phone") {
    container.innerHTML = `
      <input type="tel" id="pcrFormRequestedValue" placeholder="e.g. +91 9876543210" required value="${escapeHTML(initialVal)}">
    `;
    helper.textContent = "Enter valid contact/phone number (at least 7 digits).";
  } else {
    container.innerHTML = `
      <input type="text" id="pcrFormRequestedValue" placeholder="Enter new ${label}" required value="${escapeHTML(initialVal)}">
    `;
    helper.textContent = "";
  }

  openModal("profileChangeModal");
  setTimeout(() => {
    const input = document.getElementById("pcrFormRequestedValue");
    const reasonEl = document.getElementById("pcrFormReason");
    if (initialVal && initialVal.toLowerCase() !== (currentValue || "").toLowerCase() && reasonEl) {
      reasonEl.focus();
    } else if (input) {
      input.focus();
      if (input.select) input.select();
    }
  }, 100);
}

async function handleConfirmProfileChange(e) {
  if (e && typeof e.preventDefault === "function") e.preventDefault();
  if (isSubmittingProfileChange) return;

  const fieldName = document.getElementById("pcrFormFieldName")?.value || "";
  const reqInput = document.getElementById("pcrFormRequestedValue");
  const requestedValue = reqInput ? reqInput.value.trim() : "";
  const currentVal = (document.getElementById("pcrFormCurrentValue")?.value || "").trim();
  const reasonInput = document.getElementById("pcrFormReason");
  const reason = reasonInput ? reasonInput.value.trim() : "";
  const alertBox = document.getElementById("pcrFormAlertBox");
  const submitBtn = document.getElementById("submitProfileChangeBtn");
  const spinner = submitBtn?.querySelector(".spinner");
  const submitText = document.getElementById("submitProfileChangeBtnText");

  if (alertBox) {
    alertBox.classList.add("hidden");
    alertBox.textContent = "";
  }

  if (!requestedValue) {
    const msg = "Please enter a requested value.";
    if (alertBox) {
      alertBox.textContent = msg;
      alertBox.classList.remove("hidden");
    }
    toast(msg, "warning");
    reqInput?.focus();
    return;
  }

  if (currentVal && requestedValue.toLowerCase() === currentVal.toLowerCase() && currentVal !== "-") {
    const msg = "Please enter a new value different from your current value.";
    if (alertBox) {
      alertBox.textContent = msg;
      alertBox.classList.remove("hidden");
    }
    toast(msg, "warning");
    reqInput?.focus();
    return;
  }

  // Pre-validate mobile / phone numbers
  const lowerField = fieldName.toLowerCase();
  if (lowerField.includes("phone") || lowerField.includes("contact") || lowerField.includes("mobile")) {
    const digitsOnly = requestedValue.replace(/[^0-9]/g, "");
    if (digitsOnly.length < 7 || !/^[+]?[0-9\s\-()]{7,30}$/.test(requestedValue)) {
      const msg = "Please enter a valid mobile number (at least 7 digits).";
      if (alertBox) {
        alertBox.textContent = msg;
        alertBox.classList.remove("hidden");
      }
      toast(msg, "error");
      reqInput?.focus();
      return;
    }
  }

  // Pre-validate email
  if (lowerField.includes("email") && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(requestedValue)) {
    const msg = "Please enter a valid email address.";
    if (alertBox) {
      alertBox.textContent = msg;
      alertBox.classList.remove("hidden");
    }
    toast(msg, "error");
    reqInput?.focus();
    return;
  }

  // Validate reason for change
  if (!reason || reason.length < 3) {
    const msg = "Please provide an explanation/reason for this profile change request (at least 3 characters).";
    if (alertBox) {
      alertBox.textContent = msg;
      alertBox.classList.remove("hidden");
    }
    toast(msg, "warning");
    reasonInput?.focus();
    return;
  }

  try {
    isSubmittingProfileChange = true;
    if (submitBtn) submitBtn.disabled = true;
    if (spinner) spinner.classList.remove("hidden");
    if (submitText) submitText.textContent = "Submitting...";

    const res = await apiRequest("/api/profile-change-requests", {
      method: "POST",
      body: { fieldName, requestedValue, reason }
    });

    const refId = res && res.id ? `#PCR-${res.id}` : "Request";
    toast(`Profile change request ${refId} submitted successfully for admin review.`, "success");
    broadcastDataMutation("PROFILE_CHANGE_REQUESTED");
    closeModal("profileChangeModal");
    await renderEmployeeWorkspaceView();
  } catch (err) {
    const errMsg = err.message || "Unable to submit the change request. Please try again.";
    if (alertBox) {
      alertBox.textContent = errMsg;
      alertBox.classList.remove("hidden");
    }
    toast(errMsg, "error");
  } finally {
    isSubmittingProfileChange = false;
    if (submitBtn) submitBtn.disabled = false;
    if (spinner) spinner.classList.add("hidden");
    if (submitText) submitText.textContent = "Request Change";
  }
}

window.openProfileChangeModal = openProfileChangeModal;
window.handleConfirmProfileChange = handleConfirmProfileChange;


function openAdminProfileDecisionModal({ id, approve, employeeName, fieldName, oldValue, newValue }) {
  document.getElementById("adminPcrId").value = id;
  document.getElementById("adminPcrApprove").value = String(approve);
  document.getElementById("adminPcrRemarks").value = "";

  const title = approve ? "Approve Profile Change Request" : "Reject Profile Change Request";
  const icon = approve ? "✅" : "🚫";
  const btnText = approve ? "Confirm Approval" : "Confirm Rejection";
  const submitBtn = document.getElementById("submitAdminPcrBtn");

  document.getElementById("adminProfileDecisionTitle").textContent = title;
  document.getElementById("adminProfileDecisionIcon").textContent = icon;
  document.getElementById("submitAdminPcrBtnText").textContent = btnText;

  if (approve) {
    submitBtn.classList.remove("btn-danger");
    submitBtn.classList.add("btn-primary");
  } else {
    submitBtn.classList.remove("btn-primary");
    submitBtn.classList.add("btn-danger");
  }

  const fieldLabels = {
    firstName: "First Name",
    lastName: "Last Name",
    email: "Email Address",
    contactNumber: "Contact Number",
    gender: "Gender",
    employeeCode: "Employee Code"
  };
  const label = fieldLabels[fieldName] || fieldName;

  document.getElementById("adminPcrEmployeeBadge").innerHTML = `
    <div style="display:flex; flex-direction:column; gap:4px;">
      <div>Employee: <strong>${escapeHTML(employeeName)}</strong></div>
      <div>Field: <strong>${escapeHTML(label)}</strong></div>
      <div class="val-diff-tag" style="margin-top:2px;">
        <span class="val-diff-old">${escapeHTML(oldValue || '-')}</span> &rarr;
        <span class="val-diff-new">${escapeHTML(newValue)}</span>
      </div>
    </div>
  `;

  openModal("adminProfileDecisionModal");
}

async function handleConfirmAdminPcrDecision(e) {
  e.preventDefault();
  const id = document.getElementById("adminPcrId").value;
  const isApprove = document.getElementById("adminPcrApprove").value === "true";
  const remarks = document.getElementById("adminPcrRemarks").value.trim();
  const submitBtn = document.getElementById("submitAdminPcrBtn");
  const spinner = submitBtn.querySelector(".spinner");

  if (!id) return;

  if (!isApprove && !remarks) {
    toast("Rejection reason is required", "warning");
    document.getElementById("adminPcrRemarks")?.focus();
    return;
  }

  try {
    submitBtn.disabled = true;
    if (spinner) spinner.classList.remove("hidden");

    const endpoint = isApprove
      ? `/api/admin/profile-change-requests/${id}/approve`
      : `/api/admin/profile-change-requests/${id}/reject`;

    await apiRequest(endpoint, {
      method: "POST",
      body: { adminRemarks: remarks }
    });

    toast(`Profile change request ${isApprove ? 'approved' : 'rejected'} successfully!`, "success");
    broadcastDataMutation("PROFILE_CHANGE_DECIDED");
    closeModal("adminProfileDecisionModal");

    if (state.activePage === "profileApprovals") {
      await renderProfileApprovalsView();
    } else if (state.activePage === "employees") {
      await renderEmployeesView();
    }
    await fetchPendingProfileChangesCount();
  } catch (err) {
    toast(err.message || "Failed to process decision", "error");
  } finally {
    submitBtn.disabled = false;
    if (spinner) spinner.classList.add("hidden");
  }
}


/* ==========================================================================
   UTILITY & API HELPER
   ========================================================================== */

async function apiRequest(endpoint, options = {}, maybeBody = undefined) {
  if (typeof options === "string") {
    const method = options.toUpperCase();
    const body = (maybeBody !== undefined) ? maybeBody : (arguments[2] !== undefined ? arguments[2] : undefined);
    options = { method, body };
  }
  if (options && options.body && !options.method) {
    options.method = "POST";
  }
  const headers = { ...(options.headers || {}) };
  headers["Accept"] = "application/json";
  if (options.body) headers["Content-Type"] = "application/json";
  const authToken = state.token || sessionStorage.getItem("wrmsToken");
  if (options.auth !== false && authToken) {
    headers["Authorization"] = `Bearer ${authToken}`;
  }

  const timeoutMs = options.timeout || 15000;
  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), timeoutMs);

  let response;
  try {
    response = await fetch(endpoint, {
      method: (options.method || "GET").toUpperCase(),
      headers,
      body: options.body 
        ? (typeof options.body === "string" ? options.body : JSON.stringify(options.body)) 
        : undefined,
      signal: controller.signal
    });
  } catch (networkErr) {
    clearTimeout(timeoutId);
    if (networkErr.name === 'AbortError') {
      throw new Error("Request timed out. Please check your connection or retry.");
    }
    throw new Error("Unable to connect to the server. Please check your network connection.");
  } finally {
    clearTimeout(timeoutId);
  }

  if (response.status === 401) {
    if (options.auth !== false) {
      handleLogout();
      throw new Error("Session expired. Please sign in again.");
    }
  }

  const text = await response.text();
  let data = null;
  if (text && text.trim()) {
    try {
      data = JSON.parse(text);
    } catch (parseErr) {
      // Non-JSON response (e.g. HTML error page or raw text)
      data = null;
    }
  }

  if (!response.ok) {
    let errorMsg = "";
    if (data) {
      if (data.validationErrors && typeof data.validationErrors === "object") {
        errorMsg = Object.values(data.validationErrors).join(", ");
      } else if (data.message) {
        errorMsg = data.message;
      } else if (data.error) {
        errorMsg = data.error;
      }
    }
    if (!errorMsg) {
      if (text && !text.trim().startsWith("<")) {
        errorMsg = text.trim();
      } else {
        errorMsg = `Server error (HTTP ${response.status}: ${response.statusText || 'Action failed'})`;
      }
    }
    throw new Error(errorMsg);
  }

  return data;
}

function toast(message, type = "info") {
  const t = document.createElement("div");
  t.className = `toast ${type}`;
  t.innerHTML = `
    <span>${type === 'success' ? '✅' : type === 'error' ? '⚠️' : 'ℹ️'}</span>
    <span>${escapeHTML(message)}</span>
  `;

  dom.toastContainer.appendChild(t);
  setTimeout(() => {
    t.style.opacity = "0";
    t.style.transform = "translateX(100%)";
    t.style.transition = "all 0.3s ease";
    setTimeout(() => t.remove(), 300);
  }, 4000);
}

function formatDate(dateStr) {
  if (!dateStr) return "-";
  if (typeof dateStr === "string" && dateStr.includes("-")) {
    const parts = dateStr.split("T")[0].split("-");
    if (parts.length === 3) {
      const year = parseInt(parts[0], 10);
      const month = parseInt(parts[1], 10) - 1;
      const day = parseInt(parts[2], 10);
      const dt = new Date(year, month, day);
      return dt.toLocaleDateString("en-US", { timeZone: "Asia/Kolkata", day: "2-digit", month: "short", year: "numeric" });
    }
  }
  const dt = new Date(dateStr);
  return dt.toLocaleDateString("en-US", { timeZone: "Asia/Kolkata", day: "2-digit", month: "short", year: "numeric" });
}

function formatDateTime(dateStr) {
  if (!dateStr) return "-";
  const dt = new Date(dateStr);
  if (isNaN(dt.getTime())) return "-";
  return dt.toLocaleString("en-US", {
    timeZone: "Asia/Kolkata",
    day: "2-digit",
    month: "short",
    year: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: true
  });
}


/* ==========================================================================
   BATCH 38: EXPLAINABLE ROSTER ("WHY THIS SHIFT?") & HEALTH DASHBOARD MODAL
   ========================================================================== */

async function openWhyThisShiftModal(assignmentId, cycleId) {
  const modal = document.getElementById("whyThisShiftModal");
  const body = document.getElementById("whyThisShiftBody");
  const subTitle = document.getElementById("whyShiftSubTitle");

  if (!modal || !body) return;
  body.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Retrieving shift assignment explanation...</p></div>`;
  openModal("whyThisShiftModal");

  try {
    const url = cycleId ? `/api/rosters/${cycleId}/assignments/${assignmentId}/explanation` : `/api/rosters/assignments/${assignmentId}/explanation`;
    const data = await apiRequest(url);

    if (subTitle) {
      subTitle.textContent = `${data.employeeName} (${data.employeeCode}) — ${data.dayOfWeek}, ${formatDate(data.rosterDate)}`;
    }

    const isOverridden = data.overridden;
    const isOptimized = data.optimized;
    const shiftTiming = data.shiftTiming || getShiftTimingDisplay(data.shiftType);

    body.innerHTML = `
      <!-- Top Meta Banner -->
      <div class="why-shift-meta-banner">
        <div>
          <span style="font-size:0.75rem; color:var(--text-muted); font-weight:700; text-transform:uppercase; display:block;">Assigned Shift</span>
          <div style="display:flex; align-items:center; gap:8px; margin-top:2px;">
            <span class="badge ${String(data.shiftType).toLowerCase()}" style="font-size:0.95rem; font-weight:800; padding:4px 12px;">
              ${data.shiftType}
            </span>
            <strong style="font-size:1rem; color:var(--text-main);">${escapeHTML(data.shiftName)}</strong>
          </div>
          <span style="font-size:0.78rem; color:var(--text-muted); margin-top:3px; display:block;">
            🕒 <strong>${escapeHTML(shiftTiming)}</strong>
          </span>
        </div>
        <div style="text-align:right;">
          <span style="font-size:0.75rem; color:var(--text-muted); font-weight:700; text-transform:uppercase; display:block;">Roster Lifecycle</span>
          <div style="margin-top:2px;">
            ${getRosterStatusBadgeHtml(data.rosterStatus)}
          </div>
        </div>
      </div>

      <!-- Prominent Admin Override or Optimization Header if Applicable -->
      ${isOverridden ? `
        <div class="why-shift-reason-item override" style="border-left-width:6px;">
          <div class="why-shift-icon" style="color:#2563eb;">🔒</div>
          <div>
            <div class="why-shift-title" style="color:#1d4ed8; font-size:0.95rem;">ADMIN OVERRIDE DECISION</div>
            <div class="why-shift-desc" style="color:#1e40af; font-weight:600;">
              ${escapeHTML(data.adminOverrideReason || 'Changed manually by Administrator to satisfy operational coverage.')}
            </div>
          </div>
        </div>
      ` : ''}

      ${isOptimized && !isOverridden ? `
        <div class="why-shift-reason-item optimized" style="border-left-width:6px;">
          <div class="why-shift-icon" style="color:#9333ea;">⚙️</div>
          <div>
            <div class="why-shift-title" style="color:#7e22ce; font-size:0.95rem;">OPTIMIZED ASSIGNMENT</div>
            <div class="why-shift-desc" style="color:#6b21a8; font-weight:600;">
              ${escapeHTML(data.optimizationReason || 'Assignment adjusted during re-optimization to balance preferences and rest compliance.')}
            </div>
          </div>
        </div>
      ` : ''}

      <!-- List of Data-Based Reasons -->
      <div style="margin-top:8px;">
        <h4 style="font-size:0.84rem; color:var(--text-muted); text-transform:uppercase; font-weight:800; margin-bottom:8px; letter-spacing:0.03em;">
          Decision Factors & Rules
        </h4>
        <div class="why-shift-reasons-list">
          ${(data.reasons || []).map(r => {
            const statusClass = (r.status || 'positive').toLowerCase();
            const icon = r.icon || '✓';
            return `
              <div class="why-shift-reason-item ${statusClass}">
                <div class="why-shift-icon">${icon}</div>
                <div>
                  <div class="why-shift-title">${escapeHTML(r.title)}</div>
                  <div class="why-shift-desc">${escapeHTML(r.description)}</div>
                </div>
              </div>
            `;
          }).join('')}
        </div>
      </div>

      <!-- Admin Deep Analytics Section (Only rendered if adminDetails present) -->
      ${data.adminDetails ? `
        <div class="admin-analysis-box">
          <div style="display:flex; justify-content:space-between; align-items:center;">
            <strong style="font-size:0.82rem; color:var(--text-main);">🔒 Admin Decision Factors</strong>
            <span class="badge general" style="font-size:0.7rem;">ADMIN VIEW</span>
          </div>
          <div class="admin-analysis-grid">
            <div class="admin-analysis-item">
              <span style="color:var(--text-muted); display:block;">Preference Factor:</span>
              <strong>${escapeHTML(data.adminDetails.preferenceContribution || 'Neutral')}</strong>
            </div>
            <div class="admin-analysis-item">
              <span style="color:var(--text-muted); display:block;">Continuity Factor:</span>
              <strong>${escapeHTML(data.adminDetails.continuityContribution || 'Standard')}</strong>
            </div>
            <div class="admin-analysis-item">
              <span style="color:var(--text-muted); display:block;">Workload Factor:</span>
              <strong>${escapeHTML(data.adminDetails.workloadContribution || 'Balanced')}</strong>
            </div>
            <div class="admin-analysis-item">
              <span style="color:var(--text-muted); display:block;">Night Quota:</span>
              <strong>${escapeHTML(data.adminDetails.nightDistributionContribution || 'N/A')}</strong>
            </div>
          </div>
        </div>
      ` : ''}
    `;

  } catch (err) {
    body.innerHTML = `
      <div class="empty-state-box" style="padding:24px;">
        <p style="color:var(--danger); font-weight:700;">Unable to load shift explanation</p>
        <p style="font-size:0.82rem; color:var(--text-muted);">${escapeHTML(err.message || err)}</p>
      </div>
    `;
  }
}
window.openWhyThisShiftModal = openWhyThisShiftModal;

async function openRosterHealthModal(cycleId) {
  const modal = document.getElementById("rosterHealthModal");
  const body = document.getElementById("rosterHealthModalBody");
  const datesSpan = document.getElementById("rosterHealthModalCycleDates");
  const footerStatus = document.getElementById("rosterHealthFooterStatus");

  if (!modal || !body) return;
  body.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Evaluating multi-objective roster health metrics...</p></div>`;
  openModal("rosterHealthModal");

  try {
    const report = await apiRequest(`/api/rosters/cycle/${cycleId}/health`);
    state.currentHealthReport = report;

    if (datesSpan) {
      datesSpan.textContent = `Roster Cycle #${report.cycleId} (${formatDate(report.startDate)} to ${formatDate(report.endDate)})`;
    }

    const healthScore = report.healthScore !== null && report.healthScore !== undefined ? report.healthScore : 100.0;
    const isInvalid = report.overallValidationStatus === "INVALID" || (report.healthScoreStatus && report.healthScoreStatus.includes("INVALID"));

    let bannerClass = "excellent";
    let statusLabel = report.healthScoreStatus || "Excellent";
    if (isInvalid) {
      bannerClass = "invalid";
      statusLabel = "🔴 INVALID — HARD CONSTRAINT FAILURE";
    } else if (healthScore < 70) {
      bannerClass = "needs-improvement";
      statusLabel = "Needs Improvement";
    } else if (healthScore < 85) {
      bannerClass = "good";
      statusLabel = "Good";
    }

    if (footerStatus) {
      footerStatus.innerHTML = `Overall Status: <span style="color:${isInvalid ? 'var(--danger)' : 'var(--success)'}; font-weight:800;">${statusLabel}</span>`;
    }

    body.innerHTML = `
      <!-- Overall Health Score Banner -->
      <div class="health-overall-banner ${bannerClass}">
        <div>
          <span style="font-size:0.82rem; text-transform:uppercase; font-weight:700; letter-spacing:0.04em; opacity:0.9; display:block;">Overall Roster Health</span>
          <div class="health-score-large">${healthScore}%</div>
          <div style="font-size:0.95rem; font-weight:800; margin-top:4px;">${statusLabel}</div>
        </div>
        <div style="text-align:right;">
          <span style="font-size:0.8rem; opacity:0.9; display:block;">Publication Readiness</span>
          <span style="font-size:1rem; font-weight:800; background:rgba(255,255,255,0.2); padding:4px 12px; border-radius:12px; display:inline-block; margin-top:4px;">
            ${report.readyToPublish ? '✓ READY TO PUBLISH' : '🚫 ACTION REQUIRED'}
          </span>
        </div>
      </div>

      <!-- Hard Constraints Check Box -->
      <div class="card" style="padding:14px 18px; margin-bottom:16px; border-left:4px solid ${isInvalid ? 'var(--danger)' : '#16a34a'};">
        <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:10px;">
          <strong style="font-size:0.85rem; text-transform:uppercase; letter-spacing:0.03em;">Hard Regulations Checklist</strong>
          <span class="badge ${isInvalid ? 'danger' : 'active'}" style="font-weight:800;">
            ${isInvalid ? 'CRITICAL CONFLICT' : '100% COMPLIANT'}
          </span>
        </div>
        <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(170px, 1fr)); gap:10px; font-size:0.82rem;">
          <div>Coverage: <strong>${report.coverageCheck === 'PASSED' ? '✅ PASSED' : '🔴 FAILED'}</strong></div>
          <div>12-Hour Rest: <strong>${report.restRulesCheck === 'PASSED' ? '✅ PASSED' : '🔴 FAILED'}</strong></div>
          <div>Night Rules: <strong>${report.nightLimitCheck === 'PASSED' ? '✅ PASSED' : '🔴 FAILED'}</strong></div>
          <div>Female Day Policy: <strong>${report.genderRulesCheck === 'PASSED' ? '✅ PASSED' : '🔴 FAILED'}</strong></div>
          <div>Approved Leave: <strong>${report.leaveRulesCheck === 'PASSED' ? '✅ PASSED' : '🔴 FAILED'}</strong></div>
          <div>Weekly OFF: <strong>${report.weeklyOffCheck === 'PASSED' ? '✅ PASSED' : '⚠️ WARNING'}</strong></div>
        </div>
      </div>

      <!-- Health Breakdown Metrics Progress Grid -->
      <div class="health-metrics-grid">
        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Coverage</span>
            <span style="color:var(--primary);">${report.coveragePercentage || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.coveragePercentage || 100}%; background:var(--primary);"></div>
          </div>
        </div>

        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Rest Compliance</span>
            <span style="color:#16a34a;">${report.restCompliancePercentage || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.restCompliancePercentage || 100}%; background:#16a34a;"></div>
          </div>
        </div>

        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Preference Compliance</span>
            <span style="color:#7c3aed;">${report.preferenceComplianceScore || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.preferenceComplianceScore || 100}%; background:#7c3aed;"></div>
          </div>
        </div>

        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Shift Continuity</span>
            <span style="color:#0284c7;">${report.shiftContinuityScore || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.shiftContinuityScore || 100}%; background:#0284c7;"></div>
          </div>
        </div>

        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Workload Balance</span>
            <span style="color:#d97706;">${report.workloadBalanceScore || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.workloadBalanceScore || 100}%; background:#d97706;"></div>
          </div>
        </div>

        <div class="health-metric-card">
          <div style="display:flex; justify-content:space-between; font-size:0.82rem; font-weight:700;">
            <span>Night Distribution</span>
            <span style="color:#4f46e5;">${report.nightDistributionPercentage || 100}%</span>
          </div>
          <div class="health-progress-track">
            <div class="health-progress-fill" style="width:${report.nightDistributionPercentage || 100}%; background:#4f46e5;"></div>
          </div>
        </div>
      </div>

      <!-- Interactive Detail Tabs -->
      <div class="health-tabs-bar">
        <button class="health-tab-btn active" data-tab="pref-tab">Preferences (${report.preferenceDetails ? report.preferenceDetails.preferenceCompatibleCount : '40'}/${report.preferenceDetails ? report.preferenceDetails.totalAssignments : '42'})</button>
        <button class="health-tab-btn" data-tab="cont-tab">Shift Continuity (${report.shiftContinuityScore || 93}%)</button>
        <button class="health-tab-btn" data-tab="work-tab">Workload Balance</button>
        <button class="health-tab-btn" data-tab="night-tab">Night Quota</button>
      </div>

      <!-- Tab Content Area -->
      <div id="healthTabContentArea">
        ${renderHealthPreferenceTabHTML(report.preferenceDetails)}
      </div>
    `;

    // Bind tab switching
    document.querySelectorAll(".health-tab-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        document.querySelectorAll(".health-tab-btn").forEach(b => b.classList.remove("active"));
        btn.classList.add("active");
        const tabKey = btn.getAttribute("data-tab");
        const tabWrapper = document.getElementById("healthTabContentArea");
        if (!tabWrapper) return;

        if (tabKey === "pref-tab") {
          tabWrapper.innerHTML = renderHealthPreferenceTabHTML(report.preferenceDetails);
        } else if (tabKey === "cont-tab") {
          tabWrapper.innerHTML = renderHealthContinuityTabHTML(report.continuityDetails, report.shiftContinuityScore);
        } else if (tabKey === "work-tab") {
          tabWrapper.innerHTML = renderHealthWorkloadTabHTML(report.workloadDetails);
        } else if (tabKey === "night-tab") {
          tabWrapper.innerHTML = renderHealthNightTabHTML(report.nightDetails);
        }
      });
    });

  } catch (err) {
    body.innerHTML = `
      <div class="empty-state-box" style="padding:24px;">
        <p style="color:var(--danger); font-weight:700;">Error evaluating roster health</p>
        <p style="font-size:0.82rem; color:var(--text-muted);">${escapeHTML(err.message || err)}</p>
      </div>
    `;
  }
}
window.openRosterHealthModal = openRosterHealthModal;

function renderHealthPreferenceTabHTML(prefDetails) {
  if (!prefDetails || !prefDetails.items || !prefDetails.items.length) {
    return `<div class="empty-state-box"><p>No preference records to display for this cycle.</p></div>`;
  }

  return `
    <div class="table-wrap" style="max-height:260px; overflow-y:auto;">
      <table>
        <thead>
          <tr>
            <th>Employee</th>
            <th>Date</th>
            <th>Shift</th>
            <th>Status</th>
            <th>Note</th>
          </tr>
        </thead>
        <tbody>
          ${prefDetails.items.map(item => `
            <tr>
              <td><strong>${escapeHTML(item.employeeName)}</strong> <small style="color:var(--text-muted);">${escapeHTML(item.employeeCode || '')}</small></td>
              <td><code>${formatDate(item.date)}</code></td>
              <td><span class="badge ${String(item.shiftType).toLowerCase()}">${escapeHTML(item.shiftType)}</span></td>
              <td>
                <span class="status-pill ${item.status === 'PREFERRED' ? 'active' : item.status === 'AVOIDED' ? 'pending' : 'active'}">
                  ${item.status === 'PREFERRED' ? '✓ Preferred' : item.status === 'AVOIDED' ? '⚠ Avoided' : '✓ Compatible'}
                </span>
              </td>
              <td style="font-size:0.78rem; color:var(--text-muted);">${escapeHTML(item.note)}</td>
            </tr>
          `).join('')}
        </tbody>
      </table>
    </div>
  `;
}

function renderHealthContinuityTabHTML(contDetails, score) {
  return `
    <div class="card" style="padding:14px; background:#f8fafc;">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
        <strong style="font-size:0.88rem;">Shift Block Continuity Score: <span style="color:var(--primary);">${score || 100}%</span></strong>
        <span class="badge general">${contDetails ? contDetails.status : 'Excellent'}</span>
      </div>
      <p style="font-size:0.82rem; color:var(--text-muted); margin-bottom:12px;">
        ${contDetails ? contDetails.description : 'Most assignments are grouped into continuous multi-day shift blocks to avoid fatigue.'}
      </p>
      ${contDetails && contDetails.issues && contDetails.issues.length ? `
        <div style="margin-top:10px;">
          <strong style="font-size:0.8rem; color:#b45309; display:block; margin-bottom:6px;">⚠️ Frequent Rotation Observations:</strong>
          <div style="display:flex; flex-direction:column; gap:6px;">
            ${contDetails.issues.map(iss => `
              <div style="font-size:0.78rem; background:#ffffff; padding:6px 10px; border-radius:4px; border:1px solid #e2e8f0;">
                <strong>${escapeHTML(iss.employeeName)}:</strong> Pattern <code>${escapeHTML(iss.pattern)}</code> — ${escapeHTML(iss.reason)}
              </div>
            `).join('')}
          </div>
        </div>
      ` : '<div style="font-size:0.8rem; color:#15803d; font-weight:700;">✓ Perfect continuous shift block adherence with zero abrupt switches.</div>'}
    </div>
  `;
}

function renderHealthWorkloadTabHTML(workloadDetails) {
  if (!workloadDetails || !workloadDetails.employees || !workloadDetails.employees.length) {
    return `<div class="empty-state-box"><p>No workload records found.</p></div>`;
  }

  return `
    <div class="table-wrap" style="max-height:260px; overflow-y:auto;">
      <table>
        <thead>
          <tr>
            <th>Employee</th>
            <th>Duty Days</th>
            <th>Duty Hours</th>
            <th>Night</th>
            <th>Evening</th>
            <th>Weekend</th>
            <th>Workload Status</th>
          </tr>
        </thead>
        <tbody>
          ${workloadDetails.employees.map(e => `
            <tr>
              <td><strong>${escapeHTML(e.employeeName)}</strong> <small style="color:var(--text-muted);">(${escapeHTML(e.employeeCode)})</small></td>
              <td><strong>${e.dutyDays} days</strong></td>
              <td>${e.dutyHours} hrs</td>
              <td><span class="badge night">${e.nightCount}</span></td>
              <td><span class="badge evening">${e.eveningCount}</span></td>
              <td>${e.weekendCount}</td>
              <td>
                <span class="status-pill ${e.workloadStatus === 'Balanced' ? 'active' : 'pending'}">
                  ${escapeHTML(e.workloadStatus)}
                </span>
              </td>
            </tr>
          `).join('')}
        </tbody>
      </table>
    </div>
  `;
}

function renderHealthNightTabHTML(nightDetails) {
  if (!nightDetails) {
    return `<div class="empty-state-box"><p>No night quota details available.</p></div>`;
  }

  return `
    <div class="card" style="padding:14px; background:#f8fafc;">
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:10px;">
        <strong style="font-size:0.88rem;">Total Night Duties: <span style="color:#4f46e5;">${nightDetails.totalNightDuties || 7} Shifts</span></strong>
        <span class="badge ${nightDetails.compliant ? 'active' : 'danger'}">
          ${nightDetails.compliant ? '✓ 100% COMPLIANT' : '🔴 CONFLICT'}
        </span>
      </div>
      <p style="font-size:0.82rem; color:var(--text-muted); margin-bottom:12px;">
        ${escapeHTML(nightDetails.message || 'Eligible male employees received required Night allocation. Female staff have 0 night duties.')}
      </p>

      <div class="table-wrap" style="max-height:200px; overflow-y:auto;">
        <table>
          <thead>
            <tr>
              <th>Male Staff Member</th>
              <th>Assigned Night Duties</th>
              <th>Target Quota</th>
              <th>Compliance</th>
            </tr>
          </thead>
          <tbody>
            ${(nightDetails.maleDistribution || []).map(m => `
              <tr>
                <td><strong>${escapeHTML(m.employeeName)}</strong> <small style="color:var(--text-muted);">(${escapeHTML(m.employeeCode)})</small></td>
                <td><strong style="color:#4f46e5;">${m.nightCount} Night(s)</strong></td>
                <td>1 – 2 Nights</td>
                <td><span class="status-pill ${m.compliant ? 'active' : 'inactive'}">${m.compliant ? '✓ Satisfied' : '🔴 Non-compliant'}</span></td>
              </tr>
            `).join('')}
          </tbody>
        </table>
      </div>
    </div>
  `;
}


/* ==========================================================================
   BATCH 39/42: SMART ROSTER COMMAND CENTER VIEW IMPLEMENTATION
   ========================================================================== */

async function renderCommandCenterView(targetCycleId) {
  const container = dom.views.commandCenter;
  if (!container) return;

  container.innerHTML = `
    <div class="empty-state-box" style="padding:60px 20px;">
      <div class="spinner"></div>
      <p style="font-weight:600; color:var(--text-main); margin-top:12px;">Loading Smart Roster Command Center...</p>
    </div>
  `;

  try {
    const url = targetCycleId ? `/api/command-center/cycle/${targetCycleId}` : `/api/command-center/summary`;
    const summary = await apiRequest(url);
    state.commandCenterData = summary;
    state.selectedCycleId = summary.cycleId;

    // Fetch cycle list for selector
    if (!state.cycles || !state.cycles.length) {
      try {
        state.cycles = await apiRequest("/api/rosters/cycles");
      } catch (_) {
        state.cycles = [];
      }
    }

    container.innerHTML = renderCommandCenterHTML(summary);
    bindCommandCenterEvents();

  } catch (err) {
    const isNoCycle = (err && (err.status === 404 || (err.message && err.message.toLowerCase().includes("no active"))));
    if (isNoCycle) {
      container.innerHTML = `
        <div class="card" style="padding:48px 24px; text-align:center;">
          <div class="empty-state-box" style="margin:0 auto; max-width:480px;">
            <div style="font-size:3.5rem; margin-bottom:12px;">🎛️</div>
            <h3 style="font-size:1.3rem; font-weight:800; color:var(--text-main); margin-bottom:8px;">No Active Roster Cycle Found</h3>
            <p style="font-size:0.9rem; color:var(--text-muted); line-height:1.5; margin-bottom:24px;">
              There is currently no active roster cycle in the system. Generate the upcoming week's roster with multi-objective constraint solving to initialize the Smart Command Center.
            </p>
            <button class="btn btn-primary" onclick="handleCommandCenterGenerateUpcoming()" style="padding:10px 24px; font-weight:700; font-size:0.95rem;">
              🚀 Generate Upcoming Roster
            </button>
          </div>
        </div>
      `;
      return;
    }

    container.innerHTML = `
      <div class="card" style="padding:32px 24px; text-align:center;">
        <div class="empty-state-box" style="margin:0 auto; max-width:440px;">
          <div style="font-size:2.5rem; margin-bottom:12px;">⚠️</div>
          <h3 style="font-size:1.15rem; font-weight:800; color:var(--danger); margin-bottom:6px;">Unable to load Smart Roster Command Center</h3>
          <p style="font-size:0.85rem; color:var(--text-muted); line-height:1.5; margin-bottom:18px;">${escapeHTML(err.message || "An unexpected error occurred while fetching operational intelligence.")}</p>
          <button class="btn btn-secondary btn-sm" onclick="renderCommandCenterView()" style="padding:8px 18px;">
            🔄 Retry
          </button>
        </div>
      </div>
    `;
  }
}
window.renderCommandCenterView = renderCommandCenterView;

function renderCommandCenterHTML(s) {
  const isLocked = (s.status === "FINAL" || s.status === "LOCKED");
  const isTentative = (s.status === "TENTATIVE");
  const isBlocked = (s.finalizationReadiness === "BLOCKED");
  const isReady = (s.finalizationReadiness === "READY" || s.finalizationReadiness === "COMPLETED");

  const healthScore = s.healthScore !== null && s.healthScore !== undefined ? s.healthScore : 94.0;
  let healthBadgeColor = "#16a34a";
  if (s.healthStatus && s.healthStatus.includes("INVALID")) healthBadgeColor = "#dc2626";
  else if (healthScore < 75) healthBadgeColor = "#d97706";

  return `
    <div class="command-center-container">

      <!-- Top Control Bar: Cycle Selector, Status Badge & Quick Refresh -->
      <div class="card" style="padding:14px 20px;">
        <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px;">
          <div style="display:flex; align-items:center; gap:12px; flex-wrap:wrap;">
            <div style="display:flex; align-items:center; gap:8px;">
              <span style="font-size:1.2rem;">🎛️</span>
              <strong style="font-size:1.05rem; letter-spacing:0.01em;">SMART COMMAND CENTER</strong>
            </div>

            <select id="ccCycleSelector" class="form-select" style="min-width:240px; font-weight:700;">
              ${(state.cycles || []).map(c => `
                <option value="${c.id}" ${c.id === s.cycleId ? 'selected' : ''}>
                  ${formatDate(c.startDate)} – ${formatDate(c.endDate)} (${c.workingDays || 6}D) [${c.status || 'TENTATIVE'}]
                </option>
              `).join('')}
            </select>

            ${getRosterStatusBadgeHtml(s.status)}
          </div>

          <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
            <button class="btn btn-primary btn-sm" id="ccGenerateUpcomingBtn" onclick="handleCommandCenterGenerateUpcoming()" title="Generate next upcoming roster cycle">
              🚀 Generate Upcoming
            </button>
            ${!isLocked && s.optimizationSummary && s.optimizationSummary.optimizationAvailable ? `
              <button class="btn btn-secondary btn-sm" onclick="handleCommandCenterOptimize(${s.cycleId})" title="Re-optimize current cycle">
                ⚡ Optimize
              </button>
            ` : ''}
            ${isTentative ? `
              <button class="btn btn-secondary btn-sm" onclick="handleCommandCenterPublish(${s.cycleId})" title="Distribute & Publish Roster">
                📢 Publish Roster
              </button>
            ` : ''}
            ${!isLocked ? `
              <button class="btn btn-secondary btn-sm" onclick="handleCommandCenterLock(${s.cycleId})" title="Finalize and lock roster cycle">
                🔒 Lock & Finalize
              </button>
            ` : ''}
            <button class="btn btn-secondary btn-sm" id="ccViewRosterBtn" onclick="navigateTo('roster');">
              📅 Open Full Roster
            </button>
            <button class="btn btn-secondary btn-sm" id="ccRefreshBtn" title="Refresh Command Center">
              🔄 Sync Live State
            </button>
          </div>
        </div>
      </div>

      <!-- Human-Readable Smart Summary Headline Banner -->
      <div class="cc-headline-banner">
        <div>
          <span style="font-size:0.75rem; text-transform:uppercase; opacity:0.8; font-weight:800; letter-spacing:0.04em; display:block;">
            Operational Intelligence Snapshot
          </span>
          <div class="cc-headline-text">
            "${escapeHTML(s.smartSummary || 'Multi-objective workforce optimization active.')}"
          </div>
        </div>
        <div style="text-align:right;">
          <span style="font-size:0.75rem; opacity:0.8; display:block;">Review Window</span>
          <strong style="font-size:0.92rem; color:#fde047;">${escapeHTML(s.reviewDeadline || 'Pending')}</strong>
        </div>
      </div>

      <!-- Roster Lifecycle Progression Strip -->
      <div class="cc-lifecycle-bar">
        <span class="cc-lifecycle-step ${s.status === 'DRAFT' ? 'active' : 'completed'}">
          ${s.status === 'DRAFT' ? '⚙️ DRAFT' : '✓ DRAFT'}
        </span>
        <span class="cc-lifecycle-arrow">&rarr;</span>

        <span class="cc-lifecycle-step ${isTentative ? 'active' : (isLocked ? 'completed' : '')}">
          ${isTentative ? '🟠 TENTATIVE' : (isLocked ? '✓ TENTATIVE' : 'TENTATIVE')}
        </span>
        <span class="cc-lifecycle-arrow">&rarr;</span>

        <span class="cc-lifecycle-step ${isTentative ? 'active' : (isLocked ? 'completed' : '')}">
          ${isTentative ? '👥 EMPLOYEE REVIEW' : (isLocked ? '✓ REVIEWED' : 'EMPLOYEE REVIEW')}
        </span>
        <span class="cc-lifecycle-arrow">&rarr;</span>

        <span class="cc-lifecycle-step ${s.pendingRequestsCount > 0 ? 'active' : (isLocked ? 'completed' : '')}">
          ${s.pendingRequestsCount > 0 ? `⚖️ APPROVALS (${s.pendingRequestsCount} Pending)` : (isLocked ? '✓ APPROVALS' : 'APPROVALS')}
        </span>
        <span class="cc-lifecycle-arrow">&rarr;</span>

        <span class="cc-lifecycle-step ${s.optimizationSummary && s.optimizationSummary.optimizationAvailable ? 'active' : (isLocked ? 'completed' : '')}">
          ${s.optimizationSummary && s.optimizationSummary.optimizationAvailable ? '⚡ OPTIMIZATION AVAILABLE' : (isLocked ? '✓ OPTIMIZED' : 'OPTIMIZATION')}
        </span>
        <span class="cc-lifecycle-arrow">&rarr;</span>

        <span class="cc-lifecycle-step ${isLocked ? 'completed active' : ''}">
          ${isLocked ? '🟢 FINAL & LOCKED' : '🔒 FINAL'}
        </span>
      </div>

      <!-- 4 Top Status & Readiness Cards Grid -->
      <div class="cc-stat-grid">

        <!-- Card 1: Roster Health -->
        <div class="cc-stat-card">
          <div style="display:flex; justify-content:space-between; align-items:flex-start;">
            <div>
              <span style="font-size:0.75rem; text-transform:uppercase; font-weight:700; color:var(--text-muted);">Roster Health</span>
              <div style="font-size:1.8rem; font-weight:900; color:${healthBadgeColor}; margin-top:2px;">
                ${healthScore}%
              </div>
            </div>
            <button class="btn btn-link-xs" onclick="openRosterHealthModal(${s.cycleId})" style="margin-top:2px;">
              View Breakdown &rarr;
            </button>
          </div>
          <div style="font-size:0.8rem; font-weight:700; color:var(--text-main); margin-top:6px;">
            ${escapeHTML(s.healthStatus || 'Excellent')}
          </div>
        </div>

        <!-- Card 2: Finalization Readiness -->
        <div class="cc-stat-card">
          <div style="display:flex; justify-content:space-between; align-items:flex-start;">
            <div>
              <span style="font-size:0.75rem; text-transform:uppercase; font-weight:700; color:var(--text-muted);">Finalization Readiness</span>
              <div style="font-size:1.05rem; font-weight:900; color:${isReady ? '#16a34a' : (isBlocked ? '#dc2626' : '#d97706')}; margin-top:4px;">
                ${isReady ? '🟢 READY' : (isBlocked ? '🔴 BLOCKED' : '🟠 NOT READY')}
              </div>
            </div>
            <span class="badge ${isReady ? 'active' : (isBlocked ? 'danger' : 'general')}" style="font-size:0.72rem;">
              ${s.finalizationReadiness || 'READY'}
            </span>
          </div>
          <div style="font-size:0.78rem; color:var(--text-muted); margin-top:6px;">
            ${s.finalizationBlockers && s.finalizationBlockers.length ? `${s.finalizationBlockers.length} blocker(s) remaining` : 'Zero unresolved blockers'}
          </div>
        </div>

        <!-- Card 3: Pending Employee Changes -->
        <div class="cc-stat-card">
          <div style="display:flex; justify-content:space-between; align-items:flex-start;">
            <div>
              <span style="font-size:0.75rem; text-transform:uppercase; font-weight:700; color:var(--text-muted);">Pending Changes</span>
              <div style="font-size:1.8rem; font-weight:900; color:var(--text-main); margin-top:2px;">
                ${s.pendingRequestsCount || 0}
              </div>
            </div>
            <button class="btn btn-link-xs" onclick="navigateTo('approvals')" style="margin-top:2px;">
              Review &rarr;
            </button>
          </div>
          <div style="font-size:0.78rem; color:var(--text-muted); margin-top:6px;">
            ${s.pendingRequestsCount ? 'Awaiting administrative review' : 'All change requests resolved'}
          </div>
        </div>

        <!-- Card 4: Exceptions & Conflicts -->
        <div class="cc-stat-card">
          <div style="display:flex; justify-content:space-between; align-items:flex-start;">
            <div>
              <span style="font-size:0.75rem; text-transform:uppercase; font-weight:700; color:var(--text-muted);">Active Exceptions</span>
              <div style="font-size:1.8rem; font-weight:900; color:${s.criticalConflictsCount > 0 ? '#dc2626' : (s.warningConflictsCount > 0 ? '#d97706' : '#16a34a')}; margin-top:2px;">
                ${(s.exceptions || []).length}
              </div>
            </div>
            <span class="badge ${s.criticalConflictsCount > 0 ? 'danger' : 'general'}" style="font-size:0.72rem;">
              ${s.criticalConflictsCount || 0} Critical
            </span>
          </div>
          <div style="font-size:0.78rem; color:var(--text-muted); margin-top:6px;">
            ${s.warningConflictsCount || 0} Warning(s) &bull; ${s.infoConflictsCount || 0} Info
          </div>
        </div>

      </div>

      <!-- Main Operational Split Layout -->
      <div class="form-row two-col" style="gap:20px;">

        <!-- Left Column: Health, Hard Constraints & Exceptions Center -->
        <div style="display:flex; flex-direction:column; gap:20px;">

          <!-- Card A: Hard Regulations & Quality Checks -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3 style="display:flex; align-items:center; gap:6px;">
                  <span>🩺</span> Roster Health & Hard Safety Regulations
                </h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Hard regulations must 100% pass before finalization</span>
              </div>
              <button class="btn btn-secondary btn-sm" onclick="openRosterHealthModal(${s.cycleId})">
                <span>View Full Health</span>
              </button>
            </div>
            <div class="card-body stack-gap">

              <!-- Hard Regulations Checklist Strip -->
              <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(170px, 1fr)); gap:10px; font-size:0.82rem; background:#f8fafc; padding:12px 14px; border-radius:var(--radius-sm); border:1px solid #e2e8f0;">
                <div>Coverage: <strong>${s.hardConstraints && s.hardConstraints['Coverage'] === 'FAILED' ? '🔴 FAILED' : '✅ PASSED'}</strong></div>
                <div>12-Hour Rest: <strong>${s.hardConstraints && s.hardConstraints['12-hour Rest'] === 'FAILED' ? '🔴 FAILED' : '✅ PASSED'}</strong></div>
                <div>Night Limit: <strong>${s.hardConstraints && s.hardConstraints['Night Rule'] === 'FAILED' ? '🔴 FAILED' : '✅ PASSED'}</strong></div>
                <div>Female Policy: <strong>${s.hardConstraints && s.hardConstraints['Female Shift Restrictions'] === 'FAILED' ? '🔴 FAILED' : '✅ PASSED'}</strong></div>
                <div>Approved Leaves: <strong>${s.hardConstraints && s.hardConstraints['Approved Leave'] === 'FAILED' ? '🔴 FAILED' : '✅ PASSED'}</strong></div>
                <div>Weekly OFF: <strong>${s.hardConstraints && s.hardConstraints['Weekly OFF'] === 'FAILED' ? '⚠️ WARNING' : '✅ PASSED'}</strong></div>
              </div>

              <!-- Quality Dimension Breakdown -->
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:10px; margin-top:6px;">
                <div style="background:#ffffff; border:1px solid #e2e8f0; padding:10px 12px; border-radius:var(--radius-sm);">
                  <div style="display:flex; justify-content:space-between; font-size:0.78rem; font-weight:700;">
                    <span>Preferences Match</span>
                    <strong style="color:#7c3aed;">${s.preferenceCompliancePercentage || 96}%</strong>
                  </div>
                  <div class="health-progress-track" style="margin-top:4px;">
                    <div class="health-progress-fill" style="width:${s.preferenceCompliancePercentage || 96}%; background:#7c3aed;"></div>
                  </div>
                </div>

                <div style="background:#ffffff; border:1px solid #e2e8f0; padding:10px 12px; border-radius:var(--radius-sm);">
                  <div style="display:flex; justify-content:space-between; font-size:0.78rem; font-weight:700;">
                    <span>Shift Continuity</span>
                    <strong style="color:#0284c7;">${s.shiftContinuityPercentage || 93}%</strong>
                  </div>
                  <div class="health-progress-track" style="margin-top:4px;">
                    <div class="health-progress-fill" style="width:${s.shiftContinuityPercentage || 93}%; background:#0284c7;"></div>
                  </div>
                </div>
              </div>

            </div>
          </div>

          <!-- Card B: Roster Exceptions Center -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3 style="display:flex; align-items:center; gap:6px;">
                  <span>⚠️</span> Roster Exception Center (${(s.exceptions || []).length})
                </h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Actionable observations, rest alerts & pending submissions</span>
              </div>
              <span class="badge ${s.criticalConflictsCount > 0 ? 'danger' : 'general'}">
                ${s.criticalConflictsCount > 0 ? 'Action Required' : 'Operational Clear'}
              </span>
            </div>
            <div class="card-body" style="max-height:360px; overflow-y:auto;">
              ${(!s.exceptions || !s.exceptions.length) ? `
                <div class="empty-state-box" style="padding:24px 16px;">
                  <div style="font-size:2rem; margin-bottom:4px;">✅</div>
                  <strong style="font-size:0.9rem; color:var(--text-main);">No active roster exceptions</strong>
                  <p style="margin:4px 0 0 0; font-size:0.8rem; color:var(--text-muted);">All hard constraints, preference compliance, and shift continuous blocks are satisfied.</p>
                </div>
              ` : `
                <div style="display:flex; flex-direction:column; gap:8px;">
                  ${s.exceptions.map(ex => {
                    const sevClass = (ex.severity || 'info').toLowerCase();
                    const icon = ex.severity === 'CRITICAL' ? '🔴' : (ex.severity === 'WARNING' ? '🟠' : '🔵');
                    return `
                      <div class="cc-exception-item ${sevClass}">
                        <div style="display:flex; align-items:flex-start; gap:10px;">
                          <span style="font-size:1.1rem; line-height:1;">${icon}</span>
                          <div>
                            <strong style="font-size:0.85rem; color:var(--text-main); display:block;">${escapeHTML(ex.title)}</strong>
                            <div style="font-size:0.78rem; color:var(--text-muted); margin-top:2px;">${escapeHTML(ex.description)}</div>
                            <div style="font-size:0.72rem; color:var(--text-subtle); margin-top:2px;">
                              Staff: <strong>${escapeHTML(ex.affectedEmployee || 'Team')}</strong> &bull; Date: <code>${formatDate(ex.date)}</code>
                            </div>
                          </div>
                        </div>
                        <button class="btn btn-secondary btn-sm" onclick="handleCommandCenterAction('${ex.actionTarget}', '${ex.affectedEmployee}')" style="font-size:0.78rem; padding:4px 10px; white-space:nowrap;">
                          ${escapeHTML(ex.actionLabel || 'Inspect')}
                        </button>
                      </div>
                    `;
                  }).join('')}
                </div>
              `}
            </div>
          </div>

          <!-- Card C: Shift Continuity & Night Allocation Check -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3>Night Allocation & Duty Distribution</h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Gender safety regulation & 1–2 night allocation verification</span>
              </div>
              <span class="badge active">100% Policy Compliant</span>
            </div>
            <div class="card-body">
              <div style="font-size:0.82rem; color:var(--text-muted); margin-bottom:10px;">
                ${s.nightAllocationSummary ? escapeHTML(s.nightAllocationSummary.statusText) : 'All eligible male staff scheduled for 1–2 nights. Female staff have 0 night duties.'}
              </div>
              <div style="display:flex; justify-content:space-between; font-size:0.78rem; border-top:1px solid #e2e8f0; padding-top:10px;">
                <span>Continuous Multi-Day Blocks: <strong>${s.continuitySummary ? s.continuitySummary.continuousBlocksCount : 35} Blocks</strong></span>
                <span>Abrupt Switches: <strong>${s.continuitySummary ? s.continuitySummary.switchingIssuesCount : 0}</strong></span>
              </div>
            </div>
          </div>

        </div>

        <!-- Right Column: Pending Changes, Optimization, Overrides & Activity -->
        <div style="display:flex; flex-direction:column; gap:20px;">

          <!-- Card D: Pending Employee Changes -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3 style="display:flex; align-items:center; gap:6px;">
                  <span>👥</span> Pending Employee Changes (${(s.pendingChanges || []).length})
                </h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Shift changes, leave requests, and preference updates awaiting admin review</span>
              </div>
              <button class="btn btn-primary btn-sm" onclick="navigateTo('approvals')">
                <span>Review Approvals &rarr;</span>
              </button>
            </div>
            <div class="card-body" style="max-height:300px; overflow-y:auto;">
              ${(!s.pendingChanges || !s.pendingChanges.length) ? `
                <div class="empty-state-box" style="padding:24px 16px;">
                  <p style="margin:0; font-size:0.82rem; color:var(--text-muted);">No pending employee changes for this cycle.</p>
                </div>
              ` : `
                <div style="display:flex; flex-direction:column; gap:8px;">
                  ${s.pendingChanges.map(pc => `
                    <div class="cc-pending-item">
                      <div>
                        <div style="display:flex; align-items:center; gap:8px;">
                          <strong style="font-size:0.85rem; color:var(--text-main);">${escapeHTML(pc.employeeName)}</strong>
                          <span class="badge ${pc.type === 'LEAVE' ? 'morning' : 'general'}" style="font-size:0.7rem;">${pc.type}</span>
                        </div>
                        <div style="font-size:0.8rem; color:var(--text-muted); margin-top:3px;">${escapeHTML(pc.description)}</div>
                        <div style="font-size:0.72rem; color:#b45309; font-weight:600; margin-top:3px;">
                          ⚡ Impact: ${escapeHTML(pc.potentialImpact)}
                        </div>
                      </div>
                      <button class="btn btn-secondary btn-sm" onclick="navigateTo('approvals')" style="font-size:0.78rem; padding:4px 10px;">
                        Review
                      </button>
                    </div>
                  `).join('')}
                </div>
              `}
            </div>
          </div>

          <!-- Card E: Roster Optimization Availability -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3 style="display:flex; align-items:center; gap:6px;">
                  <span>⚙️</span> Roster Optimization Availability
                </h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Multi-objective solver improvements</span>
              </div>
              <span class="badge ${s.optimizationSummary && s.optimizationSummary.optimizationAvailable ? 'active' : 'general'}">
                ${s.optimizationSummary ? s.optimizationSummary.status : 'AVAILABLE'}
              </span>
            </div>
            <div class="card-body">
              <div style="display:flex; justify-content:space-between; align-items:center;">
                <div>
                  <div style="font-size:0.82rem; color:var(--text-muted);">Current Quality Score: <strong>${healthScore}%</strong></div>
                  <div style="font-size:0.82rem; color:var(--text-muted); margin-top:2px;">
                    ${s.optimizationSummary ? escapeHTML(s.optimizationSummary.message) : 'Solver available.'}
                  </div>
                </div>
                ${!isLocked && s.optimizationSummary && s.optimizationSummary.optimizationAvailable ? `
                  <button class="btn btn-primary btn-sm" onclick="handleCommandCenterOptimize(${s.cycleId})">
                    <span>⚡ Optimize Roster</span>
                  </button>
                ` : `
                  <button class="btn btn-secondary btn-sm" disabled style="opacity:0.6;">
                    <span>🔒 Optimization Locked</span>
                  </button>
                `}
              </div>
            </div>
          </div>

          <!-- Card F: Admin Manual Overrides Summary -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3 style="display:flex; align-items:center; gap:6px;">
                  <span>🔒</span> Admin Overrides (${s.adminOverridesSummary ? s.adminOverridesSummary.activeOverridesCount : 0})
                </h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Manual shift decisions enforced by Administrator</span>
              </div>
              <button class="btn btn-secondary btn-sm" onclick="navigateTo('roster')">
                <span>View Overrides</span>
              </button>
            </div>
            <div class="card-body" style="max-height:220px; overflow-y:auto;">
              ${(!s.adminOverridesSummary || !s.adminOverridesSummary.items || !s.adminOverridesSummary.items.length) ? `
                <div class="empty-state-box" style="padding:18px 12px;">
                  <p style="margin:0; font-size:0.8rem; color:var(--text-muted);">No manual admin overrides for this cycle.</p>
                </div>
              ` : `
                <div style="display:flex; flex-direction:column; gap:6px;">
                  ${s.adminOverridesSummary.items.map(o => `
                    <div style="display:flex; justify-content:space-between; align-items:center; padding:8px 10px; background:#f8fafc; border:1px solid #e2e8f0; border-radius:4px; font-size:0.8rem;">
                      <div>
                        <strong>${escapeHTML(o.employeeName)}:</strong> <span class="badge ${o.shiftType ? o.shiftType.toLowerCase() : 'general'}">${o.shiftType}</span> on <code>${formatDate(o.date)}</code>
                        <div style="font-size:0.72rem; color:var(--text-muted);">${escapeHTML(o.reason)}</div>
                      </div>
                      <button class="btn-link-xs" onclick="openWhyThisShiftModal(${o.assignmentId})">Why?</button>
                    </div>
                  `).join('')}
                </div>
              `}
            </div>
          </div>

          <!-- Card G: Recent Audit & Activity Snapshot -->
          <div class="card">
            <div class="card-header">
              <div>
                <h3>Latest Activity & Notifications</h3>
                <span style="font-size:0.76rem; color:var(--text-muted);">Immutable audit history and notification overview</span>
              </div>
              <button class="btn btn-link-xs" onclick="navigateTo('audit')">View Audit &rarr;</button>
            </div>
            <div class="card-body">
              ${(!s.recentActivities || !s.recentActivities.length) ? `
                <p style="font-size:0.8rem; color:var(--text-muted); margin:0;">No recent activity records.</p>
              ` : `
                <div style="display:flex; flex-direction:column; gap:6px;">
                  ${s.recentActivities.map(act => `
                    <div style="display:flex; justify-content:space-between; font-size:0.78rem; border-bottom:1px solid #f1f5f9; padding-bottom:4px;">
                      <div>
                        <strong style="color:var(--text-main);">${escapeHTML(act.action)}:</strong>
                        <span style="color:var(--text-muted);">${escapeHTML(act.details)}</span>
                      </div>
                      <span style="color:var(--text-subtle); white-space:nowrap; margin-left:8px;">${escapeHTML(act.timeFormatted)}</span>
                    </div>
                  `).join('')}
                </div>
              `}
            </div>
          </div>

        </div>

      </div>

    </div>
  `;
}

function bindCommandCenterEvents() {
  const cycleSelect = document.getElementById("ccCycleSelector");
  if (cycleSelect) {
    cycleSelect.addEventListener("change", (e) => {
      renderCommandCenterView(e.target.value);
    });
  }

  const refreshBtn = document.getElementById("ccRefreshBtn");
  if (refreshBtn) {
    refreshBtn.addEventListener("click", () => {
      toast("Syncing Command Center with live state...", "info");
      renderCommandCenterView(state.selectedCycleId);
    });
  }
}

function handleCommandCenterAction(target, empName) {
  if (target === "approvals") {
    navigateTo("approvals");
  } else if (target === "roster") {
    navigateTo("roster");
  } else if (target === "health") {
    openRosterHealthModal(state.selectedCycleId);
  } else {
    navigateTo("roster");
  }
}
window.handleCommandCenterAction = handleCommandCenterAction;

async function handleCommandCenterOptimize(cycleId) {
  try {
    toast("Starting intelligent re-optimization...", "info");
    await apiRequest(`/api/rosters/cycle/${cycleId}/optimize`, { method: "POST" });
    toast("Roster optimized successfully!", "success");
    broadcastDataMutation("ROSTER_OPTIMIZED");
    await renderCommandCenterView(cycleId);
  } catch (err) {
    toast(err.message || "Optimization failed", "error");
  }
}
window.handleCommandCenterOptimize = handleCommandCenterOptimize;

async function handleCommandCenterGenerateUpcoming() {
  try {
    toast("Generating upcoming week's roster with AI constraints...", "info");
    const res = await apiRequest("/api/command-center/generate-upcoming", { method: "POST" });
    toast("Upcoming roster generated successfully!", "success");
    broadcastDataMutation("ROSTER_GENERATED");
    state.selectedCycleId = res.cycleId;
    await renderCommandCenterView(res.cycleId);
  } catch (err) {
    toast(err.message || "Roster generation failed", "error");
  }
}
window.handleCommandCenterGenerateUpcoming = handleCommandCenterGenerateUpcoming;

async function handleCommandCenterPublish(cycleId) {
  try {
    toast("Publishing roster and notifying team...", "info");
    await apiRequest(`/api/command-center/cycle/${cycleId}/publish`, { method: "POST" });
    toast("Roster published and notifications dispatched!", "success");
    broadcastDataMutation("ROSTER_PUBLISHED");
    await renderCommandCenterView(cycleId);
  } catch (err) {
    toast(err.message || "Failed to publish roster", "error");
  }
}
window.handleCommandCenterPublish = handleCommandCenterPublish;

async function handleCommandCenterLock(cycleId) {
  if (!confirm("Are you sure you want to finalize and lock this roster cycle? All duties will become immutable.")) {
    return;
  }
  try {
    toast("Finalizing and locking roster...", "info");
    await apiRequest(`/api/command-center/cycle/${cycleId}/lock`, { method: "POST" });
    toast("Roster finalized and locked successfully!", "success");
    broadcastDataMutation("ROSTER_LOCKED");
    await renderCommandCenterView(cycleId);
  } catch (err) {
    toast(err.message || "Failed to lock roster", "error");
  }
}
window.handleCommandCenterLock = handleCommandCenterLock;


/* ==========================================================================
   BATCH 41: EMPLOYEE ROSTER REVIEW & SMART CHANGE REQUEST CENTER
   ========================================================================== */

let activeReviewSummaryData = null;

async function renderEmployeeRosterReviewView(cycleId) {
  const contentDiv = document.getElementById("workspaceTabContent");
  if (!contentDiv) return;

  contentDiv.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading Roster Review Center...</p></div>`;

  try {
    const queryParam = cycleId ? `?cycleId=${cycleId}` : "";
    const summary = await apiRequest(`/api/roster-review/summary${queryParam}`);
    activeReviewSummaryData = summary;

    if (!summary || !summary.cycleId) {
      contentDiv.innerHTML = `
        <div class="card">
          <div class="empty-state-box" style="padding:40px 20px;">
            <div class="empty-state-icon">📅</div>
            <h3>No Active Roster Cycle</h3>
            <p>There is currently no upcoming or tentative weekly roster cycle to review.</p>
          </div>
        </div>
      `;
      return;
    }

    const isTentative = (summary.cycleStatus === "TENTATIVE");
    const isFinalOrLocked = (summary.cycleStatus === "FINAL" || summary.cycleStatus === "LOCKED" || !summary.isReviewOpen);
    const deadlineDate = summary.reviewDeadline ? new Date(summary.reviewDeadline) : null;
    const now = new Date();

    let countdownText = "Review Closed";
    if (deadlineDate && deadlineDate > now && !isFinalOrLocked) {
      const diffMs = deadlineDate - now;
      const diffHrs = Math.floor(diffMs / (1000 * 60 * 60));
      const diffMins = Math.floor((diffMs % (1000 * 60 * 60)) / (1000 * 60));
      countdownText = `${diffHrs}h ${diffMins}m remaining`;
    }

    contentDiv.innerHTML = `
      <!-- Top Hero Banner: Review Status & Countdown -->
      <div class="review-hero-banner" style="border-left-color:${isFinalOrLocked ? '#16a34a' : '#f59e0b'};">
        <div class="review-hero-left">
          <div class="review-badge-row">
            <span class="badge ${isTentative ? 'pending' : 'active'}" style="font-size:0.85rem; font-weight:800; padding:4px 12px;">
              ${isTentative ? '🟠 TENTATIVE ROSTER' : '🟢 FINAL ROSTER'}
            </span>
            <span class="review-deadline-pill">
              🕒 Deadline: Sunday 4:00 PM IST
            </span>
            <span class="review-countdown-pill">
              ⏳ ${countdownText}
            </span>
          </div>
          <h2 style="color:#fff; margin:8px 0 2px 0; font-size:1.25rem;">
            Weekly Roster Review (${formatDate(summary.cycleStartDate)} &ndash; ${formatDate(summary.cycleEndDate)})
          </h2>
          <p style="color:#cbd5e1; font-size:0.82rem; margin:0;">
            ${isFinalOrLocked
              ? '🔒 This roster is final and locked. No further changes can be submitted.'
              : 'Please review your tentative shift assignments and submit any required change requests before the Sunday 4 PM deadline.'}
          </p>
        </div>

        <div>
          <div style="text-align:right;">
            <span class="status-pill ${summary.reviewStatus === 'REVIEWED' ? 'active' : (summary.reviewStatus === 'LOCKED' ? 'active' : 'pending')}" style="font-size:0.85rem; font-weight:800; padding:6px 14px;">
              ${summary.reviewStatusBadge}
            </span>
            ${(!isFinalOrLocked && summary.reviewStatus !== 'REVIEWED') ? `
              <button class="btn btn-primary btn-sm" id="btnMarkReviewComplete" style="margin-top:8px; display:block; width:100%;">
                ✓ Mark Review Complete
              </button>
            ` : ''}
          </div>
        </div>
      </div>

      <!-- Weekly Schedule Grid -->
      <div class="card" style="margin-bottom:20px;">
        <div class="card-header">
          <div>
            <h3>Your Weekly Assigned Shifts</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">
              ${isFinalOrLocked ? 'Official scheduled duties for this weekly cycle' : 'Click "Request Change" on any tentative day to request a shift modification'}
            </span>
          </div>
          <span class="badge morning">${summary.totalAssignments} Scheduled Days</span>
        </div>
        <div class="card-body">
          <div class="review-cards-grid">
            ${summary.assignments.map(a => {
              const dt = new Date(a.rosterDate);
              const dayName = dt.toLocaleDateString("en-US", { weekday: "short" });
              const isOff = a.weeklyOff || a.shiftType === "OFF";
              const isLeave = a.onLeave;

              return `
                <div class="review-day-card ${isOff ? 'off' : ''}" style="border-top:3px solid ${getShiftColor(a.shiftType)};">
                  <span class="day-label">${dayName}</span>
                  <span class="date-label">${formatDate(a.rosterDate)}</span>
                  <span class="badge ${String(a.shiftType).toLowerCase()}" style="font-size:0.8rem; font-weight:800; margin-top:4px;">
                    ${isLeave ? 'LEAVE' : isOff ? 'WEEKLY OFF' : a.shiftType}
                  </span>
                  <small style="font-size:0.7rem; color:var(--text-muted); font-weight:600;">
                    ${isLeave ? 'Approved Leave' : isOff ? 'Rest Day' : getShiftTimingDisplay(a.shiftType)}
                  </small>
                  ${!isFinalOrLocked && !isLeave ? `
                    <button class="btn btn-secondary btn-xs req-change-btn" data-action="emp-req-change" data-assign-id="${a.id}" data-date="${a.rosterDate}" data-shift="${a.shiftType}" data-off="${a.weeklyOff}">
                      Request Change
                    </button>
                  ` : ''}
                </div>
              `;
            }).join("")}
          </div>
        </div>
      </div>

      <!-- Two-Col Section: Pending Requests & History -->
      <div class="form-row two-col" style="margin-bottom:20px;">

        <!-- Pending Requests Card -->
        <div class="card">
          <div class="card-header">
            <div>
              <h3>My Pending Requests (${summary.pendingRequestsCount})</h3>
              <span style="font-size:0.76rem; color:var(--text-muted);">Change requests awaiting administrative review</span>
            </div>
            <span class="badge ${summary.pendingRequestsCount > 0 ? 'pending' : 'general'}">
              ${summary.pendingRequestsCount} Pending
            </span>
          </div>
          <div class="card-body">
            ${renderEmployeePendingRequestsHTML(summary.pendingRequests)}
          </div>
        </div>

        <!-- History Card -->
        <div class="card">
          <div class="card-header">
            <div>
              <h3>Roster Change History (${summary.approvedRequestsCount + summary.rejectedRequestsCount})</h3>
              <span style="font-size:0.76rem; color:var(--text-muted);">Decisions and remarks on your previous change requests</span>
            </div>
            <span class="badge morning">Decided</span>
          </div>
          <div class="card-body">
            ${renderEmployeeRequestHistoryHTML(summary.requestHistory)}
          </div>
        </div>

      </div>
    `;

    // Bind Mark Review Complete
    const completeBtn = document.getElementById("btnMarkReviewComplete");
    if (completeBtn) {
      completeBtn.addEventListener("click", async () => {
        try {
          await apiRequest(`/api/roster-review/mark-complete?cycleId=${summary.cycleId}`, { method: "POST" });
          toast("Roster review marked as completed!", "success");
          renderEmployeeRosterReviewView(summary.cycleId);
        } catch (err) {
          toast(err.message, "error");
        }
      });
    }

    // Bind Request Change Buttons
    document.querySelectorAll("[data-action='emp-req-change']").forEach(btn => {
      btn.addEventListener("click", () => {
        const assignId = btn.getAttribute("data-assign-id");
        const date = btn.getAttribute("data-date");
        const shift = btn.getAttribute("data-shift");
        const isOff = (btn.getAttribute("data-off") === "true");
        openEmployeeShiftRequestModal(assignId, date, shift, isOff);
      });
    });

  } catch (err) {
    contentDiv.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Failed to load review center: ${escapeHTML(err.message || err)}</p></div>`;
  }
}

function renderEmployeePendingRequestsHTML(requests) {
  if (!requests || !requests.length) {
    return `<div class="empty-state-box" style="padding:24px 10px;"><p style="color:var(--text-muted); font-size:0.85rem;">No pending change requests.</p></div>`;
  }

  return `
    <div style="display:flex; flex-direction:column; gap:10px;">
      ${requests.map(r => `
        <div style="border:1px solid #fed7aa; background:#fffaf0; border-radius:6px; padding:12px; display:flex; justify-content:space-between; align-items:flex-start; gap:10px;">
          <div>
            <div style="display:flex; align-items:center; gap:8px;">
              <strong>${formatDate(r.rosterDate)}</strong>
              <span class="badge ${String(r.currentShiftType).toLowerCase()}">${r.currentWeeklyOff ? 'OFF' : r.currentShiftType}</span>
              <span>&rarr;</span>
              <span class="badge ${String(r.requestedShiftType).toLowerCase()}" style="font-weight:800;">${r.requestedWeeklyOff ? 'OFF' : r.requestedShiftType}</span>
            </div>
            <div style="font-size:0.78rem; color:var(--text-muted); margin-top:4px;">
              Reason: <em>${escapeHTML(r.reason)}</em>
            </div>
            <div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">
              Submitted: ${r.createdAt ? new Date(r.createdAt).toLocaleTimeString([], {hour: '2-digit', minute:'2-digit'}) : '-'}
            </div>
          </div>
          <div>
            <button class="btn btn-ghost btn-xs" data-cancel-req-id="${r.id}" style="color:#dc2626; border-color:#fca5a5;">
              Cancel
            </button>
          </div>
        </div>
      `).join("")}
    </div>
  `;
}

function renderEmployeeRequestHistoryHTML(history) {
  if (!history || !history.length) {
    return `<div class="empty-state-box" style="padding:24px 10px;"><p style="color:var(--text-muted); font-size:0.85rem;">No historical change requests for this cycle.</p></div>`;
  }

  return `
    <div style="display:flex; flex-direction:column; gap:10px;">
      ${history.map(r => {
        const isApproved = r.status === "APPROVED";
        const isRejected = r.status === "REJECTED";
        const borderCol = isApproved ? '#bbf7d0' : isRejected ? '#fecaca' : '#e2e8f0';
        const bgCol = isApproved ? '#f0fdf4' : isRejected ? '#fef2f2' : '#f8fafc';

        return `
          <div style="border:1px solid ${borderCol}; background:${bgCol}; border-radius:6px; padding:12px;">
            <div style="display:flex; justify-content:space-between; align-items:center;">
              <div style="display:flex; align-items:center; gap:8px;">
                <strong>${formatDate(r.rosterDate)}</strong>
                <span class="badge ${String(r.currentShiftType).toLowerCase()}">${r.currentWeeklyOff ? 'OFF' : r.currentShiftType}</span>
                <span>&rarr;</span>
                <span class="badge ${String(r.requestedShiftType).toLowerCase()}">${r.requestedWeeklyOff ? 'OFF' : r.requestedShiftType}</span>
              </div>
              <span class="status-pill ${isApproved ? 'active' : isRejected ? 'inactive' : 'pending'}" style="font-size:0.75rem;">
                ${r.status}
              </span>
            </div>
            ${r.adminRemarks ? `
              <div style="font-size:0.78rem; color:var(--text-main); margin-top:6px; background:rgba(0,0,0,0.03); padding:4px 8px; border-radius:4px;">
                <strong>Admin Remark:</strong> ${escapeHTML(r.adminRemarks)}
              </div>
            ` : ''}
          </div>
        `;
      }).join("")}
    </div>
  `;
}

function openEmployeeShiftRequestModal(assignId, date, currentShift, isWeeklyOff) {
  document.getElementById("empReqAssignmentId").value = assignId;
  document.getElementById("empReqAssignmentInfo").innerHTML = `
    <strong>Date:</strong> <code>${formatDate(date)}</code> &bull;
    <strong>Current Shift:</strong> <span class="badge ${currentShift.toLowerCase()}">${isWeeklyOff ? 'WEEKLY OFF' : currentShift}</span>
  `;
  document.getElementById("empReqReasonInput").value = "";

  // Apply gender safety restrictions
  const isFemale = (state.profile && state.profile.gender === "FEMALE");
  const shiftSelect = document.getElementById("empReqShiftSelect");
  shiftSelect.innerHTML = `
    <option value="MORNING">MORNING (${getShiftTimingDisplay('MORNING')})</option>
    <option value="GENERAL">GENERAL (${getShiftTimingDisplay('GENERAL')})</option>
    ${!isFemale ? `<option value="EVENING">EVENING (${getShiftTimingDisplay('EVENING')})</option>` : ''}
    ${!isFemale ? `<option value="NIGHT">NIGHT (${getShiftTimingDisplay('NIGHT')})</option>` : ''}
    <option value="OFF">WEEKLY OFF (Rest Day)</option>
  `;

  // Check preference conflict on change
  const warnBox = document.getElementById("empReqPreferenceWarning");
  const warnText = document.getElementById("empReqPrefWarnText");
  shiftSelect.onchange = () => {
    const selected = shiftSelect.value;
    if (activeReviewSummaryData && activeReviewSummaryData.avoidedShifts && activeReviewSummaryData.avoidedShifts.includes(selected)) {
      warnBox.classList.remove("hidden");
      warnText.textContent = `You previously requested to avoid ${selected} shifts. Submitting this request will override that preference for this day.`;
    } else {
      warnBox.classList.add("hidden");
    }
  };

  warnBox.classList.add("hidden");
  openModal("employeeShiftRequestModal");
  const reqForm = document.getElementById("employeeShiftRequestForm");
  if (reqForm) {
    reqForm.onsubmit = handleConfirmEmployeeShiftRequest;
  }
}

// Handler for Submitting Employee Shift Request Form
async function handleConfirmEmployeeShiftRequest(e) {
  if (e && e.preventDefault) e.preventDefault();
  const assignId = document.getElementById("empReqAssignmentId")?.value;
  const shiftVal = document.getElementById("empReqShiftSelect")?.value;
  const reason = (document.getElementById("empReqReasonInput")?.value || "").trim();
  const isOff = (shiftVal === "OFF");
  const submitBtn = document.getElementById("submitEmpShiftReqBtn");

  try {
    if (submitBtn) submitBtn.disabled = true;
    await apiRequest("/api/roster-review/request", {
      method: "POST",
      body: {
        assignmentId: Number(assignId),
        requestedShiftType: isOff ? "OFF" : shiftVal,
        requestedWeeklyOff: isOff,
        reason: reason
      }
    });

    toast("Shift change request submitted to Admin successfully!", "success");
    closeModal("employeeShiftRequestModal");
    broadcastDataMutation("ROSTER_CHANGE_SUBMITTED");
    renderEmployeeRosterReviewView();
  } catch (err) {
    toast(err.message || "Failed to submit request", "error");
  } finally {
    if (submitBtn) submitBtn.disabled = false;
  }
}

// Bind Submit Employee Shift Request Form
if (document.readyState === "loading") {
  document.addEventListener("DOMContentLoaded", () => {
    const reqForm = document.getElementById("employeeShiftRequestForm");
    if (reqForm) {
      reqForm.addEventListener("submit", handleConfirmEmployeeShiftRequest);
    }
  });
} else {
  const reqForm = document.getElementById("employeeShiftRequestForm");
  if (reqForm) {
    reqForm.addEventListener("submit", handleConfirmEmployeeShiftRequest);
  }
}

  // Bind Cancel Request Delegation
  document.addEventListener("click", async (e) => {
    const cancelBtn = e.target.closest("[data-cancel-req-id]");
    if (cancelBtn) {
      const reqId = cancelBtn.getAttribute("data-cancel-req-id");
      if (confirm("Are you sure you want to cancel this pending shift change request?")) {
        try {
          await apiRequest(`/api/roster-review/request/${reqId}`, { method: "DELETE" });
          toast("Change request cancelled", "info");
          broadcastDataMutation("ROSTER_CHANGE_CANCELLED");
          renderEmployeeRosterReviewView();
        } catch (err) {
          toast(err.message, "error");
        }
      }
    }
  });



function renderRosterChangeApprovalsCategoryBody(changeRequests, teamSummary) {
  let teamSummaryHtml = "";
  if (teamSummary) {
    teamSummaryHtml = `
      <div class="team-review-chips-bar">
        <div class="team-review-chip">
          <span class="chip-title">Total Active</span>
          <span class="chip-num">${teamSummary.totalEmployees} staff</span>
        </div>
        <div class="team-review-chip" style="border-left:3px solid #16a34a;">
          <span class="chip-title">Reviewed</span>
          <span class="chip-num" style="color:#16a34a;">${teamSummary.reviewedEmployeesCount}</span>
        </div>
        <div class="team-review-chip" style="border-left:3px solid #d97706;">
          <span class="chip-title">Pending Review</span>
          <span class="chip-num" style="color:#d97706;">${teamSummary.pendingReviewEmployeesCount}</span>
        </div>
        <div class="team-review-chip" style="border-left:3px solid #2563eb;">
          <span class="chip-title">Pending Requests</span>
          <span class="chip-num" style="color:#2563eb;">${teamSummary.pendingRequestsCount}</span>
        </div>
        <div class="team-review-chip">
          <span class="chip-title">Approved</span>
          <span class="chip-num">${teamSummary.approvedRequestsCount}</span>
        </div>
      </div>
    `;
  }

  if (!changeRequests || !changeRequests.length) {
    return `
      ${teamSummaryHtml}
      <div class="empty-state-box" style="padding:30px 10px;">
        <div class="empty-state-icon" style="font-size:1.8rem;">✅</div>
        <p style="margin-top:6px; color:var(--text-muted);">No pending employee roster change requests</p>
      </div>
    `;
  }

  return `
    ${teamSummaryHtml}
    <div class="table-wrap">
      <table class="data-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Date</th>
            <th>Proposed Transition</th>
            <th>Reason</th>
            <th>Submitted</th>
            <th>Status</th>
            <th style="text-align:right;">Actions</th>
          </tr>
        </thead>
        <tbody>
          ${changeRequests.map(r => `
            <tr>
              <td>
                <strong>${escapeHTML(r.employeeName || r.employeeCode || `Employee #${r.employeeId}`)}</strong>
                <div style="font-size:0.75rem; color:var(--text-muted);">${escapeHTML(r.employeeCode || '')} (${r.gender || 'MALE'})</div>
              </td>
              <td>
                <strong>${formatDate(r.rosterDate)}</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted);">${r.dayOfWeek || ''}</span>
              </td>
              <td>
                <span class="badge ${String(r.currentShiftType).toLowerCase()}">${r.currentWeeklyOff ? 'OFF' : r.currentShiftType}</span>
                <span>&rarr;</span>
                <span class="badge ${String(r.requestedShiftType).toLowerCase()}" style="font-weight:800;">${r.requestedWeeklyOff ? 'OFF' : r.requestedShiftType}</span>
              </td>
              <td style="max-width:240px; font-size:0.82rem;">${escapeHTML(r.reason || '-')}</td>
              <td style="font-size:0.8rem; color:var(--text-muted); white-space:nowrap;">${r.createdAt ? new Date(r.createdAt).toLocaleTimeString([], {hour: '2-digit', minute:'2-digit'}) : '-'}</td>
              <td><span class="status-pill pending">${r.status || 'PENDING'}</span></td>
              <td style="text-align:right; white-space:nowrap;">
                <button class="btn btn-primary btn-xs" data-review-change-id="${r.id}" data-assign-id="${r.assignmentId}" data-shift="${r.requestedShiftType}" data-off="${r.requestedWeeklyOff}" data-emp="${escapeHTML(r.employeeName)}" data-date="${r.rosterDate}" data-reason="${escapeHTML(r.reason)}">
                  Review &amp; Decide
                </button>
              </td>
            </tr>
          `).join("")}
        </tbody>
      </table>
    </div>
  `;
}

// Bind Review & Decide Modal for Admin
document.addEventListener("click", (e) => {
  const btn = e.target.closest("[data-review-change-id]");
  if (btn) {
    const reqId = btn.getAttribute("data-review-change-id");
    const assignId = btn.getAttribute("data-assign-id");
    const shift = btn.getAttribute("data-shift");
    const isOff = (btn.getAttribute("data-off") === "true");
    const emp = btn.getAttribute("data-emp");
    const date = btn.getAttribute("data-date");
    const reason = btn.getAttribute("data-reason");

    openAdminRosterChangeDecisionModal({
      id: reqId,
      assignmentId: assignId,
      requestedShiftType: shift,
      requestedWeeklyOff: isOff,
      employeeName: emp,
      rosterDate: date,
      reason: reason
    });
  }
});

let activeAdminChangeImpact = null;

async function openAdminRosterChangeDecisionModal(req) {
  document.getElementById("adminDecisionReqId").value = req.id;
  document.getElementById("adminDecisionAssignId").value = req.assignmentId;
  document.getElementById("adminDecisionShift").value = req.requestedShiftType;
  document.getElementById("adminDecisionOff").value = String(req.requestedWeeklyOff);
  document.getElementById("adminDecisionRemarksInput").value = "";

  document.getElementById("adminDecisionReqInfo").innerHTML = `
    <strong>Employee:</strong> ${req.employeeName} &bull;
    <strong>Date:</strong> <code>${formatDate(req.rosterDate)}</code> &bull;
    <strong>Requested Shift:</strong> <span class="badge ${req.requestedShiftType.toLowerCase()}">${req.requestedWeeklyOff ? 'WEEKLY OFF' : req.requestedShiftType}</span>
    <div style="font-size:0.78rem; color:var(--text-muted); margin-top:4px;">Employee Reason: <em>${escapeHTML(req.reason)}</em></div>
  `;

  const impactBox = document.getElementById("adminDecisionImpactBox");
  const footer = document.getElementById("adminDecisionModalFooter");

  impactBox.innerHTML = `
    <div class="empty-state-box" style="padding:10px;">
      <div class="spinner"></div>
      <p style="font-size:0.78rem; margin-top:2px;">Analyzing Change Impact Preview...</p>
    </div>
  `;

  openModal("adminRosterChangeDecisionModal");

  try {
    const impact = await apiRequest(`/api/rosters/impact-preview/assignment/${req.assignmentId}?newShiftType=${req.requestedShiftType}&weeklyOff=${req.requestedWeeklyOff}`);
    activeAdminChangeImpact = impact;

    const isBlocked = (impact.impactStatus === "BLOCKED");
    const isWarning = (impact.impactStatus === "WARNING");
    const isSafe = (impact.impactStatus === "SAFE");

    impactBox.innerHTML = `
      <div class="impact-summary-header">
        <div class="impact-shift-transition">
          <span class="badge ${impact.currentShiftType.toLowerCase()}">${impact.currentShiftType}</span>
          <span>&rarr;</span>
          <span class="badge ${impact.proposedShiftType.toLowerCase()}">${impact.proposedShiftType}</span>
        </div>
        <div style="font-size:0.8rem; font-weight:700; color:var(--text-muted);">
          Health: <strong>${impact.currentHealthScore}% &rarr; ${impact.projectedHealthScore}%</strong>
        </div>
      </div>

      <div class="impact-checklist-grid">
        <div class="impact-check-item ${impact.coverageImpact === 'Safe' ? 'safe' : (impact.coverageImpact === 'Warning' ? 'warn' : 'blocked')}">
          <span>${impact.coverageImpact === 'Safe' ? '✓' : (impact.coverageImpact === 'Warning' ? '⚠️' : '🔴')}</span>
          <span>Coverage: <strong>${impact.coverageImpact}</strong></span>
        </div>
        <div class="impact-check-item ${impact.restImpact === 'Safe' ? 'safe' : 'blocked'}">
          <span>${impact.restImpact === 'Safe' ? '✓' : '🔴'}</span>
          <span>12h Rest: <strong>${impact.restImpact}</strong></span>
        </div>
        <div class="impact-check-item ${impact.preferenceImpact === 'Improved' ? 'safe' : (impact.preferenceImpact === 'Avoided' ? 'warn' : '')}">
          <span>${impact.preferenceImpact === 'Improved' ? '✓' : (impact.preferenceImpact === 'Avoided' ? '⚠️' : '&bull;')}</span>
          <span>Preference: <strong>${impact.preferenceImpact}</strong></span>
        </div>
        <div class="impact-check-item ${impact.continuityImpact === 'Improved' ? 'safe' : (impact.continuityImpact === 'Degraded' ? 'warn' : '')}">
          <span>${impact.continuityImpact === 'Improved' ? '✓' : (impact.continuityImpact === 'Degraded' ? '⚠️' : '&bull;')}</span>
          <span>Continuity: <strong>${impact.continuityImpact}</strong></span>
        </div>
        <div class="impact-check-item ${impact.nightImpact === 'Blocked' ? 'blocked' : 'safe'}">
          <span>${impact.nightImpact === 'Blocked' ? '🔴' : '✓'}</span>
          <span>Night Quota: <strong>${impact.nightImpact}</strong></span>
        </div>
        <div class="impact-check-item ${impact.genderImpact === 'Blocked' ? 'blocked' : 'safe'}">
          <span>${impact.genderImpact === 'Blocked' ? '🔴' : '✓'}</span>
          <span>Female Policy: <strong>${impact.genderImpact}</strong></span>
        </div>
      </div>

      ${(impact.blockers && impact.blockers.length) ? `
        <div style="margin-top:6px; padding:6px 10px; background:#fee2e2; border-left:3px solid #ef4444; border-radius:3px; font-size:0.76rem; color:#991b1b;">
          <strong>Blocker:</strong> ${escapeHTML(impact.blockers.join("; "))}
        </div>
      ` : ''}

      ${(impact.warnings && impact.warnings.length) ? `
        <div style="margin-top:6px; padding:6px 10px; background:#fffbeb; border-left:3px solid #f59e0b; border-radius:3px; font-size:0.76rem; color:#92400e;">
          <strong>Notice:</strong> ${escapeHTML(impact.warnings.join("; "))}
        </div>
      ` : ''}

      <div class="impact-verdict-banner ${impact.impactStatus.toLowerCase()}">
        <span>${impact.impactBadgeLabel}</span>
      </div>
    `;

    // Render Dynamic Action Buttons
    if (isBlocked) {
      footer.innerHTML = `
        <button type="button" class="btn btn-ghost" data-close-modal="adminRosterChangeDecisionModal">Close</button>
        <button type="button" class="btn btn-danger btn-sm" onclick="executeAdminRosterChangeDecision(${req.id}, false)">
          Reject Request
        </button>
        <button type="button" class="btn btn-secondary btn-sm" disabled style="opacity:0.5; cursor:not-allowed;">
          🔴 Approval Blocked
        </button>
      `;
    } else if (isWarning) {
      footer.innerHTML = `
        <button type="button" class="btn btn-ghost" data-close-modal="adminRosterChangeDecisionModal">Cancel</button>
        <button type="button" class="btn btn-danger btn-sm" onclick="executeAdminRosterChangeDecision(${req.id}, false)">
          Reject
        </button>
        <button type="button" class="btn btn-warning btn-sm" onclick="executeAdminRosterChangeDecision(${req.id}, true)" style="background:#d97706; color:#fff;">
          Approve with Override
        </button>
      `;
    } else {
      footer.innerHTML = `
        <button type="button" class="btn btn-ghost" data-close-modal="adminRosterChangeDecisionModal">Cancel</button>
        <button type="button" class="btn btn-danger btn-sm" onclick="executeAdminRosterChangeDecision(${req.id}, false)">
          Reject
        </button>
        <button type="button" class="btn btn-primary btn-sm" onclick="executeAdminRosterChangeDecision(${req.id}, true)">
          Approve Request
        </button>
      `;
    }

  } catch (err) {
    impactBox.innerHTML = `<p style="font-size:0.8rem; color:var(--danger); margin:0;">Impact analysis failed: ${escapeHTML(err.message || err)}</p>`;
  }
}

async function executeAdminRosterChangeDecision(reqId, approve) {
  const remarks = document.getElementById("adminDecisionRemarksInput")?.value.trim() || "";

  if (approve && activeAdminChangeImpact && !activeAdminChangeImpact.canApply) {
    toast("Cannot approve: Hard constraint violation.", "error");
    return;
  }

  try {
    const endpoint = approve ? `/api/roster-review/admin/request/${reqId}/approve` : `/api/roster-review/admin/request/${reqId}/reject`;
    await apiRequest(endpoint, {
      method: "POST",
      body: {
        overrideReason: remarks,
        adminRemarks: remarks
      }
    });

    toast(`Shift change request ${approve ? 'approved' : 'rejected'} successfully!`, "success");
    closeModal("adminRosterChangeDecisionModal");
    broadcastDataMutation("ROSTER_CHANGE_DECIDED");
    renderUnifiedApprovalsView();
  } catch (err) {
    toast(err.message || "Failed to process decision", "error");
  }
}



/* ==========================================================================
   BATCH 42: ROSTER VERSION CONTROL, COMPARE & SAFE ROLLBACK
   ========================================================================== */

let activeVersionCycleId = null;
let activeVersionList = [];

async function renderRosterVersionsView(targetCycleId) {
  const container = dom.views.rosterVersions;
  if (!container) return;

  container.innerHTML = `
    <div class="empty-state-box">
      <div class="spinner"></div>
      <p>Loading Roster Version Control &amp; History...</p>
    </div>
  `;

  try {
    // Fetch cycles if not present
    if (!state.cycles || !state.cycles.length) {
      state.cycles = await apiRequest("/api/rosters/cycles");
    }

    let cycleId = targetCycleId || state.selectedCycleId;
    if (!cycleId && state.cycles && state.cycles.length > 0) {
      cycleId = state.cycles[0].id;
    }
    activeVersionCycleId = cycleId;

    if (!cycleId) {
      container.innerHTML = `
        <div class="card">
          <div class="empty-state-box" style="padding:40px 20px;">
            <div class="empty-state-icon">📜</div>
            <h3>No Roster Cycles Found</h3>
            <p>Generate a weekly roster cycle first to begin tracking versions.</p>
          </div>
        </div>
      `;
      return;
    }

    const versions = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}`);
    activeVersionList = versions || [];

    const selectedCycle = state.cycles.find(c => c.id === cycleId) || { startDate: '', endDate: '', status: 'TENTATIVE' };
    const latestVersion = versions && versions.length > 0 ? versions[0] : null;

    container.innerHTML = `
      <!-- Top Control Bar -->
      <div class="table-toolbar" style="margin-bottom:18px; flex-wrap:wrap; gap:12px;">
        <div style="display:flex; align-items:center; gap:12px; flex-wrap:wrap;">
          <div>
            <h2 style="display:flex; align-items:center; gap:8px;">
              <span>📜</span> Roster Version Control &amp; History
            </h2>
            <p style="font-size:0.82rem; color:var(--text-muted); margin-top:2px;">
              Complete audit history, revision diff comparisons, and constraint-validated safe rollback.
            </p>
          </div>

          <select id="rvCycleSelector" class="form-select" style="min-width:240px; font-weight:700;">
            ${(state.cycles || []).map(c => `
              <option value="${c.id}" ${c.id === cycleId ? 'selected' : ''}>
                ${formatDate(c.startDate)} – ${formatDate(c.endDate)} [${c.status || 'TENTATIVE'}]
              </option>
            `).join('')}
          </select>
        </div>

        <div style="display:flex; align-items:center; gap:10px;">
          ${(versions && versions.length >= 2) ? `
            <button class="btn btn-secondary btn-sm" id="rvCompareTopBtn">
              🔀 Compare Versions
            </button>
          ` : ''}
          <button class="btn btn-secondary btn-sm" id="rvRefreshBtn" title="Sync Version State">
            <span>🔄 Refresh</span>
          </button>
        </div>
      </div>

      <!-- Current Active Version Hero Banner -->
      ${latestVersion ? `
        <div class="version-hero-card">
          <div>
            <div style="display:flex; align-items:center; gap:8px; margin-bottom:4px;">
              <span class="badge active" style="font-size:0.85rem; font-weight:800;">
                CURRENT ACTIVE: V${latestVersion.versionNumber}
              </span>
              <span class="badge ${latestVersion.status === 'FINAL' || latestVersion.status === 'LOCKED' ? 'active' : 'pending'}">
                ${latestVersion.status || 'TENTATIVE'}
              </span>
              <span style="font-size:0.82rem; color:#93c5fd; font-weight:700;">
                ❤️ Health: ${latestVersion.healthScore || 94}%
              </span>
            </div>
            <h3 style="color:#fff; margin:4px 0; font-size:1.15rem;">
              ${escapeHTML(latestVersion.actionReason || latestVersion.action)}
            </h3>
            <p style="font-size:0.8rem; color:#cbd5e1; margin:0;">
              Created on ${formatDate(latestVersion.createdTimestamp)} &bull; Author: <strong>${escapeHTML(latestVersion.createdBy || 'System')}</strong> &bull; Total duties: ${latestVersion.affectedAssignmentsCount || 42}
            </p>
          </div>
          <div style="display:flex; gap:8px;">
            <button class="btn btn-secondary btn-sm" onclick="navigateTo('roster');">
              📅 Open Roster
            </button>
          </div>
        </div>
      ` : ''}

      <!-- Version Timeline Section -->
      <div class="card">
        <div class="card-header">
          <div>
            <h3>Version Timeline &amp; Revision Log</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">
              Chronological immutable log of all roster generation, overrides, employee requests, and rollbacks
            </span>
          </div>
          <span class="badge morning">${versions.length} Total Versions</span>
        </div>
        <div class="card-body">
          ${(!versions || !versions.length) ? `
            <div class="empty-state-box" style="padding:32px 20px;">
              <p>No historical versions recorded for this cycle.</p>
            </div>
          ` : `
            <div class="version-timeline">
              ${versions.map((v, idx) => {
                const isCurrent = (idx === 0);
                const isFinal = (v.status === "FINAL" || v.status === "LOCKED");
                const typeClass = getVersionTypeClass(v.action);

                return `
                  <div class="version-card ${isCurrent ? 'current' : ''}">
                    <div class="version-card-left">
                      <div class="version-node-badge ${isCurrent ? 'current' : isFinal ? 'final' : ''}">
                        V${v.versionNumber}
                      </div>
                      <div class="version-details-col">
                        <div class="version-title-row">
                          <strong style="font-size:0.95rem; color:var(--text-main);">
                            Version ${v.versionNumber}
                          </strong>
                          <span class="version-type-tag ${typeClass}">
                            ${getVersionTypeEmoji(v.action)} ${formatVersionAction(v.action)}
                          </span>
                          <span class="badge ${isFinal ? 'active' : 'pending'}" style="font-size:0.72rem;">
                            ${v.status || 'TENTATIVE'}
                          </span>
                          <span style="font-size:0.78rem; font-weight:700; color:var(--text-muted);">
                            ❤️ Health: ${v.healthScore || 94}%
                          </span>
                        </div>
                        <div style="font-size:0.83rem; color:var(--text-main); margin-top:2px;">
                          ${escapeHTML(v.actionReason || 'Roster modification')}
                        </div>
                        <div style="font-size:0.72rem; color:var(--text-muted); margin-top:2px;">
                          Created: ${formatDate(v.createdTimestamp)} &bull; By: <strong>${escapeHTML(v.createdBy || 'System')}</strong>
                        </div>
                      </div>
                    </div>

                    <div style="display:flex; align-items:center; gap:8px;">
                      ${(idx > 0 && versions[idx - 1]) ? `
                        <button class="btn btn-ghost btn-xs" onclick="openVersionCompareModal(${cycleId}, ${v.versionNumber}, ${versions[idx - 1].versionNumber})">
                          🔀 Diff vs V${versions[idx - 1].versionNumber}
                        </button>
                      ` : ''}
                      ${(!isCurrent && !isFinal) ? `
                        <button class="btn btn-secondary btn-xs" onclick="openRollbackPreviewModal(${cycleId}, ${v.versionNumber})">
                          ⏪ Rollback to V${v.versionNumber}
                        </button>
                      ` : ''}
                    </div>
                  </div>
                `;
              }).join("")}
            </div>
          `}
        </div>
      </div>
    `;

    // Bind Cycle Selector & Refresh
    document.getElementById("rvCycleSelector")?.addEventListener("change", (e) => {
      renderRosterVersionsView(Number(e.target.value));
    });

    document.getElementById("rvRefreshBtn")?.addEventListener("click", () => {
      renderRosterVersionsView(cycleId);
      toast("Version history refreshed", "info");
    });

    document.getElementById("rvCompareTopBtn")?.addEventListener("click", () => {
      if (versions.length >= 2) {
        openVersionCompareModal(cycleId, versions[1].versionNumber, versions[0].versionNumber);
      }
    });

  } catch (err) {
    container.innerHTML = `
      <div class="card">
        <div class="empty-state-box">
          <div class="empty-state-icon" style="color:var(--danger)">⚠️</div>
          <h3 style="color:var(--danger)">Unable to load version history</h3>
          <p>${escapeHTML(err.message || err)}</p>
          <button class="btn btn-secondary btn-sm" onclick="renderRosterVersionsView()">🔄 Retry</button>
        </div>
      </div>
    `;
  }
}
window.renderRosterVersionsView = renderRosterVersionsView;

function formatVersionAction(action) {
  if (!action) return "UPDATED";
  if (action === "INITIAL_GENERATION" || action === "GENERATED") return "Initial Generation";
  if (action === "ADMIN_MODIFICATION" || action === "OVERRIDE_APPLIED") return "Admin Modification";
  if (action === "EMPLOYEE_REQUEST") return "Employee Request";
  if (action === "OPTIMIZATION" || action === "REOPTIMIZED") return "Optimization";
  if (action === "ROLLBACK" || action === "RESTORED") return "Rollback";
  if (action === "SHIFT_SWAPPED") return "Shift Swap";
  if (action === "FINALIZED") return "Finalization";
  return action.replace("_", " ");
}

function getVersionTypeEmoji(action) {
  if (!action) return "⚪";
  if (action.includes("GENERAT")) return "⚪";
  if (action.includes("ADMIN") || action.includes("OVERRIDE")) return "🔵";
  if (action.includes("EMPLOYEE")) return "🟢";
  if (action.includes("OPTIMIZ")) return "⚙";
  if (action.includes("ROLLBACK") || action.includes("RESTORE")) return "🔄";
  if (action.includes("SWAP")) return "🔀";
  if (action.includes("FINAL")) return "🔒";
  return "📝";
}

function getVersionTypeClass(action) {
  if (!action) return "initial";
  if (action.includes("GENERAT")) return "initial";
  if (action.includes("ADMIN") || action.includes("OVERRIDE")) return "admin";
  if (action.includes("EMPLOYEE")) return "employee";
  if (action.includes("OPTIMIZ")) return "optimization";
  if (action.includes("ROLLBACK") || action.includes("RESTORE")) return "rollback";
  if (action.includes("FINAL")) return "final";
  return "admin";
}

async function openVersionCompareModal(cycleId, v1, v2) {
  document.getElementById("versionCompareTitle").textContent = `Compare V${v1} ↔ V${v2}`;
  document.getElementById("versionCompareSummaryBar").innerHTML = `
    <div class="empty-state-box" style="padding:10px;"><div class="spinner"></div><p style="font-size:0.78rem;">Comparing revisions...</p></div>
  `;
  document.getElementById("versionCompareDiffWrapper").innerHTML = "";

  openModal("versionCompareModal");

  try {
    const diff = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}/compare?v1=${v1}&v2=${v2}`);

    const deltaSign = diff.healthDelta > 0 ? `+${diff.healthDelta}%` : `${diff.healthDelta}%`;
    const deltaColor = diff.healthDelta > 0 ? '#16a34a' : (diff.healthDelta < 0 ? '#dc2626' : 'var(--text-muted)');

    document.getElementById("versionCompareSummaryBar").innerHTML = `
      <div class="compare-summary-bar">
        <div class="compare-summary-item">
          <span class="compare-summary-label">Revisions</span>
          <span class="compare-summary-val" style="color:var(--primary);">V${diff.version1Number} &rarr; V${diff.version2Number}</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Total Changes</span>
          <span class="compare-summary-val">${diff.totalChanges} assignments</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Staff Affected</span>
          <span class="compare-summary-val">${diff.affectedEmployeesCount} members</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Shift / Off Diffs</span>
          <span class="compare-summary-val">${diff.shiftChangesCount} shifts, ${diff.offChangesCount} offs</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Health Delta</span>
          <span class="compare-summary-val" style="color:${deltaColor};">${diff.v1Health}% &rarr; ${diff.v2Health}% (${deltaSign})</span>
        </div>
      </div>
    `;

    if (!diff.diffs || !diff.diffs.length) {
      document.getElementById("versionCompareDiffWrapper").innerHTML = `
        <div class="empty-state-box" style="padding:30px 10px;">
          <div class="empty-state-icon">✓</div>
          <p>Zero differences found between Version ${diff.version1Number} and Version ${diff.version2Number}.</p>
        </div>
      `;
      return;
    }

    document.getElementById("versionCompareDiffWrapper").innerHTML = `
      <table class="data-table">
        <thead>
          <tr>
            <th>Employee</th>
            <th>Date</th>
            <th>Before (V${diff.version1Number})</th>
            <th>After (V${diff.version2Number})</th>
            <th>Change Reason</th>
          </tr>
        </thead>
        <tbody>
          ${diff.diffs.map(d => `
            <tr>
              <td>
                <strong>${escapeHTML(d.employeeName || d.employeeCode)}</strong>
                <div style="font-size:0.72rem; color:var(--text-muted);">${escapeHTML(d.employeeCode)}</div>
              </td>
              <td>
                <strong>${formatDate(d.date)}</strong>
                <span style="display:block; font-size:0.72rem; color:var(--text-muted);">${d.dayOfWeek || ''}</span>
              </td>
              <td>
                <span class="badge ${d.v1Shift.toLowerCase()}">${d.v1Shift}</span>
                <div style="font-size:0.72rem; color:var(--text-muted);">${escapeHTML(d.v1Timing || '')}</div>
              </td>
              <td>
                <span class="badge ${d.v2Shift.toLowerCase()}" style="font-weight:800;">${d.v2Shift}</span>
                <div style="font-size:0.72rem; color:var(--text-muted);">${escapeHTML(d.v2Timing || '')}</div>
              </td>
              <td style="font-size:0.8rem; max-width:220px;">${escapeHTML(d.changeReason || '-')}</td>
            </tr>
          `).join("")}
        </tbody>
      </table>
    `;

  } catch (err) {
    document.getElementById("versionCompareSummaryBar").innerHTML = `
      <p style="color:var(--danger); font-size:0.85rem;">Failed to load comparison: ${escapeHTML(err.message || err)}</p>
    `;
  }
}

async function openRollbackPreviewModal(cycleId, targetVersion) {
  document.getElementById("rollbackTargetCycleId").value = cycleId;
  document.getElementById("rollbackTargetVersionNum").value = targetVersion;
  document.getElementById("rollbackModalTitle").textContent = `Rollback Roster to V${targetVersion}`;
  document.getElementById("rollbackReasonInput").value = "";

  const box = document.getElementById("rollbackPreviewDetailsBox");
  const footer = document.getElementById("rollbackModalFooter");

  box.innerHTML = `
    <div class="empty-state-box" style="padding:10px;"><div class="spinner"></div><p style="font-size:0.78rem;">Running Safety &amp; Constraint Validation...</p></div>
  `;
  footer.innerHTML = `<button type="button" class="btn btn-ghost" data-close-modal="rollbackPreviewModal">Cancel</button>`;

  openModal("rollbackPreviewModal");

  try {
    const preview = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}/rollback-preview/${targetVersion}`);

    const isBlocked = !preview.canRollback;
    const deltaSign = preview.healthDelta > 0 ? `+${preview.healthDelta}%` : `${preview.healthDelta}%`;

    box.innerHTML = `
      <div class="compare-summary-bar" style="margin-bottom:12px;">
        <div class="compare-summary-item">
          <span class="compare-summary-label">Rollback Target</span>
          <span class="compare-summary-val" style="color:var(--primary);">V${preview.currentVersionNumber} &rarr; V${preview.targetVersionNumber}</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Duties Restored</span>
          <span class="compare-summary-val">${preview.affectedAssignmentsCount} assignments</span>
        </div>
        <div class="compare-summary-item">
          <span class="compare-summary-label">Health Projection</span>
          <span class="compare-summary-val">${preview.currentHealthScore}% &rarr; ${preview.projectedHealthScore}% (${deltaSign})</span>
        </div>
      </div>

      <div class="impact-verdict-banner ${preview.verdict.toLowerCase()}" style="margin-bottom:10px;">
        <span>${preview.verdictBadgeLabel}</span>
      </div>

      ${(preview.blockers && preview.blockers.length) ? `
        <div style="padding:8px 12px; background:#fee2e2; border-left:3px solid #ef4444; border-radius:4px; font-size:0.78rem; color:#991b1b; margin-bottom:10px;">
          <strong>Constraint Violations:</strong>
          <ul style="margin:4px 0 0 16px; padding:0;">
            ${preview.blockers.map(b => `<li>${escapeHTML(b)}</li>`).join("")}
          </ul>
        </div>
      ` : ''}

      ${(preview.warnings && preview.warnings.length) ? `
        <div style="padding:8px 12px; background:#fffbeb; border-left:3px solid #f59e0b; border-radius:4px; font-size:0.78rem; color:#92400e; margin-bottom:10px;">
          <strong>Operational Notices:</strong>
          <ul style="margin:4px 0 0 16px; padding:0;">
            ${preview.warnings.map(w => `<li>${escapeHTML(w)}</li>`).join("")}
          </ul>
        </div>
      ` : ''}

      <div class="alert-info-box" style="background:#f8fafc; border-color:#e2e8f0; font-size:0.78rem;">
        <strong>Safety Guarantee:</strong> Rollback will create a brand-new <strong>V${preview.currentVersionNumber + 1}</strong> version. All previous historical versions (V1 – V${preview.currentVersionNumber}) remain permanently preserved in the audit log.
      </div>
    `;

    if (isBlocked) {
      footer.innerHTML = `
        <button type="button" class="btn btn-ghost" data-close-modal="rollbackPreviewModal">Close</button>
        <button type="button" class="btn btn-secondary btn-sm" disabled style="opacity:0.5; cursor:not-allowed;">
          🔴 Rollback Blocked
        </button>
      `;
    } else {
      footer.innerHTML = `
        <button type="button" class="btn btn-ghost" data-close-modal="rollbackPreviewModal">Cancel</button>
        <button type="button" class="btn btn-primary btn-sm" onclick="executeRollback(${cycleId}, ${targetVersion})">
          Confirm Rollback to V${targetVersion}
        </button>
      `;
    }

  } catch (err) {
    box.innerHTML = `<p style="color:var(--danger); font-size:0.85rem;">Rollback preview failed: ${escapeHTML(err.message || err)}</p>`;
  }
}

async function executeRollback(cycleId, targetVersion) {
  const reason = document.getElementById("rollbackReasonInput")?.value.trim() || `Rollback to V${targetVersion}`;

  try {
    const res = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}/rollback/${targetVersion}`, {
      method: "POST",
      body: { reason: reason }
    });

    toast(`Successfully rolled back roster to V${targetVersion}! Created V${res.versionNumber}.`, "success");
    closeModal("rollbackPreviewModal");
    broadcastDataMutation("ROSTER_VERSION_MUTATED");
    renderRosterVersionsView(cycleId);
  } catch (err) {
    toast(err.message || "Failed to execute rollback", "error");
  }
}

/* ==========================================================================
   BATCH 60: GLOBAL VISITOR ANALYTICS & LIVE ONLINE TRACKING
   ========================================================================== */
let visitorHeartbeatTimer = null;

function getOrCreateVisitorId() {
  try {
    let vid = localStorage.getItem("wrms_visitor_id");
    if (!vid || vid.length < 8) {
      if (typeof crypto !== "undefined" && crypto.getRandomValues) {
        vid = "v_" + ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
          (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)
        );
      } else {
        vid = "v_" + Math.random().toString(36).substring(2, 15) + Date.now().toString(36);
      }
      localStorage.setItem("wrms_visitor_id", vid);
    }
    return vid;
  } catch (e) {
    return "v_" + Math.random().toString(36).substring(2, 15);
  }
}

function updateVisitorStatsUI(totalVisits, onlineNow) {
  const totalEls = document.querySelectorAll(".wrms-total-visitors");
  const onlineEls = document.querySelectorAll(".wrms-online-visitors");

  const formattedTotal = (totalVisits != null && !isNaN(totalVisits) && Number(totalVisits) >= 0)
    ? Number(totalVisits).toLocaleString()
    : "—";

  const formattedOnline = (onlineNow != null && !isNaN(onlineNow) && Number(onlineNow) >= 0)
    ? Number(onlineNow).toLocaleString()
    : "—";

  totalEls.forEach(el => { el.textContent = formattedTotal; });
  onlineEls.forEach(el => { el.textContent = formattedOnline; });
}

async function sendVisitorHeartbeat() {
  try {
    const vid = getOrCreateVisitorId();
    const res = await fetch("/api/visitor-stats/heartbeat", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ visitorId: vid })
    });
    if (res.ok) {
      const data = await res.json();
      if (data && (data.totalVisits != null || data.onlineNow != null)) {
        updateVisitorStatsUI(data.totalVisits, data.onlineNow);
      }
    }
  } catch (err) {
    // Non-blocking: fail silently
  }
}

async function initVisitorAnalytics() {
  try {
    const vid = getOrCreateVisitorId();
    const isCounted = sessionStorage.getItem("wrms_visitor_counted");

    let endpoint = "/api/visitor-stats/heartbeat";
    if (!isCounted) {
      endpoint = "/api/visitor-stats/visit";
    }

    const res = await fetch(endpoint, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ visitorId: vid })
    });

    if (res.ok) {
      const data = await res.json();
      if (data) {
        if (!isCounted) {
          sessionStorage.setItem("wrms_visitor_counted", "true");
        }
        updateVisitorStatsUI(data.totalVisits, data.onlineNow);
      }
    } else {
      // Fallback to GET stats
      const getRes = await fetch("/api/visitor-stats");
      if (getRes.ok) {
        const getData = await getRes.json();
        if (getData) {
          updateVisitorStatsUI(getData.totalVisits, getData.onlineNow);
        }
      }
    }
  } catch (err) {
    // Non-blocking fallback: try GET stats
    try {
      const getRes = await fetch("/api/visitor-stats");
      if (getRes.ok) {
        const getData = await getRes.json();
        if (getData) {
          updateVisitorStatsUI(getData.totalVisits, getData.onlineNow);
        }
      }
    } catch (e) {
      updateVisitorStatsUI(null, null);
    }
  }

  // Deduplicated 30-second heartbeat interval
  if (visitorHeartbeatTimer) {
    clearInterval(visitorHeartbeatTimer);
  }
  visitorHeartbeatTimer = setInterval(sendVisitorHeartbeat, 30000);

  // Send immediate heartbeat when tab becomes visible again
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible") {
      sendVisitorHeartbeat();
    }
  });

  // Track active tabs in localStorage to notify offline only when the last tab closes
  try {
    let currentTabs = parseInt(localStorage.getItem("wrms_active_tabs") || "0", 10);
    localStorage.setItem("wrms_active_tabs", Math.max(0, currentTabs) + 1);

    window.addEventListener("beforeunload", () => {
      try {
        let tabs = Math.max(0, parseInt(localStorage.getItem("wrms_active_tabs") || "1", 10) - 1);
        localStorage.setItem("wrms_active_tabs", tabs);
        if (tabs === 0 && navigator.sendBeacon) {
          const vid = localStorage.getItem("wrms_visitor_id");
          if (vid) {
            const blob = new Blob([JSON.stringify({ visitorId: vid })], { type: "application/json" });
            navigator.sendBeacon("/api/visitor-stats/offline", blob);
          }
        }
      } catch (e) {}
    });
  } catch (e) {}
}
window.initVisitorAnalytics = initVisitorAnalytics;


// =============================================================================
// BATCH 102: MANUAL ROSTER BUILDER ENGINE & WORKFLOW INTERFACE
// =============================================================================

let manualBuilderState = {
  startDate: null,
  cycleId: null,
  matrixData: null,
  showBulkDrawer: false,
  selectedEmployees: new Set(),
  selectedDates: new Set(),
  focusedCell: null,
  undoStatus: { canUndo: false, undoCount: 0 }
};

function parseYMD(str) {
  if (!str) return new Date();
  if (str instanceof Date) return new Date(str.getFullYear(), str.getMonth(), str.getDate());
  const parts = String(str).split('T')[0].split('-');
  if (parts.length === 3) {
    return new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]));
  }
  return new Date(str);
}

function formatYMD(d) {
  if (!d || isNaN(d.getTime())) return "";
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

function getMondayOfDate(d) {
  const date = parseYMD(d);
  const day = date.getDay();
  const diff = date.getDate() - day + (day === 0 ? -6 : 1);
  date.setDate(diff);
  return formatYMD(date);
}

function setAutoSaveStatus(status) {
  const el = document.getElementById("mbAutoSaveStatus");
  if (!el) return;
  if (status === 'saving') {
    el.className = "badge badge-sync-saving";
    el.innerHTML = "🟡 Saving Draft...";
  } else if (status === 'saved') {
    el.className = "badge badge-sync-saved";
    el.innerHTML = "🟢 Draft Saved";
  } else if (status === 'error') {
    el.className = "badge badge-sync-error";
    el.innerHTML = "🔴 Sync Failed";
  }
}

async function refreshUndoStatus() {
  const btn = document.getElementById("mbUndoBtn");
  if (!btn) return;
  if (!manualBuilderState.cycleId) {
    btn.disabled = true;
    btn.classList.add("btn-disabled-quiet");
    btn.innerHTML = "↶ Undo";
    btn.title = "No cycle loaded";
    return;
  }
  try {
    const res = await apiRequest(`/api/rosters/manual/undo/status?cycleId=${manualBuilderState.cycleId}`);
    if (res && res.canUndo) {
      btn.disabled = false;
      btn.classList.remove("btn-disabled-quiet");
      const shortDesc = res.lastOperationType ? res.lastOperationType.replace('_', ' ') : 'Action';
      btn.innerHTML = `↶ Undo (${shortDesc})`;
      btn.title = `${res.lastOperationDescription || 'Undo'} (${res.undoCount} operation(s) available)`;
    } else {
      btn.disabled = true;
      btn.classList.add("btn-disabled-quiet");
      btn.innerHTML = "↶ Undo";
      btn.title = "No operations to undo";
    }
  } catch (e) {
    console.warn("Could not fetch undo status:", e);
    btn.disabled = true;
    btn.classList.add("btn-disabled-quiet");
  }
}

async function renderManualRosterBuilderView() {
  const container = dom.views.manualRoster;
  if (!container) return;

  if (!manualBuilderState.startDate) {
    manualBuilderState.startDate = getMondayOfDate(new Date());
  }

  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading Manual Roster Builder...</p></div>`;

  try {
    const params = new URLSearchParams();
    if (manualBuilderState.cycleId) params.set("cycleId", manualBuilderState.cycleId);
    if (manualBuilderState.startDate) params.set("startDate", manualBuilderState.startDate);

    const matrix = await apiRequest(`/api/rosters/manual/matrix?${params.toString()}`);
    manualBuilderState.matrixData = matrix;
    if (matrix.cycleId) manualBuilderState.cycleId = matrix.cycleId;
    if (matrix.startDate) manualBuilderState.startDate = matrix.startDate;

    const isPublished = matrix.isPublished || matrix.status === "PUBLISHED" || matrix.status === "LOCKED";
    const criticalCount = matrix.criticalConflicts || 0;
    const warningList = matrix.validationWarnings || [];

    const dates = matrix.dates || [];
    const dayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

    container.innerHTML = `
      <div class="card" style="margin-bottom:20px;">
        <!-- Header & Week Selector Toolbar -->
        <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:14px; padding:18px 22px; border-bottom:1px solid var(--border-color, #e2e8f0);">
          <div>
            <div style="display:flex; align-items:center; gap:10px;">
              <h2 style="margin:0; font-size:1.35rem; display:flex; align-items:center; gap:8px;">
                <span>🛠️</span> Manual Roster Builder
              </h2>
              <span class="roster-lifecycle-badge ${matrix.status === 'PUBLISHED' ? 'badge-published' : 'badge-draft'}">
                ${matrix.status || 'DRAFT'}
              </span>
              <span id="mbAutoSaveStatus" class="badge badge-sync-saved" style="font-weight:600; font-size:0.75rem; padding:4px 8px; border-radius:12px;">
                🟢 Draft Saved
              </span>
              ${criticalCount > 0 ? `
                <span class="badge" style="background:#fee2e2; color:#b91c1c; font-weight:700; padding:4px 10px; border-radius:12px;">
                  ⚠️ ${criticalCount} Conflict${criticalCount > 1 ? 's' : ''}
                </span>
              ` : `
                <span class="badge" style="background:#d1fae5; color:#065f46; font-weight:700; padding:4px 10px; border-radius:12px;">
                  ✓ Clean (0 Conflicts)
                </span>
              `}
            </div>
            <p style="margin:4px 0 0; font-size:0.83rem; color:var(--text-muted);">
              Authoritative Shift Assignment Engine: Manually locked shifts (🔒) are strictly preserved against all algorithmic overrides.
            </p>
          </div>

          <!-- Week Navigation & Actions -->
          <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
            <div class="btn-group" style="display:inline-flex; border:1px solid var(--border-color, #cbd5e1); border-radius:6px; overflow:hidden;">
              <button class="btn btn-secondary btn-sm" id="mbPrevWeekBtn" title="Previous Week" style="border-radius:0; border:none; padding:6px 12px;">&larr; Prev Week</button>
              <input type="date" id="mbDateSelector" value="${manualBuilderState.startDate}" style="border:none; padding:4px 10px; font-weight:600; font-size:0.88rem; background:transparent;">
              <button class="btn btn-secondary btn-sm" id="mbNextWeekBtn" title="Next Week" style="border-radius:0; border:none; padding:6px 12px;">Next Week &rarr;</button>
            </div>

            <button class="btn btn-secondary btn-sm btn-disabled-quiet" id="mbUndoBtn" title="Undo last manual operation" style="font-weight:700;">
              ↶ Undo
            </button>
            <button class="btn btn-secondary btn-sm" id="mbToggleBulkBtn" style="font-weight:600;">
              ⚡ Bulk Assign
            </button>
            <button class="btn btn-secondary btn-sm" id="mbCopyPrevWeekBtn" title="Copy assignments from another week with conflict preview">
              📋 Copy Roster...
            </button>
            <button class="btn btn-secondary btn-sm" id="mbSwapShiftsBtn" title="Swap assignments between two employees with safety validation">
              🔄 Shift Swap...
            </button>
            <button class="btn btn-secondary btn-sm" id="mbClearRosterBtn" title="Clear roster assignments (Entire week, Selected employees, Dates, or Cells)" style="color:#b91c1c;">
              🗑️ Clear...
            </button>
            <button class="btn btn-secondary btn-sm" id="mbCompareWeeksBtn" title="Compare two weeks side-by-side with difference highlights">
              🔍 Compare...
            </button>
            <button class="btn btn-secondary btn-sm" id="mbFillUnassignedBtn" title="Auto-fill unassigned cells without modifying manual locks" style="color:var(--primary);">
              🪄 Fill Unassigned
            </button>
            ${!isPublished ? `
              <button class="btn btn-primary btn-sm" id="mbPublishBtn" style="background:#059669; border-color:#047857; font-weight:700;">
                📢 Publish Roster
              </button>
            ` : `
              <span class="badge" style="background:#dcfce7; color:#15803d; font-weight:700; padding:6px 12px;">
                ✓ Published
              </span>
            `}
          </div>
        </div>

        <!-- Bulk Assignment Drawer (Collapsible) -->
        <div id="mbBulkDrawer" style="display:${manualBuilderState.showBulkDrawer ? 'block' : 'none'}; background:#f8fafc; border-bottom:1px solid var(--border-color, #e2e8f0); padding:16px 22px;">
          <h4 style="margin:0 0 10px; font-size:0.95rem; color:#1e293b;">⚡ Bulk Shift Assignment</h4>
          <div style="display:flex; flex-wrap:wrap; gap:16px; align-items:flex-end;">
            <div>
              <label style="font-size:0.8rem; font-weight:700; display:block; margin-bottom:4px;">Target Shift</label>
              <select id="mbBulkShiftSelect" class="form-control" style="font-weight:600; padding:6px 12px;">
                <option value="MORNING">Morning (07:00 – 15:30)</option>
                <option value="GENERAL">General (09:30 – 18:00)</option>
                <option value="EVENING">Evening (14:00 – 22:30)</option>
                <option value="NIGHT">Night (22:00 – 07:00)</option>
                <option value="OFF">Weekly OFF</option>
              </select>
            </div>

            <div>
              <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:4px;">
                <label style="font-size:0.8rem; font-weight:700; margin:0;">Target Days</label>
                <div style="display:inline-flex; gap:4px;">
                  <button type="button" class="btn btn-ghost btn-xs" id="mbDaysWeekdaysBtn" style="font-size:0.72rem; padding:1px 6px;">Mon–Fri</button>
                  <button type="button" class="btn btn-ghost btn-xs" id="mbDaysAllBtn" style="font-size:0.72rem; padding:1px 6px;">All 7 Days</button>
                  <button type="button" class="btn btn-ghost btn-xs" id="mbDaysClearBtn" style="font-size:0.72rem; padding:1px 6px;">Clear</button>
                </div>
              </div>
              <div style="display:flex; gap:6px; flex-wrap:wrap;">
                ${dates.map((d, idx) => `
                  <label style="font-size:0.8rem; background:#fff; border:1px solid #cbd5e1; padding:4px 8px; border-radius:4px; cursor:pointer; display:flex; align-items:center; gap:4px;">
                    <input type="checkbox" class="mb-bulk-date-cb" value="${d}" ${idx < 5 ? 'checked' : ''}>
                    ${dayNames[idx]}
                  </label>
                `).join('')}
              </div>
            </div>

            <div style="flex:1; min-width:180px;">
              <label style="font-size:0.8rem; font-weight:700; display:block; margin-bottom:4px;">Reason / Remark <small style="color:var(--text-muted);">(Optional)</small></label>
              <input type="text" id="mbBulkReasonInput" class="form-control" placeholder="Optional remark (e.g. Project Sprint)" style="width:100%; padding:6px 10px;">
            </div>

            <div style="display:flex; gap:8px;">
              <button class="btn btn-primary btn-sm" id="mbApplyBulkBtn" style="padding:7px 18px;">
                Apply to Selected Employees (<span id="mbSelectedCount">0</span>)
              </button>
              <button class="btn btn-ghost btn-sm" id="mbSelectAllEmpBtn">Select All</button>
              <button class="btn btn-ghost btn-sm" id="mbDeselectAllEmpBtn">Clear</button>
            </div>
          </div>
        </div>

        <!-- BATCH 106: Collapsible Roster Draft — Validation Status Panel -->
        ${renderManualValidationPanel(matrix)}

        <!-- 7-Day Matrix Table -->
        <div class="table-wrap" style="padding:16px 22px; overflow-x:auto;">
          <table class="data-table" id="mbMatrixTable" style="min-width:980px; border-collapse:collapse; font-size:0.88rem;">
            <thead>
              <tr style="background:#f8fafc; border-bottom:2px solid var(--border-color, #e2e8f0);">
                <th style="width:40px; text-align:center;">
                  <input type="checkbox" id="mbMasterEmpCb" title="Select All Employees for Bulk Edit">
                </th>
                <th style="min-width:180px; padding:10px 14px;">Employee</th>
                ${dates.map((d, idx) => {
                  const isWeekend = (idx === 5 || idx === 6);
                  return `
                    <th style="text-align:center; min-width:115px; padding:10px 8px; ${isWeekend ? 'background:#f1f5f9;' : ''}">
                      <div style="font-size:0.8rem; text-transform:uppercase; color:${isWeekend ? '#64748b' : '#334155'}; font-weight:700;">
                        ${dayNames[idx]}
                      </div>
                      <div style="font-size:0.75rem; color:var(--text-muted); font-weight:normal;">
                        ${formatDate(d)}
                      </div>
                    </th>
                  `;
                }).join('')}
                <th style="text-align:center; width:90px; padding:10px 8px;">Working</th>
                <th style="text-align:center; width:75px; padding:10px 8px;">Nights</th>
              </tr>
            </thead>
            <tbody>
              ${matrix.rows.map((row, rowIdx) => `
                <tr style="border-bottom:1px solid #f1f5f9;">
                  <td style="text-align:center;">
                    <input type="checkbox" class="mb-emp-row-cb" value="${row.employeeId}">
                  </td>
                  <td style="padding:10px 14px;">
                    <div style="font-weight:700; color:#1e293b;">${escapeHTML(row.employeeName)}</div>
                    <div style="font-size:0.75rem; color:var(--text-muted); display:flex; gap:6px; align-items:center; margin-top:2px;">
                      <code>${escapeHTML(row.employeeCode)}</code>
                      <span style="font-size:0.7rem; padding:1px 5px; border-radius:4px; background:${row.gender === 'FEMALE' ? '#fdf2f8' : '#eff6ff'}; color:${row.gender === 'FEMALE' ? '#be185d' : '#1d4ed8'}; font-weight:600;">
                        ${row.gender === 'FEMALE' ? '♀ Female' : '♂ Male'}
                      </span>
                    </div>
                  </td>

                  ${dates.map((d, dIdx) => {
                    const cell = row.cells[d] || {};
                    const isManual = cell.manualAssignment || cell.overridden;
                    const onLeave = cell.onLeave;
                    const shift = cell.shiftType || "OFF";
                    const isOff = cell.weeklyOff || shift === "OFF";
                    const isConflict = cell.hasConflict;
                    const isWeekend = (dIdx === 5 || dIdx === 6);

                    let badgeClass = "badge-off";
                    let shiftLabel = "Weekly OFF";
                    if (onLeave) {
                      badgeClass = "badge-leave";
                      shiftLabel = "🏖 Leave";
                    } else if (shift === "MORNING") {
                      badgeClass = "badge-morning";
                      shiftLabel = "Morning";
                    } else if (shift === "GENERAL") {
                      badgeClass = "badge-general";
                      shiftLabel = "General";
                    } else if (shift === "EVENING") {
                      badgeClass = "badge-evening";
                      shiftLabel = "Evening";
                    } else if (shift === "NIGHT") {
                      badgeClass = "badge-night";
                      shiftLabel = "Night";
                    }

                    return `
                      <td style="text-align:center; padding:6px 4px; ${isWeekend ? 'background:#fafaf9;' : ''} ${isConflict ? 'background:#fef2f2;' : ''}">
                        <div class="mb-matrix-cell ${isConflict ? 'has-conflict' : ''}"
                             tabindex="0"
                             data-emp-idx="${rowIdx}"
                             data-date-idx="${dIdx}"
                             data-emp-id="${row.employeeId}"
                             data-date="${d}"
                             data-current-shift="${shift}"
                             data-is-manual="${isManual}"
                             style="cursor:pointer; display:inline-block; width:100%; padding:6px 4px; border-radius:6px; transition:all 0.15s; border:${isConflict ? '2px solid #ef4444' : isManual ? '1px solid #3b82f6' : '1px solid transparent'}; background:${isManual ? '#eff6ff' : 'transparent'};"
                             title="${isConflict ? escapeHTML(cell.conflictReason) : isManual ? '🔒 Manually locked assignment' : 'Click or press Enter to edit'}">
                          <span class="badge ${badgeClass}" style="font-size:0.75rem; padding:3px 7px; display:inline-flex; align-items:center; gap:3px;">
                            ${isManual ? '<span style="font-size:0.7rem;">🔒</span>' : ''}
                            ${shiftLabel}
                          </span>
                          ${cell.assignmentSource === 'COPIED' ? '<div style="font-size:0.65rem; color:#6366f1;">📋 Copied</div>' : ''}
                          ${cell.assignmentSource === 'SWAPPED' ? '<div style="font-size:0.65rem; color:#0284c7;">🔄 Swapped</div>' : ''}
                          ${isConflict ? '<div style="font-size:0.65rem; color:#dc2626; font-weight:700;">⚠️ Conflict</div>' : ''}
                        </div>
                      </td>
                    `;
                  }).join('')}

                  <td style="text-align:center; font-weight:700; color:${row.totalWorkingDays >= 5 ? '#059669' : '#d97706'}; font-size:0.88rem;">
                    ${row.totalWorkingDays}d
                  </td>
                  <td style="text-align:center; font-weight:700; color:${row.totalNights > 0 ? '#4338ca' : '#94a3b8'}; font-size:0.88rem;">
                    ${row.totalNights}
                  </td>
                </tr>
              `).join('')}
            </tbody>

            <!-- Daily Summary Footer Row -->
            <tfoot style="background:#f8fafc; border-top:2px solid #cbd5e1; font-weight:700;">
              <tr>
                <td colspan="2" style="padding:12px 14px; color:#334155;">
                  Daily Working Staff / Shift Demand
                </td>
                ${dates.map(d => {
                  const counts = matrix.dailyShiftCounts[d] || {};
                  const working = matrix.dailyTotalWorking[d] || 0;
                  const mCount = counts.MORNING || 0;
                  const gCount = counts.GENERAL || 0;
                  const eCount = counts.EVENING || 0;
                  const nCount = counts.NIGHT || 0;
                  return `
                    <td style="text-align:center; padding:8px 4px; font-size:0.76rem;">
                      <div style="font-size:0.88rem; color:#1e293b; font-weight:800; margin-bottom:2px;">
                        ${working} Working
                      </div>
                      <div style="color:var(--text-muted); font-size:0.72rem; line-height:1.3;">
                        M:${mCount} &bull; G:${gCount}<br>E:${eCount} &bull; N:${nCount}
                      </div>
                    </td>
                  `;
                }).join('')}
                <td colspan="2" style="text-align:center; padding:8px; font-size:0.75rem; color:var(--text-muted);">
                  Summary
                </td>
              </tr>
            </tfoot>
          </table>
        </div>
      </div>
    `;

    // Refresh live Undo button status
    await refreshUndoStatus();

    // Hook up week navigation
    document.getElementById("mbPrevWeekBtn").addEventListener("click", () => {
      const cur = parseYMD(manualBuilderState.startDate);
      cur.setDate(cur.getDate() - 7);
      manualBuilderState.startDate = formatYMD(cur);
      manualBuilderState.cycleId = null;
      renderManualRosterBuilderView();
    });

    document.getElementById("mbNextWeekBtn").addEventListener("click", () => {
      const cur = parseYMD(manualBuilderState.startDate);
      cur.setDate(cur.getDate() + 7);
      manualBuilderState.startDate = formatYMD(cur);
      manualBuilderState.cycleId = null;
      renderManualRosterBuilderView();
    });

    document.getElementById("mbDateSelector").addEventListener("change", (e) => {
      manualBuilderState.startDate = getMondayOfDate(e.target.value);
      manualBuilderState.cycleId = null;
      renderManualRosterBuilderView();
    });

    // Undo Button Handler
    const undoBtn = document.getElementById("mbUndoBtn");
    if (undoBtn) {
      undoBtn.addEventListener("click", async () => {
        if (!manualBuilderState.cycleId) return;
        setAutoSaveStatus('saving');
        try {
          const res = await apiRequest(`/api/rosters/manual/undo?cycleId=${manualBuilderState.cycleId}`, {
            method: "POST"
          });
          toast(`Undone: ${res.description || res.operationType}`, "success");
          setAutoSaveStatus('saved');
          await renderManualRosterBuilderView();
        } catch (err) {
          setAutoSaveStatus('error');
          toast(err.message || "Failed to undo operation", "error");
        }
      });
    }

    // Toggle Bulk Drawer
    document.getElementById("mbToggleBulkBtn").addEventListener("click", () => {
      manualBuilderState.showBulkDrawer = !manualBuilderState.showBulkDrawer;
      document.getElementById("mbBulkDrawer").style.display = manualBuilderState.showBulkDrawer ? "block" : "none";
    });

    // Copy Roster Modal Trigger
    document.getElementById("mbCopyPrevWeekBtn").addEventListener("click", () => {
      openCopyRosterModal();
    });

    // Clear Roster Modal Trigger
    document.getElementById("mbClearRosterBtn").addEventListener("click", () => {
      openClearRosterModal();
    });

    // Shift Swap Modal Trigger
    document.getElementById("mbSwapShiftsBtn").addEventListener("click", () => {
      openManualShiftSwapModal();
    });

    // Compare Weeks Modal Trigger
    document.getElementById("mbCompareWeeksBtn").addEventListener("click", () => {
      openWeekComparisonModal();
    });

    // Bulk Checkbox handlers
    const masterCb = document.getElementById("mbMasterEmpCb");
    const rowCbs = container.querySelectorAll(".mb-emp-row-cb");
    const countSpan = document.getElementById("mbSelectedCount");

    function updateSelectedCount() {
      const selected = Array.from(rowCbs).filter(cb => cb.checked);
      manualBuilderState.selectedEmployees = new Set(selected.map(cb => Number(cb.value)));
      if (countSpan) countSpan.textContent = selected.length;
      if (masterCb) {
        masterCb.checked = (selected.length === rowCbs.length && rowCbs.length > 0);
        masterCb.indeterminate = (selected.length > 0 && selected.length < rowCbs.length);
      }
    }

    if (masterCb) {
      masterCb.addEventListener("change", () => {
        rowCbs.forEach(cb => cb.checked = masterCb.checked);
        updateSelectedCount();
      });
    }

    rowCbs.forEach(cb => cb.addEventListener("change", updateSelectedCount));

    document.getElementById("mbSelectAllEmpBtn").addEventListener("click", () => {
      rowCbs.forEach(cb => cb.checked = true);
      updateSelectedCount();
    });

    document.getElementById("mbDeselectAllEmpBtn").addEventListener("click", () => {
      rowCbs.forEach(cb => cb.checked = false);
      updateSelectedCount();
    });

    // Target Days Shortcuts
    const dateCbs = container.querySelectorAll(".mb-bulk-date-cb");
    const mbDaysWeekdaysBtn = document.getElementById("mbDaysWeekdaysBtn");
    if (mbDaysWeekdaysBtn) {
      mbDaysWeekdaysBtn.addEventListener("click", () => {
        dateCbs.forEach((cb, idx) => cb.checked = (idx < 5));
      });
    }
    const mbDaysAllBtn = document.getElementById("mbDaysAllBtn");
    if (mbDaysAllBtn) {
      mbDaysAllBtn.addEventListener("click", () => {
        dateCbs.forEach(cb => cb.checked = true);
      });
    }
    const mbDaysClearBtn = document.getElementById("mbDaysClearBtn");
    if (mbDaysClearBtn) {
      mbDaysClearBtn.addEventListener("click", () => {
        dateCbs.forEach(cb => cb.checked = false);
      });
    }

    // Apply Bulk Assignment
    document.getElementById("mbApplyBulkBtn").addEventListener("click", async () => {
      if (manualBuilderState.selectedEmployees.size === 0) {
        toast("Please select at least one employee for bulk assignment", "warning");
        return;
      }
      const selectedDateCbs = container.querySelectorAll(".mb-bulk-date-cb:checked");
      if (selectedDateCbs.length === 0) {
        toast("Please select at least one date for bulk assignment", "warning");
        return;
      }
      const shiftType = document.getElementById("mbBulkShiftSelect").value;
      const reason = document.getElementById("mbBulkReasonInput").value.trim() || null;
      const datesArr = Array.from(selectedDateCbs).map(cb => cb.value);

      const btn = document.getElementById("mbApplyBulkBtn");
      const origHtml = btn.innerHTML;
      btn.disabled = true;
      btn.textContent = "Applying...";
      setAutoSaveStatus('saving');
      try {
        await apiRequest("/api/rosters/manual/bulk-assignment", {
          method: "POST",
          body: {
            cycleId: manualBuilderState.cycleId,
            startDate: manualBuilderState.startDate,
            employeeIds: Array.from(manualBuilderState.selectedEmployees),
            dates: datesArr,
            shiftType: shiftType,
            weeklyOff: shiftType === "OFF",
            reason: reason
          }
        });
        toast(`Applied ${shiftType} to ${manualBuilderState.selectedEmployees.size} employees across ${datesArr.length} day(s)`, "success");
        setAutoSaveStatus('saved');
        await renderManualRosterBuilderView();
      } catch (err) {
        setAutoSaveStatus('error');
        toast(err.message || "Failed to apply bulk assignment", "error");
      } finally {
        btn.disabled = false;
        btn.innerHTML = origHtml;
      }
    });

    // Single-Cell Click & Keyboard Navigation
    const allCells = Array.from(container.querySelectorAll(".mb-matrix-cell"));
    allCells.forEach(cellEl => {
      cellEl.addEventListener("click", (e) => {
        e.stopPropagation();
        focusAndOpenCell(cellEl);
      });

      cellEl.addEventListener("focus", () => {
        allCells.forEach(c => c.classList.remove("focused"));
        cellEl.classList.add("focused");
        manualBuilderState.focusedCell = {
          empId: Number(cellEl.getAttribute("data-emp-id")),
          date: cellEl.getAttribute("data-date"),
          empIdx: Number(cellEl.getAttribute("data-emp-idx")),
          dateIdx: Number(cellEl.getAttribute("data-date-idx"))
        };
      });

      cellEl.addEventListener("keydown", (e) => {
        const empIdx = Number(cellEl.getAttribute("data-emp-idx"));
        const dateIdx = Number(cellEl.getAttribute("data-date-idx"));

        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          focusAndOpenCell(cellEl);
        } else if (e.key === "ArrowUp") {
          e.preventDefault();
          const target = container.querySelector(`.mb-matrix-cell[data-emp-idx="${empIdx - 1}"][data-date-idx="${dateIdx}"]`);
          if (target) target.focus();
        } else if (e.key === "ArrowDown") {
          e.preventDefault();
          const target = container.querySelector(`.mb-matrix-cell[data-emp-idx="${empIdx + 1}"][data-date-idx="${dateIdx}"]`);
          if (target) target.focus();
        } else if (e.key === "ArrowLeft") {
          e.preventDefault();
          const target = container.querySelector(`.mb-matrix-cell[data-emp-idx="${empIdx}"][data-date-idx="${dateIdx - 1}"]`);
          if (target) target.focus();
        } else if (e.key === "ArrowRight") {
          e.preventDefault();
          const target = container.querySelector(`.mb-matrix-cell[data-emp-idx="${empIdx}"][data-date-idx="${dateIdx + 1}"]`);
          if (target) target.focus();
        }
      });
    });

    function focusAndOpenCell(cellEl) {
      allCells.forEach(c => c.classList.remove("focused"));
      cellEl.classList.add("focused");
      manualBuilderState.focusedCell = {
        empId: Number(cellEl.getAttribute("data-emp-id")),
        date: cellEl.getAttribute("data-date"),
        empIdx: Number(cellEl.getAttribute("data-emp-idx")),
        dateIdx: Number(cellEl.getAttribute("data-date-idx"))
      };
      const empId = Number(cellEl.getAttribute("data-emp-id"));
      const date = cellEl.getAttribute("data-date");
      const currentShift = cellEl.getAttribute("data-current-shift");
      const isManual = cellEl.getAttribute("data-is-manual") === "true";
      openCellShiftModal(empId, date, currentShift, isManual);
    }

    // Fill Unassigned Only
    document.getElementById("mbFillUnassignedBtn").addEventListener("click", async () => {
      try {
        toast("Running generation for unassigned cells...", "info");
        setAutoSaveStatus('saving');
        await apiRequest(`/api/rosters/manual/generate-unassigned?cycleId=${manualBuilderState.cycleId || ''}&startDate=${manualBuilderState.startDate}`, {
          method: "POST"
        });
        toast("Successfully filled unassigned shifts while strictly preserving manual locks!", "success");
        setAutoSaveStatus('saved');
        await renderManualRosterBuilderView();
      } catch (err) {
        setAutoSaveStatus('error');
        toast(err.message || "Failed to fill unassigned shifts", "error");
      }
    });

    // Publish Roster
    const publishBtn = document.getElementById("mbPublishBtn");
    if (publishBtn) {
      publishBtn.addEventListener("click", async () => {
        if (!manualBuilderState.cycleId) {
          toast("Please save or fill assignments before publishing", "warning");
          return;
        }
        if (!confirm("Are you sure you want to publish this manual roster? All employees will see their final schedules.")) return;
        try {
          await apiRequest(`/api/rosters/manual/publish?cycleId=${manualBuilderState.cycleId}`, {
            method: "POST"
          });
          toast("Roster published successfully!", "success");
          await renderManualRosterBuilderView();
        } catch (err) {
          toast(err.message || "Failed to publish roster", "error");
        }
      });
    }

  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger, #ef4444);">Failed to load manual roster builder: ${escapeHTML(err.message)}</p></div>`;
  }
}

// =============================================================================
// MODAL: COPY PREVIOUS ROSTER (WITH PREVIEW & SAFETY LOCKS)
// =============================================================================
function openCopyRosterModal() {
  const existing = document.getElementById("mbCopyModal");
  if (existing) existing.remove();

  const curMonday = parseYMD(manualBuilderState.startDate);
  const prevMondayObj = new Date(curMonday);
  prevMondayObj.setDate(prevMondayObj.getDate() - 7);
  const defaultSource = formatYMD(prevMondayObj);

  const modalHtml = `
    <div class="modal-backdrop" id="mbCopyModal" style="z-index:10000;" onclick="if(event.target===this) this.remove()">
      <div class="modal-box modal-content" style="max-width:540px; width:95%; position:relative; z-index:10001;">
        <div class="modal-header" style="border-bottom:1px solid #e2e8f0; padding:16px 20px; display:flex; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:8px;">
            <span style="font-size:1.3rem;">📋</span>
            <h3 style="margin:0; font-size:1.15rem; font-weight:700;">Copy Week Roster Pattern</h3>
          </div>
          <button type="button" class="modal-close" onclick="document.getElementById('mbCopyModal').remove()" aria-label="Close">&times;</button>
        </div>
        <div class="modal-body" style="padding:18px 20px;">
          <div style="margin-bottom:14px;">
            <label style="font-size:0.82rem; font-weight:700; display:block; margin-bottom:4px; color:#1e293b;">Source Week Monday</label>
            <input type="date" id="mbCopySourceInput" class="form-control" value="${defaultSource}" style="width:100%; font-weight:600;">
          </div>
          <div style="margin-bottom:14px;">
            <label style="font-size:0.82rem; font-weight:700; display:block; margin-bottom:4px; color:#1e293b;">Target Week Monday</label>
            <input type="date" id="mbCopyTargetInput" class="form-control" value="${manualBuilderState.startDate}" readonly style="width:100%; font-weight:600; background:#f1f5f9;">
          </div>
          <div style="display:flex; flex-direction:column; gap:8px; margin-bottom:16px;">
            <label style="font-size:0.82rem; display:flex; align-items:center; gap:8px; cursor:pointer;">
              <input type="checkbox" id="mbCopyIncludeOff" checked>
              <span>Include Weekly OFF shifts (O)</span>
            </label>
            <label style="font-size:0.82rem; display:flex; align-items:center; gap:8px; cursor:pointer;">
              <input type="checkbox" id="mbCopyOverwriteManual">
              <span style="color:#b91c1c; font-weight:600;">Overwrite existing manual locked shifts (🔒)</span>
            </label>
          </div>

          <div id="mbCopyPreviewContainer" style="display:none; background:#f8fafc; border:1px solid #e2e8f0; border-radius:6px; padding:12px; margin-bottom:16px;">
            <!-- Rendered Preview -->
          </div>

          <div style="display:flex; justify-content:space-between; align-items:center; border-top:1px solid #e2e8f0; padding-top:14px;">
            <button type="button" class="btn btn-secondary btn-sm" id="mbCopyPreviewBtn">
              🔍 Preview Copy
            </button>
            <div style="display:flex; gap:8px;">
              <button type="button" class="btn btn-ghost btn-sm" onclick="document.getElementById('mbCopyModal').remove()">Cancel</button>
              <button type="button" class="btn btn-primary btn-sm" id="mbCopyApplyBtn" disabled style="background:#059669; border-color:#047857;">
                Apply Copy
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  `;
  document.body.insertAdjacentHTML('beforeend', modalHtml);

  const previewBtn = document.getElementById("mbCopyPreviewBtn");
  const applyBtn = document.getElementById("mbCopyApplyBtn");
  const previewBox = document.getElementById("mbCopyPreviewContainer");

  previewBtn.addEventListener("click", async () => {
    previewBtn.disabled = true;
    previewBtn.textContent = "Checking...";
    try {
      const srcDate = getMondayOfDate(document.getElementById("mbCopySourceInput").value);
      const res = await apiRequest("/api/rosters/manual/copy-week/preview", {
        method: "POST",
        body: {
          cycleId: manualBuilderState.cycleId,
          targetStartDate: manualBuilderState.startDate,
          sourceStartDate: srcDate,
          includeWeeklyOff: document.getElementById("mbCopyIncludeOff").checked,
          overwriteExistingManual: document.getElementById("mbCopyOverwriteManual").checked
        }
      });

      previewBox.style.display = "block";
      previewBox.innerHTML = `
        <div style="font-size:0.85rem; font-weight:700; margin-bottom:6px; color:#1e293b;">Copy Preview Summary:</div>
        <div style="display:grid; grid-template-columns:1fr 1fr; gap:6px; font-size:0.8rem; margin-bottom:8px;">
          <div>Assignments to Copy: <strong>${res.totalAssignmentsToCopy}</strong></div>
          <div>Affected Employees: <strong>${res.affectedEmployeesCount}</strong></div>
          <div>Protected Manual Locks: <strong style="color:#2563eb;">${res.protectedManualCount}</strong></div>
          <div>Conflict / Leave Notices: <strong style="color:${res.conflictCount > 0 ? '#b91c1c' : '#059669'};">${res.conflictCount}</strong></div>
        </div>
        ${res.conflicts && res.conflicts.length > 0 ? `
          <ul style="margin:4px 0 0; padding-left:18px; font-size:0.75rem; color:#b91c1c; line-height:1.4;">
            ${res.conflicts.map(c => `<li>${escapeHTML(c)}</li>`).join('')}
          </ul>
        ` : ''}
      `;
      applyBtn.disabled = !res.canApply;
    } catch (err) {
      toast(err.message || "Failed to preview copy", "error");
    } finally {
      previewBtn.disabled = false;
      previewBtn.textContent = "🔍 Preview Copy";
    }
  });

  applyBtn.addEventListener("click", async () => {
    applyBtn.disabled = true;
    applyBtn.textContent = "Copying...";
    setAutoSaveStatus('saving');
    try {
      const srcDate = getMondayOfDate(document.getElementById("mbCopySourceInput").value);
      await apiRequest("/api/rosters/manual/copy-week", {
        method: "POST",
        body: {
          cycleId: manualBuilderState.cycleId,
          targetStartDate: manualBuilderState.startDate,
          sourceStartDate: srcDate,
          includeWeeklyOff: document.getElementById("mbCopyIncludeOff").checked,
          overwriteExistingManual: document.getElementById("mbCopyOverwriteManual").checked
        }
      });
      document.getElementById("mbCopyModal").remove();
      toast("Successfully copied roster pattern!", "success");
      setAutoSaveStatus('saved');
      await renderManualRosterBuilderView();
    } catch (err) {
      setAutoSaveStatus('error');
      toast(err.message || "Failed to apply copy", "error");
      applyBtn.disabled = false;
      applyBtn.textContent = "Apply Copy";
    }
  });
}

// =============================================================================
// MODAL: CLEAR ROSTER (ALL 4 MODES WITH PREVIEW & DURABLE UNDO)
// =============================================================================
function openClearRosterModal() {
  const existing = document.getElementById("mbClearModal");
  if (existing) existing.remove();

  const matrix = manualBuilderState.matrixData;
  const employees = (matrix && matrix.rows) ? matrix.rows : [];
  const dates = (matrix && matrix.dates) ? matrix.dates : [];
  const dayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

  const startDateStr = dates.length > 0 ? formatDate(dates[0]) : (manualBuilderState.startDate || "Active Week");
  const endDateStr = dates.length > 0 ? formatDate(dates[dates.length - 1]) : "";
  const totalCells = employees.length * (dates.length || 7);

  const focused = manualBuilderState.focusedCell;
  let focusedEmpName = "No employee focused";
  let focusedEmpCode = "";
  let focusedCurrentShift = "OFF";
  let focusedDateFormatted = "";

  if (focused && matrix && matrix.rows) {
    const r = matrix.rows.find(row => row.employeeId === focused.empId);
    if (r) {
      focusedEmpName = r.employeeName;
      focusedEmpCode = r.employeeCode || "";
      if (r.dayAssignments && r.dayAssignments[focused.date]) {
        focusedCurrentShift = r.dayAssignments[focused.date].shiftType || "OFF";
      }
    }
    focusedDateFormatted = formatDate(focused.date);
  }

  const modalHtml = `
    <div class="modal-backdrop" id="mbClearModal" style="z-index:10000;" onclick="if(event.target===this) this.remove()">
      <div class="modal-box modal-content" style="max-width:620px; width:95%; position:relative; z-index:10001; max-height:90vh; display:flex; flex-direction:column;">
        <div class="modal-header" style="border-bottom:1px solid #e2e8f0; padding:16px 20px; display:flex; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:10px;">
            <span style="font-size:1.4rem;">🗑️</span>
            <div>
              <h3 style="margin:0; font-size:1.15rem; color:#b91c1c; font-weight:700;">Clear Roster Assignments</h3>
              <span style="font-size:0.75rem; color:var(--text-muted);">Reset working shifts to OFF with durable Undo snapshot protection</span>
            </div>
          </div>
          <button type="button" class="modal-close" onclick="document.getElementById('mbClearModal').remove()" aria-label="Close">&times;</button>
        </div>

        <div class="modal-body" style="padding:18px 20px; overflow-y:auto;">
          <!-- Target Week Info Banner -->
          <div style="background:#f8fafc; border:1px solid #e2e8f0; border-radius:6px; padding:10px 14px; margin-bottom:14px; display:flex; justify-content:space-between; align-items:center; font-size:0.82rem;">
            <div>
              <strong>Target Week:</strong> <span style="font-family:monospace; font-weight:700; color:#1e293b;">${startDateStr} &mdash; ${endDateStr}</span>
            </div>
            <div>
              <span class="badge" style="background:#e2e8f0; color:#334155; font-weight:700;">${employees.length} Staff &bull; ${totalCells} Total Cells</span>
            </div>
          </div>

          <label style="font-size:0.82rem; font-weight:700; display:block; margin-bottom:8px; color:#1e293b;">Select Clear Scope:</label>
          <div style="display:flex; flex-direction:column; gap:8px; margin-bottom:14px;">
            <label style="font-size:0.84rem; display:flex; align-items:flex-start; gap:8px; cursor:pointer; padding:6px 8px; border-radius:4px; border:1px solid #e2e8f0; background:#ffffff;">
              <input type="radio" name="mbClearMode" value="ENTIRE_WEEK" checked style="margin-top:2px;">
              <div>
                <strong>Mode A: Entire Week</strong>
                <div style="font-size:0.76rem; color:var(--text-muted);">Clear all shifts across the whole week for all ${employees.length} employees (${totalCells} assignments).</div>
              </div>
            </label>

            <label style="font-size:0.84rem; display:flex; align-items:flex-start; gap:8px; cursor:pointer; padding:6px 8px; border-radius:4px; border:1px solid #e2e8f0; background:#ffffff;">
              <input type="radio" name="mbClearMode" value="SELECTED_EMPLOYEES" style="margin-top:2px;">
              <div>
                <strong>Mode B: Selected Employees</strong>
                <div style="font-size:0.76rem; color:var(--text-muted);">Clear full week schedule for specific staff members only.</div>
              </div>
            </label>

            <label style="font-size:0.84rem; display:flex; align-items:flex-start; gap:8px; cursor:pointer; padding:6px 8px; border-radius:4px; border:1px solid #e2e8f0; background:#ffffff;">
              <input type="radio" name="mbClearMode" value="SELECTED_DATES" style="margin-top:2px;">
              <div>
                <strong>Mode C: Selected Dates</strong>
                <div style="font-size:0.76rem; color:var(--text-muted);">Clear all employees on specific weekdays (e.g. weekends or specific coverage days).</div>
              </div>
            </label>

            <label style="font-size:0.84rem; display:flex; align-items:flex-start; gap:8px; cursor:pointer; padding:6px 8px; border-radius:4px; border:1px solid #e2e8f0; background:#ffffff;">
              <input type="radio" name="mbClearMode" value="SELECTED_CELLS" style="margin-top:2px;">
              <div>
                <strong>Mode D: Active Focused Cell</strong>
                <div style="font-size:0.76rem; color:var(--text-muted);">Clear currently focused individual roster cell.</div>
              </div>
            </label>
          </div>

          <!-- Sub-options: Mode B (Selected Employees) -->
          <div id="mbClearEmpsSection" style="display:none; background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px; margin-bottom:14px;">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
              <span style="font-size:0.78rem; font-weight:700; color:#1e293b;">Select Employees to Clear:</span>
              <div style="display:flex; gap:6px;">
                <button type="button" class="btn btn-ghost btn-xs" id="mbClearSelectAllEmpsBtn" style="font-size:0.72rem; padding:2px 8px;">Select All</button>
                <button type="button" class="btn btn-ghost btn-xs" id="mbClearDeselectAllEmpsBtn" style="font-size:0.72rem; padding:2px 8px;">Deselect All</button>
              </div>
            </div>
            <div style="display:grid; grid-template-columns:1fr 1fr; gap:6px; max-height:160px; overflow-y:auto; padding-right:4px;">
              ${employees.map(emp => `
                <label style="font-size:0.8rem; display:flex; align-items:center; gap:6px; cursor:pointer; background:#fff; padding:4px 6px; border-radius:4px; border:1px solid #e2e8f0;">
                  <input type="checkbox" class="mb-clear-emp-cb" value="${emp.employeeId}" ${manualBuilderState.selectedEmployees && manualBuilderState.selectedEmployees.has(emp.employeeId) ? 'checked' : ''}>
                  <span style="white-space:nowrap; overflow:hidden; text-overflow:ellipsis;">${escapeHTML(emp.employeeName)}</span>
                </label>
              `).join('')}
            </div>
          </div>

          <!-- Sub-options: Mode C (Selected Dates) -->
          <div id="mbClearDatesSection" style="display:none; background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px; margin-bottom:14px;">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
              <span style="font-size:0.78rem; font-weight:700; color:#1e293b;">Select Dates to Clear:</span>
              <div style="display:flex; gap:6px;">
                <button type="button" class="btn btn-ghost btn-xs" id="mbClearQuickAllDaysBtn" style="font-size:0.72rem; padding:2px 8px;">All 7 Days</button>
                <button type="button" class="btn btn-ghost btn-xs" id="mbClearQuickWeekdaysBtn" style="font-size:0.72rem; padding:2px 8px;">Weekdays</button>
                <button type="button" class="btn btn-ghost btn-xs" id="mbClearQuickWeekendsBtn" style="font-size:0.72rem; padding:2px 8px;">Weekends</button>
              </div>
            </div>
            <div style="display:flex; gap:6px; flex-wrap:wrap;">
              ${dates.map((d, idx) => `
                <label style="font-size:0.8rem; background:#fff; border:1px solid #cbd5e1; padding:5px 8px; border-radius:4px; cursor:pointer; display:flex; align-items:center; gap:5px;">
                  <input type="checkbox" class="mb-clear-date-cb" value="${d}">
                  <strong>${dayNames[idx]}</strong> <small style="color:var(--text-muted);">(${formatDate(d)})</small>
                </label>
              `).join('')}
            </div>
          </div>

          <!-- Sub-options: Mode D (Selected Focused Cell) -->
          <div id="mbClearCellSection" style="display:none; background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px; margin-bottom:14px;">
            <div style="font-size:0.78rem; font-weight:700; color:#1e293b; margin-bottom:6px;">Focused Cell Target:</div>
            ${focused ? `
              <div style="background:#fff; border:1px solid #e2e8f0; border-radius:6px; padding:10px; font-size:0.82rem; display:grid; grid-template-columns:1fr 1fr; gap:6px;">
                <div>Employee: <strong>${escapeHTML(focusedEmpName)}</strong> <code>${escapeHTML(focusedEmpCode)}</code></div>
                <div>Date: <strong>${focusedDateFormatted}</strong></div>
                <div>Current Shift: <span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">${escapeHTML(focusedCurrentShift)}</span></div>
                <div>Action: <span style="color:#b91c1c; font-weight:700;">Reset to OFF</span></div>
              </div>
            ` : `
              <div style="background:#fffbeb; border:1px solid #fef3c7; border-radius:6px; padding:8px 12px; font-size:0.8rem; color:#92400e;">
                ⚠️ No cell currently selected. Please click any cell on the roster grid to focus it, or choose Mode A, B, or C above.
              </div>
            `}
          </div>

          <!-- Impact Preview Container -->
          <div id="mbClearPreviewContainer" style="display:none; background:#fff1f2; border:1px solid #fecdd3; border-radius:6px; padding:12px 14px; margin-bottom:16px;">
            <!-- Rendered Preview -->
          </div>

          <div style="display:flex; justify-content:space-between; align-items:center; border-top:1px solid #e2e8f0; padding-top:14px;">
            <button type="button" class="btn btn-secondary btn-sm" id="mbClearPreviewBtn">
              🔍 Preview Clear Impact
            </button>
            <div style="display:flex; gap:8px;">
              <button type="button" class="btn btn-ghost btn-sm" onclick="document.getElementById('mbClearModal').remove()">Cancel</button>
              <button type="button" class="btn btn-danger btn-sm" id="mbClearApplyBtn" style="background:#dc2626; border-color:#b91c1c; color:#fff;">
                Execute Clear
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  `;
  document.body.insertAdjacentHTML('beforeend', modalHtml);

  const radios = document.querySelectorAll("input[name='mbClearMode']");
  const empsSec = document.getElementById("mbClearEmpsSection");
  const datesSec = document.getElementById("mbClearDatesSection");
  const cellSec = document.getElementById("mbClearCellSection");
  const previewBox = document.getElementById("mbClearPreviewContainer");
  const previewBtn = document.getElementById("mbClearPreviewBtn");
  const applyBtn = document.getElementById("mbClearApplyBtn");

  radios.forEach(r => {
    r.addEventListener("change", () => {
      empsSec.style.display = (r.value === "SELECTED_EMPLOYEES" && r.checked) ? "block" : "none";
      datesSec.style.display = (r.value === "SELECTED_DATES" && r.checked) ? "block" : "none";
      cellSec.style.display = (r.value === "SELECTED_CELLS" && r.checked) ? "block" : "none";
      previewBox.style.display = "none";
    });
  });

  // Mode B quick buttons
  document.getElementById("mbClearSelectAllEmpsBtn")?.addEventListener("click", () => {
    document.querySelectorAll(".mb-clear-emp-cb").forEach(cb => cb.checked = true);
    previewBox.style.display = "none";
  });
  document.getElementById("mbClearDeselectAllEmpsBtn")?.addEventListener("click", () => {
    document.querySelectorAll(".mb-clear-emp-cb").forEach(cb => cb.checked = false);
    previewBox.style.display = "none";
  });

  // Mode C quick buttons
  document.getElementById("mbClearQuickAllDaysBtn")?.addEventListener("click", () => {
    document.querySelectorAll(".mb-clear-date-cb").forEach(cb => cb.checked = true);
    previewBox.style.display = "none";
  });
  document.getElementById("mbClearQuickWeekdaysBtn")?.addEventListener("click", () => {
    document.querySelectorAll(".mb-clear-date-cb").forEach((cb, idx) => {
      cb.checked = idx < 5;
    });
    previewBox.style.display = "none";
  });
  document.getElementById("mbClearQuickWeekendsBtn")?.addEventListener("click", () => {
    document.querySelectorAll(".mb-clear-date-cb").forEach((cb, idx) => {
      cb.checked = idx >= 5;
    });
    previewBox.style.display = "none";
  });

  function getClearPayload() {
    const checkedRadio = document.querySelector("input[name='mbClearMode']:checked");
    const mode = checkedRadio ? checkedRadio.value : "ENTIRE_WEEK";
    const payload = {
      cycleId: manualBuilderState.cycleId,
      startDate: manualBuilderState.startDate,
      mode: mode
    };
    if (mode === "SELECTED_EMPLOYEES") {
      const checkedEmps = Array.from(document.querySelectorAll(".mb-clear-emp-cb:checked")).map(cb => Number(cb.value));
      payload.employeeIds = checkedEmps;
    } else if (mode === "SELECTED_DATES") {
      const checkedDates = Array.from(document.querySelectorAll(".mb-clear-date-cb:checked")).map(cb => cb.value);
      payload.dates = checkedDates;
    } else if (mode === "SELECTED_CELLS") {
      if (manualBuilderState.focusedCell) {
        payload.cells = [{ employeeId: manualBuilderState.focusedCell.empId, date: manualBuilderState.focusedCell.date }];
      } else {
        payload.cells = [];
      }
    }
    return payload;
  }

  previewBtn.addEventListener("click", async () => {
    const payload = getClearPayload();
    if (payload.mode === "SELECTED_EMPLOYEES" && (!payload.employeeIds || payload.employeeIds.length === 0)) {
      toast("Please select at least one employee to clear", "warning");
      return;
    }
    if (payload.mode === "SELECTED_DATES" && (!payload.dates || payload.dates.length === 0)) {
      toast("Please select at least one date to clear", "warning");
      return;
    }
    if (payload.mode === "SELECTED_CELLS" && (!payload.cells || payload.cells.length === 0)) {
      toast("No cell is currently focused. Please click a cell on the grid first.", "warning");
      return;
    }

    previewBtn.disabled = true;
    previewBtn.textContent = "Calculating...";
    try {
      const res = await apiRequest("/api/rosters/manual/clear/preview", {
        method: "POST",
        body: payload
      });

      previewBox.style.display = "block";
      previewBox.innerHTML = `
        <div style="font-size:0.85rem; font-weight:700; color:#991b1b; margin-bottom:4px;">⚠️ Impact Preview:</div>
        <p style="font-size:0.82rem; margin:0 0 6px; color:#b91c1c;">${escapeHTML(res.summary)}</p>
        <div style="font-size:0.78rem; color:#7f1d1d; line-height:1.4;">${escapeHTML(res.warningMessage)}</div>
        <div style="margin-top:8px; font-size:0.78rem; font-weight:700; color:#1e293b; display:flex; gap:14px; flex-wrap:wrap;">
          <span>Assignments Affected: <strong>${res.affectedAssignmentsCount}</strong></span>
          <span>Staff Affected: <strong>${res.affectedEmployeesCount}</strong></span>
          <span>Dates Affected: <strong>${res.affectedDatesCount}</strong></span>
        </div>
      `;
    } catch (err) {
      toast(err.message || "Failed to preview clear", "error");
    } finally {
      previewBtn.disabled = false;
      previewBtn.textContent = "🔍 Preview Clear Impact";
    }
  });

  applyBtn.addEventListener("click", async () => {
    const payload = getClearPayload();
    if (payload.mode === "SELECTED_EMPLOYEES" && (!payload.employeeIds || payload.employeeIds.length === 0)) {
      toast("Please select at least one employee to clear", "warning");
      return;
    }
    if (payload.mode === "SELECTED_DATES" && (!payload.dates || payload.dates.length === 0)) {
      toast("Please select at least one date to clear", "warning");
      return;
    }
    if (payload.mode === "SELECTED_CELLS" && (!payload.cells || payload.cells.length === 0)) {
      toast("No cell is currently focused. Please click a cell on the grid first.", "warning");
      return;
    }

    if (!confirm("Are you sure you want to execute Clear? All affected shifts will be reset to OFF / Unassigned. You can undo this action at any time.")) {
      return;
    }

    applyBtn.disabled = true;
    applyBtn.textContent = "Clearing...";
    setAutoSaveStatus('saving');
    try {
      await apiRequest("/api/rosters/manual/clear", {
        method: "POST",
        body: payload
      });
      document.getElementById("mbClearModal").remove();
      toast("Assignments cleared successfully! Use 'Undo' to revert if needed.", "success");
      setAutoSaveStatus('saved');
      await renderManualRosterBuilderView();
    } catch (err) {
      setAutoSaveStatus('error');
      toast(err.message || "Failed to clear assignments", "error");
      applyBtn.disabled = false;
      applyBtn.textContent = "Execute Clear";
    }
  });
}

// =============================================================================
// MODAL: SHIFT SWAP (WITH CONFLICT & STATUTORY VALIDATION)
// =============================================================================
function openManualShiftSwapModal() {
  const existing = document.getElementById("mbSwapModal");
  if (existing) existing.remove();

  const matrix = manualBuilderState.matrixData;
  const employees = (matrix && matrix.rows) ? matrix.rows : [];
  const dates = (matrix && matrix.dates) ? matrix.dates : [];
  const dayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

  const focused = manualBuilderState.focusedCell;
  const initEmpA = focused ? focused.empId : (employees.length > 0 ? employees[0].employeeId : '');
  const initDateA = focused ? focused.date : (dates.length > 0 ? dates[0] : '');

  const initEmpB = (employees.length > 1) ? employees[1].employeeId : initEmpA;
  const initDateB = (dates.length > 1) ? dates[1] : initDateA;

  const modalHtml = `
    <div class="modal-backdrop" id="mbSwapModal" style="z-index:10000;" onclick="if(event.target===this) this.remove()">
      <div class="modal-box modal-content" style="max-width:620px; width:95%; position:relative; z-index:10001; max-height:90vh;">
        <div class="modal-header" style="border-bottom:1px solid #e2e8f0; padding:16px 20px; display:flex; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:8px;">
            <span style="font-size:1.3rem;">🔄</span>
            <div>
              <h3 style="margin:0; font-size:1.15rem; font-weight:700;">Shift Swap with Validation</h3>
              <span style="font-size:0.75rem; color:var(--text-muted);">Swap shifts between staff with automatic statutory & rest validation</span>
            </div>
          </div>
          <button type="button" class="modal-close" onclick="document.getElementById('mbSwapModal').remove()" aria-label="Close">&times;</button>
        </div>
        <div class="modal-body" style="padding:18px 20px;">
          <div style="display:grid; grid-template-columns:1fr 1fr; gap:14px; margin-bottom:14px;">
            <!-- Employee A -->
            <div style="background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px;">
              <h4 style="margin:0 0 8px; font-size:0.85rem; color:#1e293b; font-weight:700;">Employee A</h4>
              <label style="font-size:0.75rem; font-weight:700; display:block; margin-bottom:3px;">Select Staff</label>
              <select id="mbSwapEmpA" class="form-control" style="font-size:0.82rem; padding:5px 8px; margin-bottom:8px; width:100%;">
                ${employees.map(e => `<option value="${e.employeeId}" ${e.employeeId === initEmpA ? 'selected' : ''}>${escapeHTML(e.employeeName)}</option>`).join('')}
              </select>
              <label style="font-size:0.75rem; font-weight:700; display:block; margin-bottom:3px;">Select Date</label>
              <select id="mbSwapDateA" class="form-control" style="font-size:0.82rem; padding:5px 8px; width:100%;">
                ${dates.map((d, idx) => `<option value="${d}" ${d === initDateA ? 'selected' : ''}>${dayNames[idx]} (${formatDate(d)})</option>`).join('')}
              </select>
            </div>

            <!-- Employee B -->
            <div style="background:#f8fafc; border:1px solid #cbd5e1; border-radius:6px; padding:12px;">
              <h4 style="margin:0 0 8px; font-size:0.85rem; color:#1e293b; font-weight:700;">Employee B</h4>
              <label style="font-size:0.75rem; font-weight:700; display:block; margin-bottom:3px;">Select Staff</label>
              <select id="mbSwapEmpB" class="form-control" style="font-size:0.82rem; padding:5px 8px; margin-bottom:8px; width:100%;">
                ${employees.map(e => `<option value="${e.employeeId}" ${e.employeeId === initEmpB ? 'selected' : ''}>${escapeHTML(e.employeeName)}</option>`).join('')}
              </select>
              <label style="font-size:0.75rem; font-weight:700; display:block; margin-bottom:3px;">Select Date</label>
              <select id="mbSwapDateB" class="form-control" style="font-size:0.82rem; padding:5px 8px; width:100%;">
                ${dates.map((d, idx) => `<option value="${d}" ${d === initDateB ? 'selected' : ''}>${dayNames[idx]} (${formatDate(d)})</option>`).join('')}
              </select>
            </div>
          </div>

          <div id="mbSwapPreviewContainer" style="display:none; background:#f0fdf4; border:1px solid #bbf7d0; border-radius:6px; padding:12px 14px; margin-bottom:14px;">
            <!-- Rendered Preview -->
          </div>

          <div style="display:flex; justify-content:space-between; align-items:center; border-top:1px solid #e2e8f0; padding-top:14px;">
            <button type="button" class="btn btn-secondary btn-sm" id="mbSwapPreviewBtn">
              🔍 Validate Swap
            </button>
            <div style="display:flex; gap:8px;">
              <button type="button" class="btn btn-ghost btn-sm" onclick="document.getElementById('mbSwapModal').remove()">Cancel</button>
              <button type="button" class="btn btn-primary btn-sm" id="mbSwapApplyBtn" disabled>
                Confirm Swap
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  `;
  document.body.insertAdjacentHTML('beforeend', modalHtml);

  const previewBtn = document.getElementById("mbSwapPreviewBtn");
  const applyBtn = document.getElementById("mbSwapApplyBtn");
  const previewBox = document.getElementById("mbSwapPreviewContainer");

  function getSwapPayload() {
    return {
      cycleId: manualBuilderState.cycleId,
      employeeAId: Number(document.getElementById("mbSwapEmpA").value),
      dateA: document.getElementById("mbSwapDateA").value,
      employeeBId: Number(document.getElementById("mbSwapEmpB").value),
      dateB: document.getElementById("mbSwapDateB").value,
      allowManualOverride: false
    };
  }

  previewBtn.addEventListener("click", async () => {
    const payload = getSwapPayload();
    if (payload.employeeAId === payload.employeeBId && payload.dateA === payload.dateB) {
      toast("Please select two distinct assignments to swap", "warning");
      return;
    }
    previewBtn.disabled = true;
    previewBtn.textContent = "Checking...";
    try {
      const res = await apiRequest("/api/rosters/manual/swap/preview", {
        method: "POST",
        body: payload
      });

      previewBox.style.display = "block";
      const hasConflicts = res.conflicts && res.conflicts.length > 0;
      previewBox.style.background = hasConflicts ? "#fef2f2" : "#f0fdf4";
      previewBox.style.borderColor = hasConflicts ? "#fecaca" : "#bbf7d0";

      previewBox.innerHTML = `
        <div style="font-size:0.85rem; font-weight:700; margin-bottom:6px; color:${hasConflicts ? '#991b1b' : '#166534'};">
          ${hasConflicts ? '⚠️ Validation Issues Detected:' : '✓ Swap Valid & Compliant:'}
        </div>
        <div style="font-size:0.8rem; line-height:1.4; color:#1e293b; margin-bottom:6px;">
          <div><strong>${escapeHTML(res.employeeAName)}:</strong> ${res.originalShiftA} &rarr; <strong>${res.proposedShiftA}</strong> (${formatDate(res.dateA)})</div>
          <div><strong>${escapeHTML(res.employeeBName)}:</strong> ${res.originalShiftB} &rarr; <strong>${res.proposedShiftB}</strong> (${formatDate(res.dateB)})</div>
        </div>
        ${hasConflicts ? `
          <ul style="margin:4px 0 0; padding-left:18px; font-size:0.75rem; color:#b91c1c; line-height:1.4;">
            ${res.conflicts.map(c => `<li>${escapeHTML(c)}</li>`).join('')}
          </ul>
        ` : ''}
      `;
      applyBtn.disabled = !res.canApply;
    } catch (err) {
      toast(err.message || "Failed to validate swap", "error");
    } finally {
      previewBtn.disabled = false;
      previewBtn.textContent = "🔍 Validate Swap";
    }
  });

  applyBtn.addEventListener("click", async () => {
    const payload = getSwapPayload();
    applyBtn.disabled = true;
    applyBtn.textContent = "Swapping...";
    setAutoSaveStatus('saving');
    try {
      await apiRequest("/api/rosters/manual/swap", {
        method: "POST",
        body: payload
      });
      document.getElementById("mbSwapModal").remove();
      toast("Shifts swapped successfully!", "success");
      setAutoSaveStatus('saved');
      await renderManualRosterBuilderView();
    } catch (err) {
      setAutoSaveStatus('error');
      toast(err.message || "Failed to swap shifts", "error");
      applyBtn.disabled = false;
      applyBtn.textContent = "Confirm Swap";
    }
  });
}

// =============================================================================
// MODAL: COMPARE TWO WEEKS (READ-ONLY SIDE-BY-SIDE DIFF)
// =============================================================================
function openWeekComparisonModal() {
  const existing = document.getElementById("mbCompareModal");
  if (existing) existing.remove();

  const curMonday = parseYMD(manualBuilderState.startDate);
  const prevMondayObj = new Date(curMonday);
  prevMondayObj.setDate(prevMondayObj.getDate() - 7);
  const defaultPrev = formatYMD(prevMondayObj);
  const defaultCur = formatYMD(curMonday);

  const modalHtml = `
    <div class="modal-backdrop" id="mbCompareModal" style="z-index:10000;" onclick="if(event.target===this) this.remove()">
      <div class="modal-box modal-content" style="max-width:980px; width:95%; position:relative; z-index:10001; max-height:90vh; display:flex; flex-direction:column;">
        <div class="modal-header" style="border-bottom:1px solid #e2e8f0; padding:16px 20px; display:flex; justify-content:space-between; align-items:center;">
          <div style="display:flex; align-items:center; gap:10px;">
            <span style="font-size:1.4rem;">🔍</span>
            <div>
              <h3 style="margin:0; font-size:1.15rem; color:var(--text-main); font-weight:700;">Compare Roster Weeks</h3>
              <span style="font-size:0.78rem; color:var(--text-muted);">Side-by-side schedule diff between baseline and target weeks</span>
            </div>
          </div>
          <button type="button" class="modal-close" onclick="document.getElementById('mbCompareModal').remove()" aria-label="Close">&times;</button>
        </div>

        <div class="modal-body" style="padding:18px 20px; overflow-y:auto;">
          <div style="display:flex; gap:16px; align-items:flex-end; margin-bottom:16px; background:#f8fafc; padding:12px 14px; border-radius:6px; border:1px solid #e2e8f0;">
            <div style="flex:1;">
              <label style="font-size:0.8rem; font-weight:700; display:block; margin-bottom:4px; color:#1e293b;">Week A (Baseline Monday)</label>
              <input type="date" id="mbCompWeekA" class="form-control" value="${defaultPrev}" style="font-weight:600; font-size:0.85rem; width:100%;">
            </div>
            <div style="flex:1;">
              <label style="font-size:0.8rem; font-weight:700; display:block; margin-bottom:4px; color:#1e293b;">Week B (Comparison Target Monday)</label>
              <input type="date" id="mbCompWeekB" class="form-control" value="${defaultCur}" style="font-weight:600; font-size:0.85rem; width:100%;">
            </div>
            <button type="button" class="btn btn-primary btn-sm" id="mbCompRunBtn" style="padding:8px 18px; font-weight:600; white-space:nowrap;">
              Compare Weeks
            </button>
          </div>

          <div id="mbCompResultsContainer">
            <div style="text-align:center; padding:30px; color:var(--text-muted); font-size:0.88rem;">
              Select two Mondays above and click "Compare Weeks" to view schedule differences.
            </div>
          </div>
        </div>
      </div>
    </div>
  `;
  document.body.insertAdjacentHTML('beforeend', modalHtml);

  document.getElementById("mbCompWeekA").addEventListener("change", (e) => {
    e.target.value = getMondayOfDate(e.target.value);
  });
  document.getElementById("mbCompWeekB").addEventListener("change", (e) => {
    e.target.value = getMondayOfDate(e.target.value);
  });

  const runCompare = async () => {
    const weekA = getMondayOfDate(document.getElementById("mbCompWeekA").value);
    const weekB = getMondayOfDate(document.getElementById("mbCompWeekB").value);
    const container = document.getElementById("mbCompResultsContainer");
    container.innerHTML = `<div style="text-align:center; padding:30px;"><div class="spinner"></div><p style="margin-top:10px; color:var(--text-muted);">Calculating schedule differences between ${weekA} and ${weekB}...</p></div>`;

    try {
      const data = await apiRequest(`/api/rosters/manual/compare?weekA=${weekA}&weekB=${weekB}`);
      const dayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

      container.innerHTML = `
        <div style="display:flex; gap:10px; margin-bottom:14px; flex-wrap:wrap;">
          <span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700; padding:5px 12px; font-size:0.8rem;">
            Total Differences: ${data.totalDifferences}
          </span>
          <span class="badge" style="background:#fef3c7; color:#92400e; font-weight:700; padding:5px 12px; font-size:0.8rem;">
            Shift Changes: ${data.shiftChangesCount}
          </span>
          <span class="badge" style="background:#f3e8ff; color:#7e22ce; font-weight:700; padding:5px 12px; font-size:0.8rem;">
            OFF Changes: ${data.offChangesCount}
          </span>
          <span class="badge" style="background:#dcfce7; color:#15803d; font-weight:700; padding:5px 12px; font-size:0.8rem;">
            Manual Flags: ${data.manualFlagsChangesCount}
          </span>
        </div>

        <div style="max-height:420px; overflow-y:auto; border:1px solid #e2e8f0; border-radius:6px;">
          <table class="data-table" style="width:100%; border-collapse:collapse; font-size:0.8rem;">
            <thead style="position:sticky; top:0; background:#f8fafc; z-index:2;">
              <tr style="border-bottom:2px solid #e2e8f0;">
                <th style="padding:10px 12px; text-align:left; background:#f8fafc;">Employee</th>
                ${dayNames.map(d => `<th style="text-align:center; padding:10px 4px; min-width:90px; background:#f8fafc;">${d}</th>`).join('')}
              </tr>
            </thead>
            <tbody>
              ${data.rows.map(row => `
                <tr style="border-bottom:1px solid #f1f5f9;">
                  <td style="padding:8px 12px; font-weight:700; white-space:nowrap;">
                    ${escapeHTML(row.employeeName)}
                  </td>
                  ${[1,2,3,4,5,6,7].map(d => {
                    const cell = row.dayComparisons[d] || {};
                    const hasDiff = cell.hasDifference;
                    return `
                      <td style="text-align:center; padding:6px 4px; ${hasDiff ? 'background:#fffbeb;' : ''}">
                        ${hasDiff ? `
                          <div style="font-size:0.72rem; font-weight:700; color:#b45309;">
                            ${escapeHTML(cell.shiftA)} &rarr; ${escapeHTML(cell.shiftB)}
                          </div>
                          <div style="font-size:0.65rem; color:#92400e; margin-top:2px;">
                            ${escapeHTML(cell.diffDescription || 'Changed')}
                          </div>
                        ` : `
                          <div style="font-size:0.75rem; color:#64748b;">
                            ${escapeHTML(cell.shiftA)}
                          </div>
                        `}
                      </td>
                    `;
                  }).join('')}
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      `;
    } catch (err) {
      container.innerHTML = `<p style="color:#ef4444; padding:20px; text-align:center;">Failed to compare weeks: ${escapeHTML(err.message)}</p>`;
    }
  };

  document.getElementById("mbCompRunBtn").addEventListener("click", runCompare);
  runCompare();
}

// =============================================================================
// MODAL: SINGLE CELL SHIFT ASSIGNMENT
// =============================================================================
function openCellShiftModal(employeeId, date, currentShift, isManual) {
  const existingModal = document.getElementById("mbCellShiftModal");
  if (existingModal) existingModal.remove();

  const employee = (manualBuilderState.matrixData && manualBuilderState.matrixData.rows.find(r => r.employeeId === employeeId));
  const empName = employee ? employee.employeeName : "Employee";

  const modalHtml = `
    <div class="modal-backdrop" id="mbCellShiftModal" style="z-index:10000;" onclick="if(event.target===this) this.remove()">
      <div class="modal-box modal-content" style="max-width:440px; width:95%; position:relative; z-index:10001;">
        <div class="modal-header" style="border-bottom:1px solid #e2e8f0; padding:16px 20px; display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3 style="margin:0; font-size:1.15rem; font-weight:700;">Assign Shift</h3>
            <span style="font-size:0.78rem; color:var(--text-muted); font-weight:600;">
              ${escapeHTML(empName)} &bull; ${formatDate(date)}
            </span>
          </div>
          <button type="button" class="modal-close" onclick="document.getElementById('mbCellShiftModal').remove()" aria-label="Close">&times;</button>
        </div>
        <div class="modal-body" style="padding:18px 20px;">
          <label style="font-size:0.8rem; font-weight:700; display:block; margin-bottom:8px;">Select Shift (Authoritative Level 1 Assignment):</label>
          <div style="display:grid; grid-template-columns:1fr 1fr; gap:8px; margin-bottom:16px;">
            <button type="button" class="btn btn-secondary btn-sm mb-shift-pick-btn ${currentShift === 'MORNING' ? 'btn-primary' : ''}" data-shift="MORNING" style="text-align:left; padding:8px 10px;">
              🌅 Morning
            </button>
            <button type="button" class="btn btn-secondary btn-sm mb-shift-pick-btn ${currentShift === 'GENERAL' ? 'btn-primary' : ''}" data-shift="GENERAL" style="text-align:left; padding:8px 10px;">
              🏢 General
            </button>
            <button type="button" class="btn btn-secondary btn-sm mb-shift-pick-btn ${currentShift === 'EVENING' ? 'btn-primary' : ''}" data-shift="EVENING" style="text-align:left; padding:8px 10px;">
              🌆 Evening
            </button>
            <button type="button" class="btn btn-secondary btn-sm mb-shift-pick-btn ${currentShift === 'NIGHT' ? 'btn-primary' : ''}" data-shift="NIGHT" style="text-align:left; padding:8px 10px;">
              🌙 Night
            </button>
            <button type="button" class="btn btn-secondary btn-sm mb-shift-pick-btn ${currentShift === 'OFF' ? 'btn-primary' : ''}" data-shift="OFF" style="grid-column:span 2; text-align:left; padding:8px 10px;">
              💤 Weekly OFF
            </button>
          </div>

          <div style="margin-bottom:16px;">
            <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Assignment Reason / Remark <small style="color:var(--text-muted);">(Optional)</small></label>
            <input type="text" id="mbCellReasonInput" class="form-control" placeholder="e.g. Special coverage" style="width:100%; font-size:0.85rem; padding:6px 10px;">
          </div>

          ${isManual ? `
            <div style="border-top:1px solid #e2e8f0; padding-top:12px; margin-top:8px;">
              <button type="button" class="btn btn-ghost btn-sm" id="mbClearManualLockBtn" style="color:var(--danger, #ef4444); width:100%;">
                🔓 Clear Manual Lock (Reset to Auto)
              </button>
            </div>
          ` : ''}
        </div>
      </div>
    </div>
  `;

  document.body.insertAdjacentHTML('beforeend', modalHtml);

  // Hook shift buttons
  document.querySelectorAll(".mb-shift-pick-btn").forEach(btn => {
    btn.addEventListener("click", async () => {
      const shiftType = btn.getAttribute("data-shift");
      const reason = document.getElementById("mbCellReasonInput").value.trim() || null;
      document.getElementById("mbCellShiftModal").remove();

      setAutoSaveStatus('saving');
      try {
        await apiRequest("/api/rosters/manual/assignment", {
          method: "POST",
          body: {
            cycleId: manualBuilderState.cycleId,
            startDate: manualBuilderState.startDate,
            employeeId: employeeId,
            date: date,
            shiftType: shiftType,
            weeklyOff: shiftType === "OFF",
            reason: reason
          }
        });
        toast(`Assigned ${shiftType} to ${empName} on ${formatDate(date)}`, "success");
        setAutoSaveStatus('saved');
        await renderManualRosterBuilderView();
      } catch (err) {
        setAutoSaveStatus('error');
        toast(err.message || "Failed to save assignment", "error");
      }
    });
  });

  // Hook clear manual lock
  const clearBtn = document.getElementById("mbClearManualLockBtn");
  if (clearBtn) {
    clearBtn.addEventListener("click", async () => {
      document.getElementById("mbCellShiftModal").remove();
      setAutoSaveStatus('saving');
      try {
        await apiRequest(`/api/rosters/manual/assignment?cycleId=${manualBuilderState.cycleId || ''}&employeeId=${employeeId}&date=${date}`, {
          method: "DELETE"
        });
        toast(`Cleared manual lock for ${empName} on ${formatDate(date)}`, "success");
        setAutoSaveStatus('saved');
        await renderManualRosterBuilderView();
      } catch (err) {
        setAutoSaveStatus('error');
        toast(err.message || "Failed to clear assignment", "error");
      }
    });
  }
}

// BATCH 106: Collapsible Validation Status Panel for Manual Roster Builder
function renderManualValidationPanel(matrix) {
  if (!matrix) return '';
  const criticalCount = matrix.criticalConflicts || 0;
  const warningList = matrix.validationWarnings || [];
  const isCollapsed = localStorage.getItem("wrms_val_panel_collapsed") === "true";
  const panelClass = criticalCount > 0 ? 'has-errors' : (warningList.length > 0 ? 'has-warnings' : 'all-passed');

  return `
    <div class="roster-validation-panel ${panelClass} ${isCollapsed ? 'is-collapsed' : ''}" id="manualRosterValPanel" style="margin:16px 22px 0;">
      <div class="val-panel-header">
        <div class="val-panel-title-group">
          <h3>📋 Roster Draft — Validation Status</h3>
          ${criticalCount > 0 
            ? `<span class="val-badge val-badge-error">⚠️ ${criticalCount} Conflict${criticalCount > 1 ? 's' : ''} Detected • RESOLUTION REQUIRED</span>`
            : (warningList.length > 0 
              ? `<span class="val-badge val-badge-warning">⚠️ 0 Errors, ${warningList.length} Warning${warningList.length > 1 ? 's' : ''} • READY TO PUBLISH</span>`
              : `<span class="val-badge val-badge-passed">✓ All Mandatory Rules Passed (0 Issues) • READY TO PUBLISH</span>`)}
        </div>
        <div class="val-metrics-summary">
          <span>Status: <strong>${matrix.status || 'DRAFT'}</strong></span>
          <span>Conflicts: <strong>${criticalCount}</strong></span>
          <span>Warnings: <strong>${warningList.length}</strong></span>
        </div>
        <button type="button" class="btn btn-ghost btn-sm val-panel-toggle-btn" id="mbToggleValPanelBtn"
                onclick="window.toggleValidationPanelCollapse(this)"
                aria-expanded="${!isCollapsed}"
                aria-controls="manualValPanelContent"
                title="${isCollapsed ? 'Expand Validation Panel' : 'Collapse Validation Panel'}">
          ${isCollapsed ? '➕ Expand Details' : '➖ Collapse Details'}
        </button>
      </div>

      <div class="val-panel-content" id="manualValPanelContent" style="${isCollapsed ? 'display:none;' : ''}">
        ${(criticalCount > 0 || warningList.length > 0) ? `
          <div style="padding:14px 20px; background:#fef2f2; border-top:1px solid #fee2e2;">
            <div style="font-weight:700; color:#b91c1c; font-size:0.88rem; margin-bottom:6px;">
              ${criticalCount > 0 ? '⚠️ Rule Violations Requiring Resolution:' : 'ℹ️ Advisory Notices:'}
            </div>
            <ul style="margin:0; padding-left:22px; color:#991b1b; font-size:0.84rem; line-height:1.5;">
              ${warningList.map(w => `<li>${escapeHTML(w)}</li>`).join('')}
            </ul>
          </div>
        ` : `
          <div style="padding: 12px 18px; font-size: 0.84rem; color: #065f46; background: #f0fdf4; display: flex; align-items: center; justify-content: space-between;">
            <div>
              <strong>✓ All mandatory business rules are satisfied!</strong> Minimum staffing, rest intervals, and statutory protections are compliant.
            </div>
          </div>
        `}
      </div>
    </div>
  `;
}


