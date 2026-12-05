/* ==========================================================================
   ENTERPRISE FEATURES MODULE (WRMS Enterprise v2.0)
   1. Roster Analytics Dashboard
   2. Smart Roster Conflict Detector / Validator
   3. Employee Availability & Shift Preference
   4. Shift Handover Management
   5. Employee Workload Analytics
   6. Export Center (PDF / Excel / CSV)
   7. Roster Version History & Version Comparison
   8. Advanced Notification Integrations
   ========================================================================== */

// Shift helper functions (safe fallback)
if (typeof window.formatShiftName !== "function") {
  window.formatShiftName = function(shift) {
    if (!shift || shift === "-" || shift === "null") return null;
    const s = String(shift).trim();
    if (s.includes(",")) {
      return s.split(",")
        .map(part => window.formatShiftName(part.trim()))
        .filter(Boolean)
        .join(" → ");
    }
    const upper = s.toUpperCase();
    if (upper === "MORNING") return "Morning";
    if (upper === "GENERAL") return "General";
    if (upper === "EVENING") return "Evening";
    if (upper === "NIGHT") return "Night";
    return shift;
  };
}
if (typeof window.formatShiftBadgeClass !== "function") {
  window.formatShiftBadgeClass = function(shift) {
    if (!shift) return "general";
    const s = String(shift).trim();
    if (s.includes(",")) {
      const first = s.split(",")[0].trim().toUpperCase();
      return window.formatShiftBadgeClass(first);
    }
    const upper = s.toUpperCase();
    if (upper === "MORNING") return "morning";
    if (upper === "GENERAL") return "general";
    if (upper === "EVENING") return "evening";
    if (upper === "NIGHT") return "night";
    return "general";
  };
}

// --- 1. ROSTER ANALYTICS DASHBOARD ---
async function renderAnalyticsView() {
  const container = dom.views.analytics;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading enterprise roster analytics...</p></div>`;

  try {
    const data = await apiRequest("/api/admin/analytics");
    const summary = data.summary || {};
    const shifts = data.shiftDistribution || [];
    const coverage = data.dayCoverages || [];
    const topWorkloads = data.topWorkloadEmployees || [];

    const totalDuty = (summary.morningShifts || 0) + (summary.generalShifts || 0) + (summary.eveningShifts || 0) + (summary.nightShifts || 0);

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Roster Analytics & Intelligence</h2>
          <p class="text-muted">Real-time duty distribution, shift balance metrics, and daily coverage heatmaps</p>
        </div>
        <div class="header-actions">
          <button class="btn btn-secondary btn-sm" onclick="renderAnalyticsView()">
            ${WRMS_ICONS.refresh}
            <span>Refresh Analytics</span>
          </button>
        </div>
      </div>

      <!-- KPI Summary Cards -->
      <div class="metric-cards-grid" style="margin-bottom:24px;">
        <div class="metric-card">
          <div class="metric-icon" style="background:#e0f2fe; color:#0284c7;">${WRMS_ICONS.analytics}</div>
          <div class="metric-details">
            <span class="metric-label">Total Assigned Duties</span>
            <strong class="metric-value">${summary.totalAssignments || 0}</strong>
            <small class="text-muted">${totalDuty} active shift duties</small>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#dcfce7; color:#16a34a;">${WRMS_ICONS.shifts}</div>
          <div class="metric-details">
            <span class="metric-label">Shift Balance Score</span>
            <strong class="metric-value">${summary.shiftBalanceScore || 100}%</strong>
            <small class="text-muted">Duty fairness index</small>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fef3c7; color:#d97706;">${WRMS_ICONS.holidays}</div>
          <div class="metric-details">
            <span class="metric-label">Weekly Offs & Leaves</span>
            <strong class="metric-value">${(summary.weeklyOffs || 0) + (summary.leaves || 0)}</strong>
            <small class="text-muted">${summary.weeklyOffs || 0} OFFs &bull; ${summary.leaves || 0} Leaves</small>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#ede9fe; color:#7c3aed;">${WRMS_ICONS.shifts}</div>
          <div class="metric-details">
            <span class="metric-label">Total Rest Interval</span>
            <strong class="metric-value">${summary.totalRestHours || 0} hrs</strong>
            <small class="text-muted">12h rest interval compliant</small>
          </div>
        </div>
      </div>

      <!-- 2-Column Section: Distribution & Daily Coverage -->
      <div style="display:grid; grid-template-columns: 1fr 1.3fr; gap:20px; margin-bottom:24px;">
        
        <!-- Shift Distribution Breakdown Card -->
        <div class="card">
          <div class="card-header">
            <h3>Shift Distribution Breakdown</h3>
          </div>
          <div class="card-body" style="padding:16px 20px;">
            ${shifts.map(s => {
              const pct = s.percentage || 0;
              let barColor = "var(--primary)";
              if (s.shiftType === "MORNING") barColor = "#0284c7";
              else if (s.shiftType === "GENERAL") barColor = "#0d9488";
              else if (s.shiftType === "EVENING") barColor = "#f59e0b";
              else if (s.shiftType === "NIGHT") barColor = "#6366f1";
              else if (s.shiftType === "OFF") barColor = "#64748b";
              else if (s.shiftType === "LEAVE") barColor = "#ef4444";

              return `
                <div style="margin-bottom:14px;">
                  <div style="display:flex; justify-content:space-between; font-size:0.84rem; font-weight:600; margin-bottom:4px;">
                    <span>${escapeHTML(s.shiftName)} (${s.shiftType})</span>
                    <span>${s.count} (${pct}%)</span>
                  </div>
                  <div style="background:#f1f5f9; height:8px; border-radius:4px; overflow:hidden;">
                    <div style="background:${barColor}; width:${pct}%; height:100%; border-radius:4px; transition:width 0.5s;"></div>
                  </div>
                </div>
              `;
            }).join("")}
          </div>
        </div>

        <!-- Daily Shift Coverage Grid Card -->
        <div class="card">
          <div class="card-header">
            <h3>Daily Shift Coverage Breakdown</h3>
          </div>
          <div class="card-body" style="padding:0; overflow-x:auto;">
            <table class="data-table">
              <thead>
                <tr>
                  <th>Date</th>
                  <th>Day</th>
                  <th style="color:#0284c7;">Morning</th>
                  <th style="color:#0d9488;">General</th>
                  <th style="color:#f59e0b;">Evening</th>
                  <th style="color:#6366f1;">Night</th>
                  <th>OFF / Leave</th>
                  <th>Total Active</th>
                </tr>
              </thead>
              <tbody>
                ${coverage.length === 0 ? `<tr><td colspan="8" class="text-center text-muted">No cycle data</td></tr>` : 
                  coverage.map(c => `
                    <tr>
                      <td><strong>${formatDate(c.date)}</strong></td>
                      <td>${escapeHTML(c.dayOfWeek)}</td>
                      <td style="font-weight:700; color:#0284c7;">${c.morningCount}</td>
                      <td style="font-weight:700; color:#0d9488;">${c.generalCount}</td>
                      <td style="font-weight:700; color:#f59e0b;">${c.eveningCount}</td>
                      <td style="font-weight:700; color:#6366f1;">${c.nightCount}</td>
                      <td>${c.offCount + c.leaveCount}</td>
                      <td><span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">${c.totalAssigned} on duty</span></td>
                    </tr>
                  `).join("")}
              </tbody>
            </table>
          </div>
        </div>

      </div>

      <!-- Top Workload Employees Table -->
      <div class="card">
        <div class="card-header">
          <h3>Workforce Workload Distribution (Top Active Employees)</h3>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Employee Code</th>
                <th>Employee Name</th>
                <th>Designation</th>
                <th>Total Working Hours</th>
                <th>Night Shifts</th>
                <th>Consecutive Days</th>
                <th>Workload Score</th>
                <th>Rating</th>
              </tr>
            </thead>
            <tbody>
              ${topWorkloads.length === 0 ? `<tr><td colspan="8" class="text-center text-muted">No employee workload data available</td></tr>` :
                topWorkloads.map(w => `
                  <tr>
                    <td><strong>${escapeHTML(w.employeeCode)}</strong></td>
                    <td>${escapeHTML(w.employeeName)}</td>
                    <td>${escapeHTML(w.designation || "-")}</td>
                    <td><strong>${w.totalWorkingHours} hrs</strong></td>
                    <td>${w.nightShiftsCount}</td>
                    <td>${w.consecutiveWorkingDays} days</td>
                    <td><strong>${w.workloadScore} / 100</strong></td>
                    <td><span class="workload-score-badge workload-${w.workloadRating}">${w.workloadRating}</span></td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">⚠️ ️ï¸ Error loading analytics: ${escapeHTML(err.message)}</div></div>`;
  }
}


// --- 2. SMART ROSTER CONFLICT DETECTOR / VALIDATOR ---
async function renderValidationView() {
  const container = dom.views.validation;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Auditing active roster for conflict violations...</p></div>`;

  try {
    let cycles = [];
    try {
      cycles = await apiRequest("/api/rosters/cycles");
    } catch (_) {}

    const selectedCycle = state.selectedValidationCycleId || (cycles.length > 0 ? cycles[0].id : null);

    let res;
    if (selectedCycle) {
      res = await apiRequest(`/api/admin/validation/cycle/${selectedCycle}`);
    } else {
      res = await apiRequest("/api/admin/validation/active");
    }

    const summary = res.summary || {};
    const findings = res.findings || [];
    const isCompliant = res.compliant;

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Smart Roster Conflict Detector & Validator</h2>
          <p class="text-muted">Automated rule verification: 12h rest interval, female evening/night protections, leave synchronization & fair rotation</p>
        </div>
        <div class="header-actions" style="display:flex; align-items:center; gap:10px;">
          ${cycles.length > 0 ? `
            <select id="validationCycleSelect" class="form-control-sm" style="padding:6px 12px; border-radius:var(--radius-sm); border:1px solid var(--border-light);">
              ${cycles.map(c => `
                <option value="${c.id}" ${c.id == selectedCycle ? 'selected' : ''}>
                  Cycle #${c.id} (${formatDate(c.startDate)} - ${formatDate(c.endDate)}) [${c.status}]
                </option>
              `).join("")}
            </select>
          ` : ''}
          <button class="btn btn-primary btn-sm" onclick="triggerValidationAudit()">
            ${WRMS_ICONS.refresh}
            <span>Re-Run Audit</span>
          </button>
        </div>
      </div>

      <!-- Audit Status Banner -->
      <div class="alert-info-box" style="background:${isCompliant ? '#dcfce7' : '#fee2e2'}; border-color:${isCompliant ? '#86efac' : '#fca5a5'}; color:${isCompliant ? '#14532d' : '#7f1d1d'}; margin-bottom:20px; display:flex; align-items:center; justify-content:space-between;">
        <div>
          <strong style="font-size:1.05rem;">${isCompliant ? 'Roster 100% Valid & Safe' : 'Rule Violations or Warnings Detected'}</strong>
          <p style="margin-top:4px; font-size:0.86rem; margin-bottom:0;">
            ${isCompliant ? 'All mandatory safety constraints, rest intervals, and statutory gender protections are fully satisfied.' : 'Action required: Review findings below before publishing or locking this schedule.'}
          </p>
        </div>
        <div style="display:flex; align-items:center;">${isCompliant ? WRMS_ICONS.check : WRMS_ICONS.alert}</div>
      </div>

      <!-- Summary KPI Bar -->
      <div class="validation-kpi-bar">
        <div class="validation-card">
          <div class="metric-icon" style="background:#e0f2fe; color:#0284c7;">${WRMS_ICONS.validation}</div>
          <div>
            <span class="text-muted" style="font-size:0.8rem; font-weight:700;">TOTAL RULES AUDITED</span>
            <h3 style="margin:2px 0 0;">${summary.totalRulesChecked || 13} Rules</h3>
          </div>
        </div>
        <div class="validation-card">
          <div class="metric-icon validation-badge-pass">${WRMS_ICONS.check}</div>
          <div>
            <span class="text-muted" style="font-size:0.8rem; font-weight:700;">PASSED RULES</span>
            <h3 style="margin:2px 0 0; color:#166534;">${summary.passedRules || 0}</h3>
          </div>
        </div>
        <div class="validation-card">
          <div class="metric-icon validation-badge-warning">${WRMS_ICONS.alert}</div>
          <div>
            <span class="text-muted" style="font-size:0.8rem; font-weight:700;">WARNINGS</span>
            <h3 style="margin:2px 0 0; color:#854d0e;">${summary.warningCount || 0}</h3>
          </div>
        </div>
        <div class="validation-card">
          <div class="metric-icon validation-badge-error">${WRMS_ICONS.alert}</div>
          <div>
            <span class="text-muted" style="font-size:0.8rem; font-weight:700;">HARD ERRORS</span>
            <h3 style="margin:2px 0 0; color:#991b1b;">${summary.errorCount || 0}</h3>
          </div>
        </div>
      </div>

      <!-- Findings List Card -->
      <div class="card">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <h3>Detailed Audit Findings (${findings.length})</h3>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Severity</th>
                <th>Rule ID</th>
                <th>Rule Name</th>
                <th>Employee</th>
                <th>Affected Date</th>
                <th>Shift / Context</th>
                <th>Description & Recommendation</th>
              </tr>
            </thead>
            <tbody>
              ${findings.length === 0 ? `
                <tr>
                  <td colspan="7" class="text-center" style="padding:32px 16px;">
                    <div style="display:flex; justify-content:center; margin-bottom:8px;">${WRMS_ICONS.check}</div>
                    <strong>Zero Conflict Violations!</strong>
                    <p class="text-muted" style="font-size:0.84rem;">No rest violations, leave clashes, or statutory restrictions breached.</p>
                  </td>
                </tr>
              ` : findings.map(f => `
                <tr>
                  <td><span class="severity-tag severity-${f.severity}">${f.severity}</span></td>
                  <td><code>${escapeHTML(f.ruleId)}</code></td>
                  <td><strong>${escapeHTML(f.ruleName)}</strong></td>
                  <td>${f.employeeCode ? `${escapeHTML(f.employeeName)} (<code>${escapeHTML(f.employeeCode)}</code>)` : '<span class="text-muted">Global / Shift</span>'}</td>
                  <td>${f.affectedDate ? formatDate(f.affectedDate) : '<span class="text-muted">Cycle-wide</span>'}</td>
                  <td>${f.shiftType ? `<span class="badge" style="background:#e0f2fe; color:#0369a1;">${f.shiftType}</span>` : '-'}</td>
                  <td style="max-width:350px;">
                    <div style="font-size:0.86rem; color:var(--text-main);">${escapeHTML(f.description)}</div>
                    ${f.recommendation ? `<div style="font-size:0.78rem; color:var(--primary); margin-top:2px;"><strong>Fix:</strong> ${escapeHTML(f.recommendation)}</div>` : ''}
                  </td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;

    const cycleSelect = document.getElementById("validationCycleSelect");
    if (cycleSelect) {
      cycleSelect.addEventListener("change", (e) => {
        state.selectedValidationCycleId = e.target.value;
        renderValidationView();
      });
    }
  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">⚠️ ️ Error running validator: ${escapeHTML(err.message)}</div></div>`;
  }
}

function triggerValidationAudit() {
  const cycleSelect = document.getElementById("validationCycleSelect");
  if (cycleSelect) {
    state.selectedValidationCycleId = cycleSelect.value;
  }
  renderValidationView();
  toast("Roster validation audit completed!", "success");
}


/// --- 3. EMPLOYEE AVAILABILITY & SHIFT PREFERENCES (ADMIN VIEW - BATCH 81 PLANNING CENTER) ---
let currentPlanningWeekMonday = null;
let currentPlanningSearchQuery = "";
let currentPlanningFilterStatus = "ALL";

function shiftDateByDays(dateStr, dayOffset) {
  const parts = dateStr.split("-");
  const dt = new Date(parseInt(parts[0], 10), parseInt(parts[1], 10) - 1, parseInt(parts[2], 10));
  dt.setDate(dt.getDate() + dayOffset);
  const year = dt.getFullYear();
  const month = String(dt.getMonth() + 1).padStart(2, "0");
  const date = String(dt.getDate()).padStart(2, "0");
  return `${year}-${month}-${date}`;
}

function getShiftLetter(shiftType) {
  if (!shiftType) return "-";
  switch (shiftType) {
    case "MORNING": return "M";
    case "GENERAL": return "G";
    case "EVENING": return "E";
    case "NIGHT": return "N";
    case "OFF": return "OFF";
    default: return String(shiftType).substring(0, 1);
  }
}

async function renderAdminPreferencesView() {
  const container = dom.views.adminPreferences;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift preference planning center...</p></div>`;

  try {
    if (!currentPlanningWeekMonday) {
      currentPlanningWeekMonday = getMondayOfWeekDateStr(new Date());
    }

    const weekDates = [];
    const dayNames = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
    for (let i = 0; i < 7; i++) {
      const dStr = shiftDateByDays(currentPlanningWeekMonday, i);
      weekDates.push({ dateStr: dStr, dayName: dayNames[i] });
    }
    const weekStart = weekDates[0].dateStr;
    const weekEnd = weekDates[6].dateStr;

    const [list, periodDateList, allDateList, employees, weeklySummary] = await Promise.all([
      apiRequest("/api/admin/preferences").catch(() => []),
      apiRequest(`/api/admin/preferences/date-specific?startDate=${weekStart}&endDate=${weekEnd}`).catch(() => []),
      apiRequest("/api/admin/preferences/date-specific").catch(() => []),
      (state.employees && state.employees.length > 0) ? Promise.resolve(state.employees) : apiRequest("/api/employees").catch(() => []),
      apiRequest(`/api/admin/reports/weekly-work-summary?weekStart=${weekStart}`).catch(() => null)
    ]);

    if (employees && employees.length > 0) {
      state.employees = employees;
    }

    const activeEmployees = (state.employees || []).filter(e => e.active !== false);

    // Build lookup maps
    const datePrefMap = {};
    (periodDateList || []).forEach(dp => {
      if (dp.employeeId && dp.preferenceDate) {
        datePrefMap[`${dp.employeeId}_${dp.preferenceDate}`] = dp;
      }
    });

    const dailyRecordMap = {};
    if (weeklySummary && Array.isArray(weeklySummary.employeeSummaries)) {
      weeklySummary.employeeSummaries.forEach(s => {
        if (Array.isArray(s.dailyRecords)) {
          s.dailyRecords.forEach(r => {
            dailyRecordMap[`${s.employeeId}_${r.date}`] = r;
          });
        }
      });
    }

    // Filter employees for planning table
    const q = (currentPlanningSearchQuery || "").trim().toLowerCase();
    const filteredEmployees = activeEmployees.filter(e => {
      const fullName = `${e.firstName} ${e.lastName || ''}`.toLowerCase();
      const code = (e.employeeCode || '').toLowerCase();
      const matchesSearch = !q || fullName.includes(q) || code.includes(q);
      if (!matchesSearch) return false;

      if (currentPlanningFilterStatus === "WITH_PREF") {
        return weekDates.some(w => !!datePrefMap[`${e.id}_${w.dateStr}`]);
      } else if (currentPlanningFilterStatus === "WITHOUT_PREF") {
        return !weekDates.some(w => !!datePrefMap[`${e.id}_${w.dateStr}`]);
      } else if (currentPlanningFilterStatus === "CONFLICT") {
        return weekDates.some(w => {
          const p = datePrefMap[`${e.id}_${w.dateStr}`];
          return p && p.status === "CONFLICT";
        });
      }
      return true;
    });

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Employee Shift Preferences & Availability</h2>
          <p class="text-muted">Configure workforce shift availability & date preferences. Future automatic roster generation respects these preferences while strictly enforcing safety rules.</p>
        </div>
        <div class="header-actions" style="display:flex; gap:8px;">
          <button type="button" class="btn btn-secondary btn-sm" id="adminBulkDatePrefBtn" style="font-weight:600;">
            👥 Bulk Date Preference
          </button>
          <button type="button" class="btn btn-secondary btn-sm" onclick="renderAdminPreferencesView()">
            <span>🔄 Refresh</span>
          </button>
        </div>
      </div>

      <!-- SECTION 1: WEEKLY SHIFT PREFERENCE PLANNING CENTER (BATCH 81) -->
      <div class="card" style="margin-bottom:24px; border-top:4px solid var(--primary, #2563eb);">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px;">
          <div>
            <h3 style="margin:0; font-size:1.05rem;">📅 Shift Preference Planning Center</h3>
            <span style="font-size:0.78rem; color:var(--text-muted);">
              Interactive weekly calendar view for employee shift preference planning & conflict visibility. Click any cell to configure.
            </span>
          </div>
          <!-- Week Navigation -->
          <div style="display:flex; align-items:center; gap:6px;">
            <button type="button" class="btn btn-secondary btn-sm" id="planningPrevWeekBtn" title="Previous Week" style="padding:5px 10px;">◀ Prev Week</button>
            <button type="button" class="btn btn-secondary btn-sm" id="planningCurrentWeekBtn" title="Current Week" style="padding:5px 10px;">Current Week</button>
            <button type="button" class="btn btn-secondary btn-sm" id="planningNextWeekBtn" title="Next Week" style="padding:5px 10px;">Next Week ▶</button>
            <span style="font-weight:700; font-size:0.86rem; margin-left:6px; color:var(--text-main); white-space:nowrap;">
              ${formatDate(weekStart)} – ${formatDate(weekEnd)}
            </span>
          </div>
        </div>
        <div class="card-body" style="padding:16px 20px;">
          <!-- Search & Filter Controls -->
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px; margin-bottom:14px;">
            <div style="display:flex; align-items:center; gap:10px; flex:1; max-width:400px;">
              <input type="text" id="adminPlanningSearchInput" class="form-control" placeholder="Search employee by name or code..." value="${escapeHTML(currentPlanningSearchQuery)}" style="padding:7px 12px; font-size:0.85rem; width:100%;">
            </div>
            <div style="display:flex; align-items:center; gap:8px;">
              <label style="font-size:0.8rem; font-weight:600; margin:0;">Filter Preferences:</label>
              <select id="adminPlanningFilterSelect" class="form-control" style="padding:6px 10px; font-size:0.85rem;">
                <option value="ALL" ${currentPlanningFilterStatus === 'ALL' ? 'selected' : ''}>All Employees (${activeEmployees.length})</option>
                <option value="WITH_PREF" ${currentPlanningFilterStatus === 'WITH_PREF' ? 'selected' : ''}>With Date Preference</option>
                <option value="WITHOUT_PREF" ${currentPlanningFilterStatus === 'WITHOUT_PREF' ? 'selected' : ''}>Without Date Preference</option>
                <option value="CONFLICT" ${currentPlanningFilterStatus === 'CONFLICT' ? 'selected' : ''}>Conflicts</option>
              </select>
            </div>
          </div>

          <!-- Legend Bar -->
          <div style="display:flex; flex-wrap:wrap; gap:12px; align-items:center; margin-bottom:14px; font-size:0.78rem; background:var(--bg-subtle, #f8fafc); padding:8px 14px; border-radius:6px; border:1px solid var(--border-color, #e2e8f0);">
            <div><span class="badge" style="background:#8b5cf6; color:#fff; font-weight:700;">M★</span> Date Preference</div>
            <div><span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:700; border:1px solid #f87171;">M★ ⚠</span> Conflict</div>
            <div><span class="badge" style="background:#e0f2fe; color:#0369a1;">G / M / E / N</span> Scheduled Duty</div>
            <div><span class="badge" style="background:#dcfce7; color:#166534;">OFF</span> Weekly Off</div>
            <div><span class="badge" style="background:#fee2e2; color:#991b1b;">LEAVE</span> Approved Leave</div>
            <div><span class="badge" style="background:#fef3c7; color:#92400e;">HOLIDAY</span> Official Holiday</div>
            <div style="color:var(--text-muted); margin-left:auto;"><em>Tip: Click any cell to view or modify date preference</em></div>
          </div>

          <!-- Weekly Table with isolated horizontal scroll wrapper -->
          <div class="table-wrap" style="overflow-x:auto;">
            <table class="data-table" style="font-size:0.88rem; width:100%; min-width:760px;">
              <thead>
                <tr>
                  <th style="min-width:180px;">Employee</th>
                  ${weekDates.map(w => `
                    <th style="text-align:center; min-width:85px;">
                      ${w.dayName}<br>
                      <small style="font-weight:normal; color:var(--text-muted); font-size:0.75rem;">${formatDate(w.dateStr)}</small>
                    </th>
                  `).join('')}
                  <th style="text-align:center; min-width:100px;">Week Status</th>
                </tr>
              </thead>
              <tbody>
                ${filteredEmployees.length === 0 ? `
                  <tr>
                    <td colspan="9" class="text-center text-muted" style="padding:28px;">
                      No employees match the current search / filter criteria.
                    </td>
                  </tr>
                ` : filteredEmployees.map(e => {
                  let prefCountInWeek = 0;
                  let conflictCountInWeek = 0;
                  weekDates.forEach(w => {
                    const p = datePrefMap[`${e.id}_${w.dateStr}`];
                    if (p) {
                      prefCountInWeek++;
                      if (p.status === 'CONFLICT') conflictCountInWeek++;
                    }
                  });

                  return `
                    <tr>
                      <td>
                        <strong>${escapeHTML(e.firstName + ' ' + (e.lastName || ''))}</strong>
                        <br><small class="text-muted"><code>${escapeHTML(e.employeeCode)}</code> &bull; ${escapeHTML(e.gender || '')}</small>
                      </td>
                      ${weekDates.map(w => {
                        const dp = datePrefMap[`${e.id}_${w.dateStr}`];
                        const rec = dailyRecordMap[`${e.id}_${w.dateStr}`];

                        let cellContent = '';
                        if (dp) {
                          const letter = getShiftLetter(dp.shiftType);
                          if (dp.status === 'CONFLICT') {
                            cellContent = `<span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:700; border:1px solid #f87171;" title="Preference: ${dp.shiftType} (⚠ Conflict: ${escapeHTML(dp.conflictReason || 'Constraint detected')})">${letter}★ ⚠</span>`;
                          } else {
                            cellContent = `<span class="badge" style="background:#8b5cf6; color:#ffffff; font-weight:700;" title="Date Preference: ${dp.shiftType} (${escapeHTML(dp.reason || 'Configured')})">${letter}★</span>`;
                          }
                        } else if (rec) {
                          if (rec.status === 'LEAVE') {
                            cellContent = `<span class="badge" style="background:#fee2e2; color:#991b1b; font-size:0.75rem;" title="Approved Leave">LEAVE</span>`;
                          } else if (rec.status === 'HOLIDAY') {
                            cellContent = `<span class="badge" style="background:#fef3c7; color:#92400e; font-size:0.75rem;" title="Official Holiday">HOLIDAY</span>`;
                          } else if (rec.status === 'WEEKLY_OFF') {
                            cellContent = `<span class="badge" style="background:#dcfce7; color:#166534; font-size:0.75rem;" title="Scheduled Weekly OFF">OFF</span>`;
                          } else if (rec.status === 'WORKED' && rec.shiftType) {
                            cellContent = `<span class="badge" style="background:#e0f2fe; color:#0369a1; font-size:0.78rem;" title="Scheduled Shift: ${rec.shiftType}">${getShiftLetter(rec.shiftType)}</span>`;
                          } else {
                            cellContent = `<span class="text-muted" style="font-size:1.1rem; opacity:0.4;">&plus;</span>`;
                          }
                        } else {
                          cellContent = `<span class="text-muted" style="font-size:1.1rem; opacity:0.4;">&plus;</span>`;
                        }

                        return `
                          <td class="planning-cell" data-emp-id="${e.id}" data-date="${w.dateStr}" style="text-align:center; padding:10px 4px; cursor:pointer;" title="Click to view/set shift preference">
                            ${cellContent}
                          </td>
                        `;
                      }).join('')}
                      <td style="text-align:center;">
                        ${prefCountInWeek > 0 ? (
                          conflictCountInWeek > 0 ?
                            `<span class="badge" style="background:#fef2f2; color:#991b1b; font-weight:700;">${prefCountInWeek} Pref (${conflictCountInWeek} ⚠)</span>` :
                            `<span class="badge" style="background:#f3e8ff; color:#6b21a8; font-weight:700;">${prefCountInWeek} Set ★</span>`
                        ) : `<span class="text-muted" style="font-size:0.8rem;">Standard</span>`}
                      </td>
                    </tr>
                  `;
                }).join('')}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <!-- SECTION 2: CONFIGURED DATE-SPECIFIC PREFERENCES (BATCH 80 & 81) -->
      <div class="card" style="border-left:4px solid var(--accent, #8b5cf6); margin-bottom:24px;">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px;">
          <div>
            <h3 style="margin:0; font-size:1.05rem;">📅 Date-Specific Shift Preferences</h3>
            <span style="font-size:0.78rem; color:var(--text-muted);">Quick-add preferences for specific dates or inspect all active date-specific assignments.</span>
          </div>
        </div>
        <div class="card-body" style="padding:20px;">
          <!-- Single Date Preference Form (Preserved) -->
          <form id="adminSingleDatePrefForm" style="display:grid; grid-template-columns:repeat(auto-fit, minmax(180px, 1fr)) auto; gap:12px; align-items:end; background:var(--bg-subtle, #f8fafc); padding:16px; border-radius:6px; border:1px solid var(--border-color, #e2e8f0); margin-bottom:20px;">
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Employee <span class="req">*</span></label>
              <select id="adminSinglePrefEmpSelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem;">
                <option value="">Select Employee...</option>
                ${activeEmployees.map(e => `<option value="${e.id}">${escapeHTML(e.employeeCode)} - ${escapeHTML(e.firstName + ' ' + (e.lastName || ''))}</option>`).join('')}
              </select>
            </div>
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Date <span class="req">*</span></label>
              <input type="date" id="adminSinglePrefDateInput" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem;">
            </div>
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Preferred Shift <span class="req">*</span></label>
              <select id="adminSinglePrefShiftSelect" class="form-control" required style="width:100%; padding:7px 10px; font-size:0.88rem;">
                <option value="MORNING">Morning (07:00 – 15:30)</option>
                <option value="GENERAL">General (09:30 – 18:00)</option>
                <option value="EVENING">Evening (14:00 – 22:30)</option>
                <option value="NIGHT">Night (22:00 – 07:00)</option>
              </select>
            </div>
            <div>
              <label style="font-size:0.8rem; font-weight:600; display:block; margin-bottom:4px;">Reason <small style="color:var(--text-muted); font-weight:normal;">(Optional)</small></label>
              <input type="text" id="adminSinglePrefReasonInput" class="form-control" placeholder="Optional remark" style="width:100%; padding:7px 10px; font-size:0.88rem;">
            </div>
            <div>
              <button type="submit" class="btn btn-primary btn-sm" id="adminSingleSaveDatePrefBtn" style="padding:8px 18px; white-space:nowrap;">
                + Add Date Preference
              </button>
            </div>
          </form>

          <!-- Table of Saved Date Preferences with Status column (Batch 81) -->
          <div style="font-weight:600; font-size:0.9rem; margin-bottom:10px; color:var(--text-main);">Configured Date-Specific Preferences (${(allDateList || []).length})</div>
          <div class="table-wrap">
            <table class="data-table" style="font-size:0.88rem;">
              <thead>
                <tr>
                  <th>Employee</th>
                  <th>Date</th>
                  <th>Shift</th>
                  <th>Status</th>
                  <th>Reason</th>
                  <th>Configured By</th>
                  <th style="text-align:right;">Actions</th>
                </tr>
              </thead>
              <tbody id="adminDatePrefTableBody">
                ${(!allDateList || allDateList.length === 0) ? `
                  <tr>
                    <td colspan="7" class="text-center text-muted" style="padding:24px;">No date-specific shift preferences configured yet.</td>
                  </tr>
                ` : allDateList.map(dp => `
                  <tr>
                    <td><strong>${escapeHTML(dp.employeeName || '')}</strong> <small class="text-muted">(${escapeHTML(dp.employeeCode || '')})</small></td>
                    <td style="font-weight:600;">${formatDate(dp.preferenceDate)}</td>
                    <td><span class="badge ${formatShiftBadgeClass(dp.shiftType)}">${escapeHTML(formatShiftName(dp.shiftType))}</span></td>
                    <td>
                      ${dp.status === 'CONFLICT' ? `
                        <span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:700; border:1px solid #f87171;" title="${escapeHTML(dp.conflictReason || 'Rule conflict')}">
                          ⚠ Conflict
                        </span>
                      ` : `
                        <span class="badge" style="background:#dcfce7; color:#166534; font-weight:700;">
                          ✓ Valid
                        </span>
                      `}
                    </td>
                    <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(dp.reason || '-')}</td>
                    <td style="color:var(--text-muted); font-size:0.82rem;">${escapeHTML(dp.createdBy || 'Admin')}</td>
                    <td style="text-align:right;">
                      <button type="button" class="btn btn-ghost btn-xs" data-delete-admin-date-pref="${dp.id}" style="color:var(--danger, #ef4444); padding:3px 8px;">
                        &times; Remove
                      </button>
                    </td>
                  </tr>
                `).join('')}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <!-- SECTION 3: GENERAL EMPLOYEE SHIFT PREFERENCES (Preserved BATCH 76) -->
      <div class="card" style="margin-bottom:24px;">
        <div class="card-header">
          <h3>General Shift Preferences</h3>
          <span style="font-size:0.78rem; color:var(--text-muted);">Ongoing recurring shift priorities and weekly off preferences</span>
        </div>
        <div class="card-body" style="padding:0;">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr>
                  <th>ID</th>
                  <th>Employee</th>
                  <th>Preferred Shifts</th>
                  <th>Avoid Shifts</th>
                  <th>Preferred OFF Days</th>
                  <th>Preferred Work Days</th>
                  <th>Constraints / Reason</th>
                  <th>Status</th>
                  <th>Actions</th>
                </tr>
              </thead>
              <tbody>
                ${list.length === 0 ? `<tr><td colspan="9" class="text-center text-muted" style="padding:32px;">No employee preferences submitted yet</td></tr>` :
                  list.map(p => `
                    <tr>
                      <td>#${p.id}</td>
                      <td><strong>${escapeHTML(p.employeeName)}</strong><br><small class="text-muted">${escapeHTML(p.employeeCode)}</small></td>
                      <td>${escapeHTML(p.preferredShiftTypes || p.preferredShifts || "-")}</td>
                      <td>${escapeHTML(p.avoidShiftTypes || p.avoidShifts || "-")}</td>
                      <td>${escapeHTML(p.preferredOffDays || "-")}</td>
                      <td>${escapeHTML(p.preferredWorkingDays || "-")}</td>
                      <td style="max-width:200px; font-size:0.82rem;">${escapeHTML(p.temporaryRestrictions || p.temporaryConstraints || "-")}</td>
                      <td>
                        <span class="badge" style="background:${p.status === 'APPROVED' ? '#dcfce7' : p.status === 'REJECTED' ? '#fee2e2' : '#fef9c3'}; color:${p.status === 'APPROVED' ? '#166534' : p.status === 'REJECTED' ? '#991b1b' : '#854d0e'};">
                          ${p.status}
                        </span>
                      </td>
                      <td>
                        ${p.status === 'PENDING' ? `
                          <div style="display:flex; gap:6px;">
                            <button class="btn btn-primary btn-xs" onclick="openAdminPrefDecisionModal(${p.id}, 'APPROVED', '${escapeHTML(p.employeeName)}')">Approve</button>
                            <button class="btn btn-danger btn-xs" onclick="openAdminPrefDecisionModal(${p.id}, 'REJECTED', '${escapeHTML(p.employeeName)}')">Reject</button>
                          </div>
                        ` : `<small class="text-muted">${formatDate(p.reviewedAt)}</small>`}
                      </td>
                    </tr>
                  `).join("")}
              </tbody>
            </table>
          </div>
        </div>
      </div>
    `;

    // 1. Week Navigation Listeners
    document.getElementById("planningPrevWeekBtn")?.addEventListener("click", () => {
      currentPlanningWeekMonday = shiftMondayByWeeks(currentPlanningWeekMonday, -1);
      renderAdminPreferencesView();
    });

    document.getElementById("planningCurrentWeekBtn")?.addEventListener("click", () => {
      currentPlanningWeekMonday = getMondayOfWeekDateStr(new Date());
      renderAdminPreferencesView();
    });

    document.getElementById("planningNextWeekBtn")?.addEventListener("click", () => {
      currentPlanningWeekMonday = shiftMondayByWeeks(currentPlanningWeekMonday, 1);
      renderAdminPreferencesView();
    });

    // 2. Search & Filter Listeners
    const searchInput = document.getElementById("adminPlanningSearchInput");
    if (searchInput) {
      searchInput.addEventListener("input", (e) => {
        currentPlanningSearchQuery = e.target.value;
        renderAdminPreferencesView();
      });
    }

    const filterSelect = document.getElementById("adminPlanningFilterSelect");
    if (filterSelect) {
      filterSelect.addEventListener("change", (e) => {
        currentPlanningFilterStatus = e.target.value;
        renderAdminPreferencesView();
      });
    }

    // 3. Cell click listener
    container.querySelectorAll(".planning-cell").forEach(cell => {
      cell.addEventListener("click", () => {
        const empId = cell.getAttribute("data-emp-id");
        const dateStr = cell.getAttribute("data-date");
        openCellDatePrefModal(empId, dateStr, activeEmployees, datePrefMap, dailyRecordMap);
      });
    });

    // 4. Single form listener
    const singleForm = document.getElementById("adminSingleDatePrefForm");
    if (singleForm) {
      singleForm.addEventListener("submit", async (e) => {
        e.preventDefault();
        const empId = document.getElementById("adminSinglePrefEmpSelect").value;
        const dateVal = document.getElementById("adminSinglePrefDateInput").value;
        const shiftVal = document.getElementById("adminSinglePrefShiftSelect").value;
        const reasonVal = document.getElementById("adminSinglePrefReasonInput").value;
        const saveBtn = document.getElementById("adminSingleSaveDatePrefBtn");
        if (!empId || !dateVal || !shiftVal) return;

        try {
          if (saveBtn) {
            saveBtn.disabled = true;
            saveBtn.textContent = "Saving...";
          }
          await apiRequest("/api/admin/preferences/date-specific", {
            method: "POST",
            body: {
              employeeId: Number(empId),
              preferenceDate: dateVal,
              shiftType: shiftVal,
              reason: reasonVal || null
            }
          });
          toast("Date-specific preference saved successfully", "success");
          renderAdminPreferencesView();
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

    // 5. Bulk modal trigger
    const bulkBtn = document.getElementById("adminBulkDatePrefBtn");
    if (bulkBtn) {
      bulkBtn.addEventListener("click", () => {
        openBulkDateShiftPrefModal(activeEmployees, renderAdminPreferencesView);
      });
    }

    // 6. Delete buttons
    container.querySelectorAll("[data-delete-admin-date-pref]").forEach(btn => {
      btn.addEventListener("click", async () => {
        const id = btn.getAttribute("data-delete-admin-date-pref");
        try {
          btn.disabled = true;
          await apiRequest(`/api/admin/preferences/date-specific/${id}`, { method: "DELETE" });
          toast("Date-specific preference removed", "success");
          renderAdminPreferencesView();
        } catch (err) {
          toast(err.message || "Failed to delete date preference", "error");
          btn.disabled = false;
        }
      });
    });

  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">⚠️ Error loading preferences: ${escapeHTML(err.message)}</div></div>`;
  }
}

function openCellDatePrefModal(empId, dateStr, activeEmployees, datePrefMap, dailyRecordMap) {
  const modal = document.getElementById("cellDatePrefModal");
  if (!modal) return;

  const emp = (activeEmployees || []).find(e => String(e.id) === String(empId));
  if (!emp) return;

  const existingPref = datePrefMap ? datePrefMap[`${empId}_${dateStr}`] : null;
  const rec = dailyRecordMap ? dailyRecordMap[`${empId}_${dateStr}`] : null;

  document.getElementById("cellPrefEmpName").textContent = `${emp.firstName} ${emp.lastName || ''} (${emp.employeeCode})`;
  document.getElementById("cellPrefDateDisplay").textContent = `${formatDate(dateStr)} (${formatDayOfWeekName(dateStr)})`;
  
  const dutyBadge = document.getElementById("cellPrefCurrentDuty");
  if (dutyBadge) {
    if (rec && rec.status === 'LEAVE') {
      dutyBadge.className = "badge";
      dutyBadge.style.cssText = "background:#fee2e2; color:#991b1b;";
      dutyBadge.textContent = "APPROVED LEAVE";
    } else if (rec && rec.status === 'HOLIDAY') {
      dutyBadge.className = "badge";
      dutyBadge.style.cssText = "background:#fef3c7; color:#92400e;";
      dutyBadge.textContent = "OFFICIAL HOLIDAY";
    } else if (rec && rec.status === 'WEEKLY_OFF') {
      dutyBadge.className = "badge";
      dutyBadge.style.cssText = "background:#dcfce7; color:#166534;";
      dutyBadge.textContent = "WEEKLY OFF";
    } else if (rec && rec.shiftName) {
      dutyBadge.className = "badge";
      dutyBadge.style.cssText = "background:#e0f2fe; color:#0369a1;";
      dutyBadge.textContent = rec.shiftName;
    } else {
      dutyBadge.className = "badge";
      dutyBadge.style.cssText = "background:#f1f5f9; color:#475569;";
      dutyBadge.textContent = "Not Yet Scheduled";
    }
  }

  document.getElementById("cellPrefEmpId").value = empId;
  document.getElementById("cellPrefDateInput").value = dateStr;
  document.getElementById("cellPrefExistingId").value = existingPref ? existingPref.id : "";

  const shiftSelect = document.getElementById("cellPrefShiftSelect");
  if (shiftSelect) {
    shiftSelect.value = existingPref ? existingPref.shiftType : "MORNING";
  }

  const reasonInput = document.getElementById("cellPrefReasonInput");
  if (reasonInput) {
    reasonInput.value = existingPref ? (existingPref.reason || "") : "";
  }

  const removeBtn = document.getElementById("cellPrefRemoveBtn");
  if (removeBtn) {
    removeBtn.style.display = existingPref ? "inline-block" : "none";
    removeBtn.onclick = async () => {
      if (!existingPref) return;
      try {
        removeBtn.disabled = true;
        await apiRequest(`/api/admin/preferences/date-specific/${existingPref.id}`, { method: "DELETE" });
        toast("Date-specific preference removed", "success");
        modal.classList.add("hidden");
        renderAdminPreferencesView();
      } catch (err) {
        toast(err.message || "Failed to remove preference", "error");
        removeBtn.disabled = false;
      }
    };
  }

  // Live rule preview updater
  async function updatePreview() {
    const shiftVal = shiftSelect ? shiftSelect.value : "MORNING";
    const statusBadge = document.getElementById("cellPrefPreviewStatusBadge");
    const previewBody = document.getElementById("cellPrefPreviewBody");
    const previewCard = document.getElementById("cellPrefPreviewCard");
    if (!statusBadge || !previewBody || !previewCard) return;

    try {
      const p = await apiRequest(`/api/admin/preferences/date-specific/preview?employeeId=${empId}&date=${dateStr}&shiftType=${shiftVal}`);
      if (p.status === "VALID") {
        statusBadge.className = "badge";
        statusBadge.style.cssText = "background:#dcfce7; color:#166534; font-weight:700;";
        statusBadge.textContent = "✓ Valid";
        previewCard.style.cssText = "border-radius:6px; padding:12px 14px; background:#f0fdf4; border:1px solid #bbf7d0; font-size:0.84rem;";
        previewBody.innerHTML = `
          <div><strong>Requested Preference:</strong> ${escapeHTML(p.requestedShift)}</div>
          <div><strong>Expected Final Shift:</strong> ${escapeHTML(p.expectedFinalShift)}</div>
          <div style="margin-top:4px; color:var(--text-secondary);">${escapeHTML(p.reason)}</div>
        `;
      } else {
        statusBadge.className = "badge";
        statusBadge.style.cssText = "background:#fee2e2; color:#991b1b; font-weight:700;";
        statusBadge.textContent = "⚠ Conflict detected";
        previewCard.style.cssText = "border-radius:6px; padding:12px 14px; background:#fef2f2; border:1px solid #fecaca; font-size:0.84rem;";
        previewBody.innerHTML = `
          <div><strong>Requested Preference:</strong> ${escapeHTML(p.requestedShift)}</div>
          <div><strong>Expected Final Roster:</strong> ${escapeHTML(p.expectedFinalShift)}</div>
          <div style="margin-top:4px; color:#b91c1c; font-weight:500;">${escapeHTML(p.reason)}</div>
          <small style="display:block; margin-top:4px; color:var(--text-muted);">Final roster will continue following authoritative business rules.</small>
        `;
      }
    } catch (e) {
      statusBadge.textContent = "Preview Offline";
      previewBody.textContent = "Rule preview could not be evaluated.";
    }
  }

  if (shiftSelect) {
    shiftSelect.onchange = updatePreview;
  }
  updatePreview();

  modal.classList.remove("hidden");

  const form = document.getElementById("cellDatePrefForm");
  if (form) {
    form.onsubmit = async (e) => {
      e.preventDefault();
      const saveBtn = document.getElementById("saveCellDatePrefBtn");
      const shiftVal = shiftSelect.value;
      const reasonVal = reasonInput.value;

      try {
        if (saveBtn) {
          saveBtn.disabled = true;
          saveBtn.textContent = "Saving...";
        }
        await apiRequest("/api/admin/preferences/date-specific", {
          method: "POST",
          body: {
            employeeId: Number(empId),
            preferenceDate: dateStr,
            shiftType: shiftVal,
            reason: reasonVal || null
          }
        });
        toast("Date-specific preference saved successfully", "success");
        modal.classList.add("hidden");
        renderAdminPreferencesView();
      } catch (err) {
        toast(err.message || "Failed to save preference", "error");
      } finally {
        if (saveBtn) {
          saveBtn.disabled = false;
          saveBtn.textContent = "Save Preference";
        }
      }
    };
  }
}

function formatDayOfWeekName(dateStr) {
  try {
    const parts = dateStr.split("-");
    const dt = new Date(parseInt(parts[0], 10), parseInt(parts[1], 10) - 1, parseInt(parts[2], 10));
    const days = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
    return days[dt.getDay()];
  } catch (e) {
    return "";
  }
}

function openBulkDateShiftPrefModal(activeEmployees, onDoneCallback) {
  const modal = document.getElementById("bulkDateShiftPrefModal");
  if (!modal) return;

  const empListContainer = document.getElementById("bulkPrefEmployeeList");
  if (empListContainer) {
    const emps = activeEmployees || (state.employees || []).filter(e => e.active !== false);
    empListContainer.innerHTML = emps.map(e => `
      <label style="display:flex; align-items:center; gap:8px; font-size:0.85rem; padding:4px 6px; cursor:pointer;">
        <input type="checkbox" class="bulk-emp-checkbox" value="${e.id}" checked>
        <span><strong>${escapeHTML(e.employeeCode)}</strong> &bull; ${escapeHTML(e.firstName + ' ' + (e.lastName || ''))}</span>
      </label>
    `).join('');
  }

  const selectAllBtn = document.getElementById("bulkPrefSelectAllBtn");
  if (selectAllBtn) {
    selectAllBtn.onclick = () => {
      const boxes = modal.querySelectorAll(".bulk-emp-checkbox");
      const allChecked = Array.from(boxes).every(b => b.checked);
      boxes.forEach(b => b.checked = !allChecked);
      selectAllBtn.textContent = allChecked ? "Select All" : "Deselect All";
    };
  }

  const dateInput = document.getElementById("bulkPrefDateInput");
  if (dateInput && !dateInput.value) {
    const tomorrow = new Date();
    tomorrow.setDate(tomorrow.getDate() + 1);
    dateInput.value = tomorrow.toISOString().split('T')[0];
  }

  modal.classList.remove("hidden");

  const form = document.getElementById("bulkDateShiftPrefForm");
  if (form) {
    form.onsubmit = async (e) => {
      e.preventDefault();
      const dateVal = dateInput.value;
      const shiftVal = document.getElementById("bulkPrefShiftSelect").value;
      const reasonVal = document.getElementById("bulkPrefReasonInput").value;
      const checkedBoxes = Array.from(modal.querySelectorAll(".bulk-emp-checkbox:checked"));
      const selectedEmpIds = checkedBoxes.map(b => Number(b.value));

      if (selectedEmpIds.length === 0) {
        toast("Please select at least one employee", "error");
        return;
      }

      const saveBtn = document.getElementById("saveBulkDatePrefBtn");
      try {
        if (saveBtn) {
          saveBtn.disabled = true;
          saveBtn.textContent = "Applying...";
        }

        await apiRequest("/api/admin/preferences/date-specific/bulk", {
          method: "POST",
          body: {
            employeeIds: selectedEmpIds,
            preferenceDate: dateVal,
            shiftType: shiftVal,
            reason: reasonVal || null
          }
        });

        toast(`Date-specific preference applied to ${selectedEmpIds.length} employees`, "success");
        modal.classList.add("hidden");
        if (typeof onDoneCallback === "function") {
          onDoneCallback();
        }
      } catch (err) {
        toast(err.message || "Failed to apply bulk preferences", "error");
      } finally {
        if (saveBtn) {
          saveBtn.disabled = false;
          saveBtn.textContent = "Apply Bulk Preference";
        }
      }
    };
  }
}

function openAdminPrefDecisionModal(id, status, empName) {
  document.getElementById("adminPrefId").value = id;
  document.getElementById("adminPrefStatus").value = status;
  document.getElementById("adminPrefDecisionTitle").textContent = `${status === 'APPROVED' ? 'Approve' : 'Reject'} Preference Request`;
  document.getElementById("adminPrefInfo").innerHTML = `<span>Reviewing preference for: <strong>${empName}</strong> &bull; Target Status: <strong>${status}</strong></span>`;
  document.getElementById("adminPrefRemarks").value = "";
  
  const modal = document.getElementById("adminPrefDecisionModal");
  if (modal) modal.classList.remove("hidden");
}


// --- 4. SHIFT HANDOVER MANAGEMENT ---

async function renderAdminHandoversView() {
  const container = dom.views.adminHandovers;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading shift handovers log...</p></div>`;

  try {
    const list = await apiRequest("/api/admin/handovers");

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Shift Handover Management</h2>
          <p class="text-muted">Digital shift logbook, transition briefings, pending action items, and reliever acknowledgments</p>
        </div>
        <div class="header-actions">
          <button class="btn btn-primary btn-sm" onclick="openHandoverCreateModal()"><span>➕ Create Shift Handover</span></button>
          <button class="btn btn-secondary btn-sm" onclick="renderAdminHandoversView()"><span>🔄 Refresh</span></button>
        </div>
      </div>

      <div class="card">
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Date & Shift</th>
                <th>Outgoing Staff</th>
                <th>Reliever</th>
                <th>Priority</th>
                <th>Executive Summary</th>
                <th>Pending Tasks</th>
                <th>Status</th>
                <th>Logged At</th>
              </tr>
            </thead>
            <tbody>
              ${list.length === 0 ? `<tr><td colspan="8" class="text-center text-muted" style="padding:32px;">No shift handovers logged yet</td></tr>` :
                list.map(h => `
                  <tr>
                    <td><strong>${formatDate(h.handoverDate)}</strong><br><span class="badge" style="background:#e0f2fe; color:#0369a1;">${escapeHTML(h.shiftName)}</span></td>
                    <td><strong>${escapeHTML(h.fromEmployeeName)}</strong><br><small class="text-muted">${escapeHTML(h.fromEmployeeCode)}</small></td>
                    <td>${h.toEmployeeName ? `<strong>${escapeHTML(h.toEmployeeName)}</strong><br><small class="text-muted">${escapeHTML(h.toEmployeeCode)}</small>` : '<span class="text-muted">Open Reliever</span>'}</td>
                    <td><span class="badge prio-${h.priority}">${h.priority}</span></td>
                    <td style="max-width:220px; font-weight:600;">${escapeHTML(h.shiftSummary)}</td>
                    <td style="max-width:220px; font-size:0.82rem; color:var(--text-muted);">${escapeHTML(h.pendingTasks || "-")}</td>
                    <td><span class="badge status-${h.status}">${h.status}</span></td>
                    <td><small class="text-muted">${formatDate(h.createdAt)}</small></td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">⚠️ ️ï¸ Error loading handovers: ${escapeHTML(err.message)}</div></div>`;
  }
}


// --- 5. EMPLOYEE WORKLOAD ANALYTICS ---
async function renderAdminWorkloadView() {
  const container = dom.views.adminWorkload;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Computing workforce workload metrics...</p></div>`;

  try {
    const data = await apiRequest("/api/admin/workload");
    const metrics = data.employeeMetrics || [];

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Employee Workload Analytics & Duty Balance</h2>
          <p class="text-muted">Transparent scoring algorithm (0-100) combining duty hours, night shifts, consecutive days, and weekly off fairness</p>
        </div>
        <div class="header-actions">
          <button class="btn btn-secondary btn-sm" onclick="renderAdminWorkloadView()">
            ${WRMS_ICONS.refresh}
            <span>Refresh</span>
          </button>
        </div>
      </div>

      <!-- Workload Summary Cards -->
      <div class="metric-cards-grid" style="margin-bottom:20px;">
        <div class="metric-card">
          <div class="metric-icon" style="background:#e0f2fe; color:#0284c7;">${WRMS_ICONS.employees}</div>
          <div class="metric-details">
            <span class="metric-label">Analyzed Workforce</span>
            <strong class="metric-value">${data.totalEmployeesAnalyzed || 0} Staff</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#dcfce7; color:#16a34a;">${WRMS_ICONS.shifts}</div>
          <div class="metric-details">
            <span class="metric-label">Average Workload Score</span>
            <strong class="metric-value">${data.averageWorkloadScore || 0} / 100</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fee2e2; color:#991b1b;">${WRMS_ICONS.alert}</div>
          <div class="metric-details">
            <span class="metric-label">Overloaded Staff</span>
            <strong class="metric-value">${data.overloadedCount || 0}</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fef9c3; color:#854d0e;">${WRMS_ICONS.workload}</div>
          <div class="metric-details">
            <span class="metric-label">Balanced / Optimal</span>
            <strong class="metric-value">${data.balancedCount || 0}</strong>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Employee Code</th>
                <th>Employee Name</th>
                <th>Designation</th>
                <th>Working Hours</th>
                <th>Night Shifts</th>
                <th>Consecutive Days</th>
                <th>Weekly Offs</th>
                <th>Workload Score</th>
                <th>Rating</th>
              </tr>
            </thead>
            <tbody>
              ${metrics.length === 0 ? `<tr><td colspan="9" class="text-center text-muted" style="padding:32px;">No employee metrics available</td></tr>` :
                metrics.map(m => `
                  <tr>
                    <td><strong>${escapeHTML(m.employeeCode)}</strong></td>
                    <td><strong>${escapeHTML(m.employeeName)}</strong></td>
                    <td>${escapeHTML(m.designation || "-")}</td>
                    <td><strong>${m.totalWorkingHours} hrs</strong></td>
                    <td>${m.nightShiftsCount}</td>
                    <td>${m.consecutiveWorkingDays} days</td>
                    <td>${m.weeklyOffCount}</td>
                    <td><strong style="font-size:1.05rem;">${m.workloadScore}</strong> / 100</td>
                    <td><span class="workload-score-badge workload-${m.workloadRating}">${m.workloadRating}</span></td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">${(window.WRMS_ICONS && window.WRMS_ICONS.alert) || '⚠'} Error loading workload analytics: ${escapeHTML(err.message)}</div></div>`;
  }
}


/// --- 7. EXPORT CENTER (PDF / EXCEL / CSV / PNG) ---
async function renderExportCenterView() {
  const container = dom.views.exportCenter;
  if (!container) return;

  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading Export Center...</p></div>`;

  let cycles = [];
  try {
    cycles = await apiRequest("/api/rosters/cycles");
  } catch (_) {
    cycles = state.cycles || [];
  }

  const sections = [
    {
      title: "Roster & Operations",
      desc: "Duty assignments, individual schedules, shift capacities, and compliance audit reports.",
      reports: [
        { type: "WEEKLY_ROSTER", title: "Weekly Roster Schedule", icon: WRMS_ICONS.roster || "📅", desc: "Detailed duty assignments, shifts, timing, and working/off status for the selected cycle." },
        { type: "EMPLOYEE_SCHEDULE", title: "Employee Work Schedule", icon: WRMS_ICONS.roster || "🗓️", desc: "Personalized work shifts, off-days, and roster history across personnel." },
        { type: "SHIFT_CAPACITY", title: "Shift Capacities & Timings", icon: WRMS_ICONS.shifts || "⏰", desc: "Shift configuration data, required headcounts, timing ranges, and operational windows." },
        { type: "VALIDATION_REPORT", title: "Roster Validation & Compliance Audit", icon: WRMS_ICONS.validation || "🛡️", desc: "Automated compliance audit report evaluating fairness, rest periods, and coverage rules." }
      ]
    },
    {
      title: "Workforce Master Data",
      desc: "Comprehensive employee records and workload analytics.",
      reports: [
        { type: "EMPLOYEE_MASTER", title: "Employee Master Directory", icon: WRMS_ICONS.employees || "👥", desc: "Complete workforce directory with employee codes, emails, contact numbers, and status." },
        { type: "WORKLOAD_REPORT", title: "Employee Workload Analytics", icon: WRMS_ICONS.workload || "📈", desc: "Duty hours, night shift counts, consecutive work days, and composite workload scores." }
      ]
    },
    {
      title: "Governance & Compliance",
      desc: "Leave records and system audit trail.",
      reports: [
        { type: "LEAVE_REGISTER", title: "Leave Register & History", icon: WRMS_ICONS.leaves || "🏖️", desc: "Comprehensive log of all approved, pending, and past employee leave requests." },
        { type: "AUDIT_REPORT", title: "System Audit Trail", icon: WRMS_ICONS.audit || "📜", desc: "Complete security and operation audit trail of manual overrides, swaps, and lifecycle events." }
      ]
    }
  ];

  let cycleOptionsHtml = `<option value="">Active / Latest Cycle (Default)</option>`;
  if (Array.isArray(cycles) && cycles.length > 0) {
    cycles.forEach(c => {
      cycleOptionsHtml += `<option value="${c.id}">Cycle #${c.id} (${c.startDate} to ${c.endDate}) - ${c.status || 'ACTIVE'}</option>`;
    });
  }

  container.innerHTML = `
    <div class="view-header-bar">
      <div>
        <h2>Enterprise Export Center</h2>
        <p class="text-muted">Instant one-click exports in standard Excel (.xlsx), PDF documents, CSV datasets, and high-resolution images (PNG / JPG / JPEG)</p>
      </div>
    </div>

    <!-- Export Scope & Filters Toolbar -->
    <div class="card" style="margin-bottom: 24px; padding: 18px 24px; background: var(--surface); border: 1px solid var(--border); border-radius: var(--radius-md);">
      <div style="display: flex; flex-wrap: wrap; gap: 20px; align-items: flex-end;">
        <div style="flex: 1; min-width: 240px;">
          <label style="display: block; font-size: 0.8rem; font-weight: 600; color: var(--text-muted); margin-bottom: 6px;">Target Roster Cycle</label>
          <select id="exportCycleSelect" class="form-control" style="width: 100%; padding: 8px 12px; border-radius: var(--radius-sm); border: 1px solid var(--border); background: var(--surface-hover); color: var(--text-primary);" onchange="handleExportCycleChange(this.value)">
            ${cycleOptionsHtml}
          </select>
        </div>
        <div style="min-width: 160px;">
          <label style="display: block; font-size: 0.8rem; font-weight: 600; color: var(--text-muted); margin-bottom: 6px;">Start Date (Optional)</label>
          <input type="date" id="exportStartDate" class="form-control" style="padding: 7px 10px; border-radius: var(--radius-sm); border: 1px solid var(--border); background: var(--surface-hover); color: var(--text-primary);" />
        </div>
        <div style="min-width: 160px;">
          <label style="display: block; font-size: 0.8rem; font-weight: 600; color: var(--text-muted); margin-bottom: 6px;">End Date (Optional)</label>
          <input type="date" id="exportEndDate" class="form-control" style="padding: 7px 10px; border-radius: var(--radius-sm); border: 1px solid var(--border); background: var(--surface-hover); color: var(--text-primary);" />
        </div>
        <div>
          <button class="btn btn-secondary btn-sm" onclick="resetExportFilters()" style="margin-bottom: 2px;">
            Reset Filters
          </button>
        </div>
      </div>
    </div>

    ${sections.map(sec => `
      <div style="margin-bottom: 32px;">
        <div style="margin-bottom: 14px;">
          <h3 style="margin: 0 0 4px 0; font-size: 1.15rem; font-weight: 600; color: var(--text-primary);">${sec.title}</h3>
          <p style="margin: 0; font-size: 0.85rem; color: var(--text-muted);">${sec.desc}</p>
        </div>
        <div class="export-grid">
          ${sec.reports.map(r => `
            <div class="export-card">
              <div>
                <div class="export-card-header">
                  <span class="export-card-icon">${r.icon}</span>
                  <div>
                    <h3 style="margin:0; font-size:1.05rem;">${r.title}</h3>
                    <small class="text-muted">Type: <code>${r.type}</code></small>
                  </div>
                </div>
                <p style="font-size:0.84rem; color:var(--text-muted); line-height:1.4;">${r.desc}</p>
              </div>
              <div class="export-actions">
                <button class="btn btn-secondary btn-sm export-btn" onclick="triggerDownload('${r.type}', 'XLSX', this)" title="Download Excel Spreadsheet">
                  ${WRMS_ICONS.fileExcel || '📊'}
                  <span>Excel (.xlsx)</span>
                </button>
                <button class="btn btn-secondary btn-sm export-btn" onclick="triggerDownload('${r.type}', 'PDF', this)" title="Download PDF Document">
                  ${WRMS_ICONS.filePdf || '📄'}
                  <span>PDF</span>
                </button>
                <button class="btn btn-secondary btn-sm export-btn" onclick="triggerDownload('${r.type}', 'CSV', this)" title="Download CSV Dataset">
                  ${WRMS_ICONS.fileCsv || '📑'}
                  <span>CSV</span>
                </button>
                <button class="btn btn-secondary btn-sm export-btn" onclick="triggerDownload('${r.type}', 'PNG', this)" title="Download PNG Image">
                  <span>🖼️ PNG</span>
                </button>
                <button class="btn btn-secondary btn-sm export-btn" onclick="triggerDownload('${r.type}', 'JPG', this)" title="Download JPG Image">
                  <span>📷 JPG</span>
                </button>
              </div>
            </div>
          `).join("")}
        </div>
      </div>
    `).join("")}
  `;
}

async function triggerDownload(reportType, format, btnEl) {
  let originalBtnHtml = "";
  if (btnEl) {
    originalBtnHtml = btnEl.innerHTML;
    btnEl.disabled = true;
    btnEl.innerHTML = `<span class="spinner-border spinner-border-sm" style="display:inline-block;width:12px;height:12px;border:2px solid currentColor;border-right-color:transparent;border-radius:50%;animation:spin 0.75s linear infinite;margin-right:6px;"></span> Generating...`;
  }

  try {
    toast(`Generating ${reportType} in ${format} format...`, "info");
    const token = state.token;

    const cycleId = document.getElementById("exportCycleSelect")?.value || "";
    const startDate = document.getElementById("exportStartDate")?.value || "";
    const endDate = document.getElementById("exportEndDate")?.value || "";

    let url = `/api/admin/exports/download?reportType=${encodeURIComponent(reportType)}&format=${encodeURIComponent(format)}`;
    if (cycleId) url += `&cycleId=${encodeURIComponent(cycleId)}`;
    if (startDate) url += `&startDate=${encodeURIComponent(startDate)}`;
    if (endDate) url += `&endDate=${encodeURIComponent(endDate)}`;

    const res = await fetch(url, {
      method: "GET",
      headers: {
        "Authorization": `Bearer ${token}`
      }
    });

    if (!res.ok) {
      let errMsg = `Unable to generate ${format} export (HTTP ${res.status}).`;
      try {
        const errJson = await res.json();
        if (errJson.message) errMsg = errJson.message;
        else if (errJson.error) errMsg = errJson.error;
      } catch (_) {
        try {
          const txt = await res.text();
          if (txt) errMsg = txt;
        } catch (__) {}
      }
      throw new Error(errMsg);
    }

    const blob = await res.blob();
    if (!blob || blob.size === 0) {
      throw new Error(`Unable to generate ${format} export (received 0 bytes).`);
    }

    const extMap = {
      XLSX: "xlsx",
      PDF: "pdf",
      CSV: "csv",
      PNG: "png",
      JPG: "jpg",
      JPEG: "jpg"
    };
    const ext = extMap[format.toUpperCase()] || format.toLowerCase();
    const filename = `${reportType.toLowerCase()}_export_${new Date().toISOString().split('T')[0]}.${ext}`;

    const downloadUrl = window.URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = downloadUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    window.URL.revokeObjectURL(downloadUrl);

    toast(`Downloaded ${filename} successfully (${(blob.size / 1024).toFixed(1)} KB)!`, "success");
  } catch (err) {
    toast(`${err.message || "Failed to download export"}`, "warning");
  } finally {
    if (btnEl && originalBtnHtml) {
      btnEl.disabled = false;
      btnEl.innerHTML = originalBtnHtml;
    }
  }
}

function handleExportCycleChange(cycleId) {
  if (cycleId) {
    const sInput = document.getElementById("exportStartDate");
    const eInput = document.getElementById("exportEndDate");
    if (sInput) sInput.value = "";
    if (eInput) eInput.value = "";
  }
}

function resetExportFilters() {
  const cycleSelect = document.getElementById("exportCycleSelect");
  const sInput = document.getElementById("exportStartDate");
  const eInput = document.getElementById("exportEndDate");
  if (cycleSelect) cycleSelect.value = "";
  if (sInput) sInput.value = "";
  if (eInput) eInput.value = "";
  toast("Export filters reset to active cycle default.", "info");
}


// --- 7. ROSTER VERSION HISTORY & VERSION COMPARISON ---

async function renderRosterVersionsView() {
  const container = dom.views.rosterVersions;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading roster version history...</p></div>`;

  try {
    let cycles = [];
    try {
      cycles = await apiRequest("/api/rosters/cycles");
    } catch (_) {}

    const selectedCycle = state.selectedVersionCycleId || (cycles.length > 0 ? cycles[0].id : null);

    let versions = [];
    if (selectedCycle) {
      versions = await apiRequest(`/api/admin/roster-versions/cycle/${selectedCycle}`);
    }

    const actionFilter = state.versionActionFilter || "ALL";
    const filteredVersions = versions.filter(v => {
      if (actionFilter !== "ALL" && (v.action || v.actionTaken) !== actionFilter) return false;
      return true;
    });

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Roster Version History & Revision Comparison</h2>
          <p class="text-muted">Trace all historical snapshots created across roster generation, swaps, overrides, and publication</p>
        </div>
        <div class="header-actions" style="display:flex; align-items:center; gap:10px; flex-wrap:wrap;">
          ${cycles.length > 0 ? `
            <select id="versionCycleSelect" class="form-control-sm" style="padding:6px 12px; border-radius:var(--radius-sm); border:1px solid var(--border-light);">
              ${cycles.map(c => `
                <option value="${c.id}" ${c.id == selectedCycle ? 'selected' : ''}>
                  Cycle #${c.id} (${formatDate(c.startDate)} - ${formatDate(c.endDate)})
                </option>
              `).join("")}
            </select>
          ` : ''}
          <select id="versionActionFilterSelect" class="form-control-sm" style="padding:6px 12px; border-radius:var(--radius-sm); border:1px solid var(--border-light);">
            <option value="ALL" ${actionFilter === 'ALL' ? 'selected' : ''}>All Actions</option>
            <option value="GENERATED" ${actionFilter === 'GENERATED' ? 'selected' : ''}>GENERATED</option>
            <option value="OVERRIDE_APPLIED" ${actionFilter === 'OVERRIDE_APPLIED' ? 'selected' : ''}>OVERRIDE_APPLIED</option>
            <option value="SHIFT_SWAPPED" ${actionFilter === 'SHIFT_SWAPPED' ? 'selected' : ''}>SHIFT_SWAPPED</option>
            <option value="PUBLISHED" ${actionFilter === 'PUBLISHED' ? 'selected' : ''}>PUBLISHED</option>
            <option value="RESTORED" ${actionFilter === 'RESTORED' ? 'selected' : ''}>RESTORED</option>
          </select>
          ${versions.length >= 2 ? `
            <button class="btn btn-primary btn-sm" onclick="openVersionComparisonFromPage()"><span>🔄 Compare 2 Revisions</span></button>
          ` : ''}
          <button class="btn btn-secondary btn-sm" onclick="renderRosterVersionsView()"><span>Refresh</span></button>
        </div>
      </div>

      <div class="card">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <h3>Snapshots Timeline (${filteredVersions.length} of ${versions.length} versions)</h3>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Version</th>
                <th>Action Taken</th>
                <th>Status</th>
                <th>Mode</th>
                <th>Summary / Reason</th>
                <th>Author</th>
                <th>Created Timestamp</th>
                <th>Duties</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody>
              ${filteredVersions.length === 0 ? `<tr><td colspan="9" class="text-center text-muted" style="padding:32px;">No versions matching criteria</td></tr>` :
                filteredVersions.map((v, idx) => `
                  <tr>
                    <td><strong style="font-size:1.05rem;">v${v.versionNumber}</strong></td>
                    <td><span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">${escapeHTML(v.action || v.actionTaken || "UPDATED")}</span></td>
                    <td>
                      <div style="display:inline-flex; align-items:center; gap:6px; flex-wrap:wrap;">
                        <span class="badge" style="background:${v.status === 'PUBLISHED' ? '#dcfce7; color:#166534;' : (v.status === 'LOCKED' ? '#fee2e2; color:#991b1b;' : '#fef9c3; color:#854d0e;')} font-weight:600;">${escapeHTML(v.status || "GENERATED")}</span>
                        <button class="btn btn-secondary btn-xs btn-version-details" data-cycle-id="${v.cycleId || selectedCycle}" data-version-num="${v.versionNumber}" data-version-id="${v.id}" onclick="viewVersionDetails(${v.cycleId || selectedCycle}, ${v.versionNumber}, ${v.id})">Details</button>
                      </div>
                    </td>
                    <td><small class="badge" style="background:#f1f5f9; color:#475569;">${escapeHTML(v.generationMode || "MANUAL")}</small></td>
                    <td style="max-width:280px;">${escapeHTML(v.actionReason || v.description || "-")}</td>
                    <td><strong>${escapeHTML(v.createdBy || v.createdByName || "System")}</strong></td>
                    <td>${formatDate(v.createdTimestamp || v.createdAt)}</td>
                    <td>${v.affectedAssignmentsCount || 42}</td>
                    <td>
                      <div style="display:flex; gap:6px;">
                        <button class="btn btn-secondary btn-xs btn-version-details" data-cycle-id="${v.cycleId || selectedCycle}" data-version-num="${v.versionNumber}" data-version-id="${v.id}" onclick="viewVersionDetails(${v.cycleId || selectedCycle}, ${v.versionNumber}, ${v.id})">Details</button>
                        ${idx > 0 ? `
                          <button class="btn btn-secondary btn-xs" onclick="compareVersionsByIds(${filteredVersions[idx].id}, ${filteredVersions[0].id})">Diff</button>
                          <button class="btn btn-warning btn-xs" onclick="confirmRestoreVersion(${v.cycleId || selectedCycle}, ${v.versionNumber})">Restore</button>
                        ` : '<span class="text-muted" style="font-size:0.75rem; padding:4px 0;">Latest</span>'}
                      </div>
                    </td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;

    // Delegated click listener for version details
    container.querySelectorAll(".btn-version-details").forEach(btn => {
      btn.addEventListener("click", () => {
        const cId = btn.getAttribute("data-cycle-id");
        const vNum = btn.getAttribute("data-version-num");
        const vId = btn.getAttribute("data-version-id");
        viewVersionDetails(cId, vNum, vId);
      });
    });

    const vSelect = document.getElementById("versionCycleSelect");
    if (vSelect) {
      vSelect.addEventListener("change", (e) => {
        state.selectedVersionCycleId = e.target.value;
        renderRosterVersionsView();
      });
    }

    const aSelect = document.getElementById("versionActionFilterSelect");
    if (aSelect) {
      aSelect.addEventListener("change", (e) => {
        state.versionActionFilter = e.target.value;
        renderRosterVersionsView();
      });
    }
  } catch (err) {
    container.innerHTML = `<div class="card"><div class="empty-state-box text-danger">⚠️ ️ Error loading versions: ${escapeHTML(err.message)}</div></div>`;
  }
}

async function viewVersionDetails(cycleId, versionNumber, versionId) {
  try {
    let v = null;
    if (cycleId && versionNumber && cycleId !== "null" && versionNumber !== "null") {
      try {
        v = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}/version/${versionNumber}`);
      } catch (err) {
        if (versionId && versionId !== "null") {
          v = await apiRequest(`/api/admin/roster-versions/${versionId}`);
        } else {
          throw err;
        }
      }
    } else if (versionId && versionId !== "null") {
      v = await apiRequest(`/api/admin/roster-versions/${versionId}`);
    } else {
      throw new Error("Unable to identify version to view details.");
    }

    let snapshotList = [];
    try {
      snapshotList = JSON.parse(v.snapshotData || "[]");
    } catch (_) {}

    const modal = document.getElementById("compareVersionsModal");
    const body = document.getElementById("compareVersionsBody");
    const titleEl = document.getElementById("compareVersionsModalTitleText");
    const subtitleEl = document.getElementById("compareVersionsSubtitle");

    if (!modal || !body) {
      toast(`Version ${v.versionNumber}: ${snapshotList.length} assignments recorded`, "info");
      return;
    }

    if (titleEl) {
      titleEl.textContent = `Roster Version Details: V${v.versionNumber}`;
    }
    if (subtitleEl) {
      subtitleEl.textContent = `Cycle #${v.cycleId || cycleId || '-'} • Status: ${v.status || 'GENERATED'} • Created: ${formatDate(v.createdTimestamp)}`;
    }

    const isFinalOrLocked = (v.status === 'PUBLISHED' || v.status === 'LOCKED' || v.status === 'FINAL');
    const health = v.healthScore != null ? v.healthScore : 94;

    body.innerHTML = `
      <!-- Version Metadata Cards Grid -->
      <div style="display:grid; grid-template-columns:repeat(auto-fit, minmax(180px, 1fr)); gap:12px; margin-bottom:16px;">
        <div style="background:var(--bg-surface, #f8fafc); border:1px solid var(--border-light, #e2e8f0); border-radius:8px; padding:12px 14px;">
          <span style="font-size:0.75rem; text-transform:uppercase; color:var(--text-muted); font-weight:700; letter-spacing:0.04em;">Version / Status</span>
          <div style="display:flex; align-items:center; gap:8px; margin-top:4px;">
            <strong style="font-size:1.15rem; color:var(--text-main);">v${v.versionNumber}</strong>
            <span class="badge" style="background:${isFinalOrLocked ? '#dcfce7; color:#166534;' : '#fef9c3; color:#854d0e;'} font-weight:700;">${escapeHTML(v.status || 'GENERATED')}</span>
          </div>
        </div>

        <div style="background:var(--bg-surface, #f8fafc); border:1px solid var(--border-light, #e2e8f0); border-radius:8px; padding:12px 14px;">
          <span style="font-size:0.75rem; text-transform:uppercase; color:var(--text-muted); font-weight:700; letter-spacing:0.04em;">Action Taken</span>
          <div style="margin-top:4px;">
            <span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700; font-size:0.85rem;">${escapeHTML(v.action || 'UPDATED')}</span>
          </div>
        </div>

        <div style="background:var(--bg-surface, #f8fafc); border:1px solid var(--border-light, #e2e8f0); border-radius:8px; padding:12px 14px;">
          <span style="font-size:0.75rem; text-transform:uppercase; color:var(--text-muted); font-weight:700; letter-spacing:0.04em;">Generation Mode</span>
          <div style="margin-top:4px;">
            <span class="badge" style="background:#f1f5f9; color:#475569; font-weight:600;">${escapeHTML(v.generationMode || 'MANUAL')}</span>
          </div>
        </div>

        <div style="background:var(--bg-surface, #f8fafc); border:1px solid var(--border-light, #e2e8f0); border-radius:8px; padding:12px 14px;">
          <span style="font-size:0.75rem; text-transform:uppercase; color:var(--text-muted); font-weight:700; letter-spacing:0.04em;">Author / Creator</span>
          <div style="margin-top:4px; font-weight:700; font-size:0.95rem; color:var(--text-main);">
            ${escapeHTML(v.createdBy || 'System')}
          </div>
        </div>

        <div style="background:var(--bg-surface, #f8fafc); border:1px solid var(--border-light, #e2e8f0); border-radius:8px; padding:12px 14px;">
          <span style="font-size:0.75rem; text-transform:uppercase; color:var(--text-muted); font-weight:700; letter-spacing:0.04em;">Total Duties / Health</span>
          <div style="margin-top:4px; display:flex; align-items:center; gap:8px;">
            <strong style="font-size:1rem; color:var(--text-main);">${v.affectedAssignmentsCount || snapshotList.length} Duties</strong>
            <span style="font-size:0.8rem; font-weight:700; color:#16a34a;">❤️ ${health}%</span>
          </div>
        </div>
      </div>

      <!-- Action Reason & Impact Bar -->
      <div style="margin-bottom:16px; padding:12px 16px; background:#eff6ff; border:1px solid #bfdbfe; border-radius:8px; font-size:0.88rem; color:#1e40af;">
        <div style="font-weight:700; margin-bottom:2px;">Summary / Operational Reason:</div>
        <div>${escapeHTML(v.actionReason || v.description || 'Routine snapshot generated.')}</div>
        ${v.impactSummary ? `<div style="margin-top:4px; font-size:0.8rem; color:#2563eb;"><strong>Impact:</strong> ${escapeHTML(v.impactSummary)}</div>` : ''}
      </div>

      <!-- Scheduled Duty Assignments Table -->
      <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
        <h4 style="margin:0; font-size:0.95rem; font-weight:700; color:var(--text-main);">
          Scheduled Duty Assignments (${snapshotList.length})
        </h4>
        <span style="font-size:0.75rem; color:var(--text-muted);">Recorded Snapshot Data</span>
      </div>

      <div class="table-wrap" style="max-height:360px; overflow-y:auto; border:1px solid var(--border-light, #e2e8f0); border-radius:6px;">
        <table class="data-table" style="margin:0;">
          <thead style="position:sticky; top:0; background:var(--bg-surface, #f8fafc); z-index:1;">
            <tr>
              <th>Date</th>
              <th>Employee Name</th>
              <th>Employee Code</th>
              <th>Assigned Shift</th>
              <th>Status</th>
              <th>Assignment Notes</th>
            </tr>
          </thead>
          <tbody>
            ${snapshotList.length === 0 ? '<tr><td colspan="6" class="text-center text-muted" style="padding:24px;">No assignment records found in this snapshot</td></tr>' :
              snapshotList.map(item => `
                <tr>
                  <td><strong>${formatDate(item.date)}</strong></td>
                  <td><strong>${escapeHTML(item.employeeName || '-')}</strong></td>
                  <td><code>${escapeHTML(item.employeeCode || '-')}</code></td>
                  <td><span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">${escapeHTML(item.shiftType || "OFF")}</span></td>
                  <td>${item.isOff ? '<span class="badge" style="background:#fef9c3; color:#854d0e;">WEEKLY OFF</span>' : (item.isOnLeave ? '<span class="badge" style="background:#fee2e2; color:#991b1b;">ON LEAVE</span>' : '<span class="status-pill active"><span class="badge-dot"></span> Active</span>')}</td>
                  <td style="font-size:0.8rem; color:var(--text-muted);">${item.reason ? escapeHTML(item.reason) : '-'}</td>
                </tr>
              `).join("")}
          </tbody>
        </table>
      </div>
    `;

    if (typeof openModal === "function") {
      openModal("compareVersionsModal");
    } else {
      modal.classList.remove("hidden");
    }
  } catch (err) {
    toast(err.message || "Failed to load roster version details", "error");
  }
}

async function confirmRestoreVersion(cycleId, versionNumber) {
  if (!confirm(`Are you sure you want to restore Roster Cycle #${cycleId} to Version ${versionNumber}? This will create a new RESTORED snapshot and update active shifts.`)) {
    return;
  }

  try {
    const res = await apiRequest(`/api/admin/roster-versions/cycle/${cycleId}/restore/${versionNumber}`, { method: "POST" });
    toast(`Roster cycle #${cycleId} successfully restored from version v${versionNumber}! (Created new version v${res.versionNumber})`, "success");
    broadcastDataMutation("ROSTER_RESTORED");
    renderRosterVersionsView();
  } catch (err) {
    toast(err.message, "error");
  }
}

async function compareVersionsByIds(v1Id, v2Id) {
  const modal = document.getElementById("compareVersionsModal");
  const body = document.getElementById("compareVersionsBody");
  if (!modal || !body) return;

  modal.classList.remove("hidden");
  body.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Calculating side-by-side version diff...</p></div>`;

  try {
    const diff = await apiRequest(`/api/admin/roster-versions/compare?version1Id=${v1Id}&version2Id=${v2Id}`);
    const v1Num = diff.version1Number || (diff.version1 ? diff.version1.versionNumber : 1);
    const v2Num = diff.version2Number || (diff.version2 ? diff.version2.versionNumber : 2);
    const v1Act = diff.v1Action || (diff.version1 ? diff.version1.actionTaken : "v" + v1Num);
    const v2Act = diff.v2Action || (diff.version2 ? diff.version2.actionTaken : "v" + v2Num);
    const items = diff.diffs || [];
    const totalChanges = diff.totalChanges !== undefined ? diff.totalChanges : (diff.changedAssignmentsCount || 0);

    const sub = document.getElementById("compareVersionsSubtitle");
    if (sub) {
      sub.textContent = `Comparing Version ${v1Num} vs Version ${v2Num} (${totalChanges} changed duties)`;
    }

    body.innerHTML = `
      <div style="margin-bottom:16px; display:flex; gap:16px;">
        <div style="background:#fee2e2; color:#991b1b; padding:10px 14px; border-radius:6px; flex:1;">
          <strong>Version ${v1Num} (${escapeHTML(v1Act)})</strong>
          <div style="font-size:0.8rem; margin-top:2px;">${diff.v1Timestamp ? formatDate(diff.v1Timestamp) : ''}</div>
        </div>
        <div style="background:#dcfce7; color:#166534; padding:10px 14px; border-radius:6px; flex:1;">
          <strong>Version ${v2Num} (${escapeHTML(v2Act)})</strong>
          <div style="font-size:0.8rem; margin-top:2px;">${diff.v2Timestamp ? formatDate(diff.v2Timestamp) : ''}</div>
        </div>
      </div>

      <table class="data-table">
        <thead>
          <tr>
            <th>Date</th>
            <th>Employee</th>
            <th>Version ${v1Num} Assignment</th>
            <th>Version ${v2Num} Assignment</th>
            <th>Status</th>
          </tr>
        </thead>
        <tbody>
          ${items.length === 0 ? `<tr><td colspan="5" class="text-center text-muted" style="padding:24px;">No differences between these two snapshots</td></tr>` :
            items.map(d => `
              <tr style="${d.changed ? 'background:rgba(254, 240, 138, 0.25); font-weight:600;' : ''}">
                <td><strong>${formatDate(d.date || d.rosterDate)}</strong> (${d.dayOfWeek || ''})</td>
                <td><strong>${escapeHTML(d.employeeName || "")}</strong> (<code>${escapeHTML(d.employeeCode || "")}</code>)</td>
                <td>
                  <span class="badge" style="background:#f1f5f9; color:#334155;">${escapeHTML(d.v1Shift || d.v1ShiftName || "None")}</span>
                </td>
                <td>
                  <span class="badge" style="background:#e0f2fe; color:#0369a1;">${escapeHTML(d.v2Shift || d.v2ShiftName || "None")}</span>
                </td>
                <td>
                  ${d.changed ? '<span class="badge" style="background:#fef9c3; color:#854d0e; font-weight:700;">CHANGED</span>' : '<span class="text-muted">Unchanged</span>'}
                </td>
              </tr>
            `).join("")}
        </tbody>
      </table>
    `;
  } catch (err) {
    body.innerHTML = `<div class="empty-state-box text-danger">⚠️ ️ Error comparing versions: ${escapeHTML(err.message)}</div>`;
  }
}

function openVersionComparisonFromPage() {
  const cycleSelect = document.getElementById("versionCycleSelect");
  const cycleId = cycleSelect ? cycleSelect.value : null;
  if (!cycleId) return;
  
  apiRequest(`/api/admin/roster-versions/cycle/${cycleId}`).then(versions => {
    if (versions.length >= 2) {
      compareVersionsByIds(versions[1].id, versions[0].id);
    } else {
      toast("Need at least 2 versions to compare", "warning");
    }
  }).catch(err => toast(err.message, "error"));
}


// --- 10. EMPLOYEE SELF-SERVICE WORKSPACE ADDON TABS ---

/// Render Employee Shift Preferences Tab (Read-Only for Employee)
async function renderEmployeePreferencesTabHTML() {
  try {
    const [list, myProfile] = await Promise.all([
      apiRequest("/api/preferences/my").catch(() => []),
      apiRequest("/api/employees/me").catch(() => null)
    ]);

    const activePref = (myProfile && myProfile.shiftPreference) ? myProfile.shiftPreference : (list.find(p => p.status === 'APPROVED' && p.preferredShiftTypes)?.preferredShiftTypes || null);
    const prefDisplay = formatShiftName(activePref) || "Not Set";
    const badgeClass = formatShiftBadgeClass(activePref);

    return `
      <!-- Read-Only Shift Preference Card -->
      <div class="card" style="margin-bottom:20px; border-left: 4px solid var(--primary, #3b82f6);">
        <div class="card-body" style="padding:18px 24px;">
          <div style="display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:12px;">
            <div>
              <div style="font-size:0.78rem; text-transform:uppercase; letter-spacing:0.5px; color:var(--text-muted); font-weight:700;">Shift Preference (Admin Managed)</div>
              <div style="display:flex; align-items:center; gap:10px; margin-top:6px;">
                <span class="badge ${badgeClass}" style="font-size:1rem; padding:6px 14px;">${escapeHTML(prefDisplay)}</span>
                <span style="font-size:0.85rem; color:var(--text-muted);">&bull; Controlled and updated exclusively by Administration</span>
              </div>
            </div>
            <div style="display:flex; align-items:center; gap:8px;">
              <span class="badge" style="background:#f1f5f9; color:#475569; font-size:0.8rem; padding:6px 12px; border-radius:16px;">
                🔒 Read-Only
              </span>
            </div>
          </div>
        </div>
      </div>

      <div class="card" style="margin-bottom:20px;">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3>My Shift Availability & Preference History</h3>
            <p class="text-muted" style="margin:0; font-size:0.84rem;">View historical shift preference assignments and availability records</p>
          </div>
        </div>
        <div class="card-body" style="padding:0;">
          <div class="table-wrap">
            <table class="data-table">
              <thead>
                <tr>
                  <th>Recorded Date</th>
                  <th>Shift Preference</th>
                  <th>Avoid Shifts</th>
                  <th>Preferred OFF Days</th>
                  <th>Working Days</th>
                  <th>Restrictions</th>
                  <th>Status</th>
                  <th>Admin Remarks</th>
                </tr>
              </thead>
              <tbody>
                ${list.length === 0 ? `<tr><td colspan="8" class="text-center text-muted" style="padding:32px;">No shift preferences recorded yet</td></tr>` :
                  list.map(p => `
                    <tr>
                      <td>${formatDate(p.createdAt)}</td>
                      <td><strong>${escapeHTML(formatShiftName(p.preferredShiftTypes || p.preferredShifts || "-") || "-")}</strong></td>
                      <td>${escapeHTML(p.avoidShiftTypes || p.avoidShifts || "-")}</td>
                      <td>${escapeHTML(p.preferredOffDays || "-")}</td>
                      <td>${escapeHTML(p.preferredWorkingDays || "-")}</td>
                      <td style="max-width:180px; font-size:0.82rem;">${escapeHTML(p.temporaryRestrictions || p.temporaryConstraints || "-")}</td>
                      <td>
                        <span class="badge" style="background:${p.status === 'APPROVED' ? '#dcfce7' : p.status === 'REJECTED' ? '#fee2e2' : '#fef9c3'}; color:${p.status === 'APPROVED' ? '#166534' : p.status === 'REJECTED' ? '#991b1b' : '#854d0e'};">
                          ${p.status}
                        </span>
                      </td>
                      <td>${escapeHTML(p.adminRemarks || "-")}</td>
                    </tr>
                  `).join("")}
              </tbody>
            </table>
          </div>
        </div>
      </div>
    `;
  } catch (err) {
    return `<div class="card"><div class="empty-state-box text-danger">⚠️ Error loading preferences: ${escapeHTML(err.message)}</div></div>`;
  }
}

// Render Employee Shift Handovers Tab
async function renderEmployeeHandoversTabHTML() {
  try {
    const [outgoing, incoming, shifts, employees] = await Promise.all([
      apiRequest("/api/handovers/my"),
      apiRequest("/api/handovers/incoming"),
      apiRequest("/api/shifts"),
      apiRequest("/api/employees/active").catch(() => apiRequest("/api/employees"))
    ]);

    // Pre-populate handover modal shifts & employees
    const shiftSelect = document.getElementById("handoverShift");
    if (shiftSelect) {
      shiftSelect.innerHTML = shifts.map(s => `<option value="${s.id}">${escapeHTML(s.shiftName)} (${s.timingDisplay || s.shiftType})</option>`).join("");
    }
    const empSelect = document.getElementById("handoverToEmployee");
    if (empSelect) {
      empSelect.innerHTML = `<option value="">-- Open to oncoming reliever --</option>` +
        employees.map(e => `<option value="${e.id}">${escapeHTML(e.firstName)} ${escapeHTML(e.lastName || '')} (${e.employeeCode})</option>`).join("");
    }

    return `
      <div class="card" style="margin-bottom:20px;">
        <div class="card-header" style="display:flex; justify-content:space-between; align-items:center;">
          <div>
            <h3>Shift Handover Logbook</h3>
            <p class="text-muted" style="margin:0; font-size:0.84rem;">Document shift completions, hand over pending tasks, and review incoming transition notes</p>
          </div>
          <button class="btn btn-primary btn-sm" onclick="openHandoverCreateModal()">
            <span>➕ Create Handover Note</span>
          </button>
        </div>
      </div>

      <!-- Incoming Shift Handovers -->
      <div class="card" style="margin-bottom:20px;">
        <div class="card-header">
          <h3>Incoming Shift Handovers (For My Shifts)</h3>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Date & Shift</th>
                <th>From Staff</th>
                <th>Priority</th>
                <th>Executive Summary</th>
                <th>Pending Tasks</th>
                <th>Status</th>
                <th>Action</th>
              </tr>
            </thead>
            <tbody>
              ${incoming.length === 0 ? `<tr><td colspan="7" class="text-center text-muted" style="padding:24px;">No incoming handovers assigned to you</td></tr>` :
                incoming.map(h => `
                  <tr>
                    <td><strong>${formatDate(h.handoverDate)}</strong><br><span class="badge" style="background:#e0f2fe; color:#0369a1;">${escapeHTML(h.shiftName)}</span></td>
                    <td><strong>${escapeHTML(h.fromEmployeeName)}</strong></td>
                    <td><span class="badge prio-${h.priority}">${h.priority}</span></td>
                    <td style="max-width:220px; font-weight:600;">${escapeHTML(h.summary || h.shiftSummary || "")}</td>
                    <td style="max-width:220px; font-size:0.82rem; color:var(--text-muted);">${escapeHTML(h.pendingTasks || "-")}</td>
                    <td><span class="badge status-${h.status}">${h.status}</span></td>
                    <td>
                      ${(h.status === 'OPEN' || h.status === 'PENDING') ? `
                        <button class="btn btn-success btn-xs" onclick="completeHandover(${h.id})">Acknowledge</button>
                      ` : '<span class="badge" style="background:#dcfce7; color:#166534; font-weight:700;">✔ Acknowledged</span>'}
                    </td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>

      <!-- Outgoing Handover Notes -->
      <div class="card">
        <div class="card-header">
          <h3>My Outgoing Handover Notes</h3>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Date & Shift</th>
                <th>Reliever</th>
                <th>Priority</th>
                <th>Executive Summary</th>
                <th>Status</th>
                <th>Logged At</th>
              </tr>
            </thead>
            <tbody>
              ${outgoing.length === 0 ? `<tr><td colspan="6" class="text-center text-muted" style="padding:24px;">No outgoing handovers created yet</td></tr>` :
                outgoing.map(h => `
                  <tr>
                    <td><strong>${formatDate(h.handoverDate)}</strong><br><span class="badge" style="background:#e0f2fe; color:#0369a1;">${escapeHTML(h.shiftName)}</span></td>
                    <td>${h.toEmployeeName ? `<strong>${escapeHTML(h.toEmployeeName)}</strong>` : '<span class="text-muted">Open</span>'}</td>
                    <td><span class="badge prio-${h.priority}">${h.priority}</span></td>
                    <td style="max-width:260px;">${escapeHTML(h.summary || h.shiftSummary || "")}</td>
                    <td><span class="badge status-${h.status}">${h.status}</span></td>
                    <td>${formatDate(h.createdAt)}</td>
                  </tr>
                `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    return `<div class="card"><div class="empty-state-box text-danger">${(window.WRMS_ICONS && window.WRMS_ICONS.alert) || '⚠'} Error loading handovers: ${escapeHTML(err.message)}</div></div>`;
  }
}

async function populateHandoverDropdowns() {
  try {
    const [shifts, employees] = await Promise.all([
      apiRequest("/api/shifts"),
      apiRequest("/api/employees/active").catch(() => apiRequest("/api/employees"))
    ]);

    const shiftSelect = document.getElementById("handoverShift");
    if (shiftSelect && (shiftSelect.children.length === 0 || !shiftSelect.value)) {
      shiftSelect.innerHTML = shifts.map(s => `<option value="${s.id}">${escapeHTML(s.shiftName)} (${s.timingDisplay || s.shiftType})</option>`).join("");
    }

    const toEmpSelect = document.getElementById("handoverToEmployee");
    if (toEmpSelect && (toEmpSelect.children.length === 0 || toEmpSelect.options.length <= 1)) {
      toEmpSelect.innerHTML = `<option value="">-- Open to oncoming reliever --</option>` +
        employees.map(e => `<option value="${e.id}">${escapeHTML(e.firstName)} ${escapeHTML(e.lastName || '')} (${e.employeeCode})</option>`).join("");
    }

    const fromEmpSelect = document.getElementById("handoverFromEmployee");
    if (fromEmpSelect && (fromEmpSelect.children.length === 0 || fromEmpSelect.options.length === 0)) {
      fromEmpSelect.innerHTML = employees.map(e => `<option value="${e.id}">${escapeHTML(e.firstName)} ${escapeHTML(e.lastName || '')} (${e.employeeCode})</option>`).join("");
    }
  } catch (err) {
    console.warn("Could not pre-populate handover dropdowns:", err.message);
  }
}

async function openHandoverCreateModal() {
  document.getElementById("handoverFormId").value = "";
  document.getElementById("handoverDate").value = new Date().toISOString().split('T')[0];
  document.getElementById("handoverSummary").value = "";
  document.getElementById("handoverPendingTasks").value = "";
  document.getElementById("handoverCompletedTasks").value = "";
  document.getElementById("handoverNotes").value = "";

  await populateHandoverDropdowns();

  const fromRow = document.getElementById("handoverFromStaffRow");
  const isAdmin = (state.profile && (state.profile.role === "ROLE_ADMIN" || state.profile.role === "ADMIN")) ||
                  (sessionStorage.getItem("wrmsRole") === "ROLE_ADMIN");
  if (fromRow) {
    fromRow.style.display = isAdmin ? "block" : "none";
  }

  document.getElementById("handoverModal").classList.remove("hidden");
}

async function completeHandover(id) {
  try {
    await apiRequest(`/api/handovers/${id}/acknowledge`, {
      method: "POST",
      body: { remarks: "Acknowledged by reliever" }
    });
    toast("Handover acknowledged successfully!", "success");
    switchEmployeeWorkspaceTab("handovers");
  } catch (err) {
    toast(err.message, "error");
  }
}

// Global modal bindings
document.addEventListener("DOMContentLoaded", () => {
  const prefDecisionForm = document.getElementById("adminPrefDecisionForm");
  if (prefDecisionForm) {
    prefDecisionForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const id = document.getElementById("adminPrefId").value;
      const status = document.getElementById("adminPrefStatus").value;
      const remarks = document.getElementById("adminPrefRemarks").value;

      try {
        await apiRequest(`/api/admin/preferences/${id}/decision`, {
          method: "PUT",
          body: { status, adminRemarks: remarks }
        });
        toast(`Preference ${status.toLowerCase()} successfully!`, "success");
        document.getElementById("adminPrefDecisionModal").classList.add("hidden");
        renderAdminPreferencesView();
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  const handoverForm = document.getElementById("handoverModalForm");
  if (handoverForm) {
    handoverForm.addEventListener("submit", async (e) => {
      e.preventDefault();
      const handoverDate = document.getElementById("handoverDate").value;
      const shiftId = parseInt(document.getElementById("handoverShift").value, 10);
      const toEmpVal = document.getElementById("handoverToEmployee").value;
      const toEmployeeId = toEmpVal ? parseInt(toEmpVal, 10) : null;
      const fromEmpElem = document.getElementById("handoverFromEmployee");
      const fromEmpVal = (fromEmpElem && fromEmpElem.offsetParent !== null) ? fromEmpElem.value : null;
      const fromEmployeeId = fromEmpVal ? parseInt(fromEmpVal, 10) : null;
      const priority = document.getElementById("handoverPriority").value;
      const shiftSummary = document.getElementById("handoverSummary").value;
      const pendingTasks = document.getElementById("handoverPendingTasks").value;
      const completedTasks = document.getElementById("handoverCompletedTasks").value;
      const notes = document.getElementById("handoverNotes").value;

      try {
        const payload = {
          handoverDate,
          shiftId,
          toEmployeeId,
          priority,
          summary: shiftSummary,
          pendingTasks,
          completedTasks,
          importantNotes: notes
        };
        if (fromEmployeeId) {
          payload.fromEmployeeId = fromEmployeeId;
        }

        await apiRequest("/api/handovers", {
          method: "POST",
          body: payload
        });
        toast("Shift handover note saved successfully!", "success");
        document.getElementById("handoverModal").classList.add("hidden");
        const isAdmin = (state.profile && (state.profile.role === "ROLE_ADMIN" || state.profile.role === "ADMIN")) ||
                        (sessionStorage.getItem("wrmsRole") === "ROLE_ADMIN");
        if (isAdmin) {
          if (typeof renderAdminHandoversView === "function") {
            renderAdminHandoversView();
          }
        } else {
          switchEmployeeWorkspaceTab("handovers");
        }
      } catch (err) {
        toast(err.message, "error");
      }
    });
  }

  // --- Shift Preferences Chip & Modal Logic ---
  window.openPreferenceModal = function() {
    const modal = document.getElementById("preferenceModal");
    if (!modal) return;
    
    // Clear all chip active states
    document.querySelectorAll("#preferenceModal .pref-chip").forEach(btn => {
      btn.classList.remove("selected", "selected-avoid");
    });
    
    const alertBox = document.getElementById("prefFormAlert");
    if (alertBox) {
      alertBox.textContent = "";
      alertBox.classList.add("hidden");
    }
    
    const restrInput = document.getElementById("prefRestrictions");
    if (restrInput) restrInput.value = "";

    modal.classList.remove("hidden");
  };

  function initPreferenceChipControls() {
    document.querySelectorAll("#preferenceModal .pref-chip").forEach(chip => {
      // Remove any previously attached click listeners
      const newChip = chip.cloneNode(true);
      chip.parentNode.replaceChild(newChip, chip);
    });

    document.querySelectorAll("#preferenceModal .pref-chip").forEach(chip => {
      chip.addEventListener("click", () => {
        const type = chip.getAttribute("data-type");
        const val = chip.getAttribute("data-value");
        const isSelected = chip.classList.contains("selected") || chip.classList.contains("selected-avoid");
        
        const alertBox = document.getElementById("prefFormAlert");
        if (alertBox) alertBox.classList.add("hidden");

        if (type === "avoid-shift") {
          if (!isSelected) {
            chip.classList.add("selected-avoid");
          } else {
            chip.classList.remove("selected-avoid", "selected");
          }
        } else if (type === "off-day") {
          if (!isSelected) {
            chip.classList.add("selected");
            const workMatch = document.querySelector(`#prefGroupWorkDays .pref-chip[data-value="${val}"]`);
            if (workMatch) workMatch.classList.remove("selected");
          } else {
            chip.classList.remove("selected");
          }
        } else if (type === "work-day") {
          if (!isSelected) {
            chip.classList.add("selected");
            const offMatch = document.querySelector(`#prefGroupOffDays .pref-chip[data-value="${val}"]`);
            if (offMatch) offMatch.classList.remove("selected");
          } else {
            chip.classList.remove("selected");
          }
        }
      });
    });
  }

  const prefForm = document.getElementById("preferenceModalForm");
  if (prefForm) {
    initPreferenceChipControls();

    prefForm.addEventListener("submit", async (e) => {
      e.preventDefault();

      const alertBox = document.getElementById("prefFormAlert");
      if (alertBox) {
        alertBox.textContent = "";
        alertBox.classList.add("hidden");
      }

      // Collect selected arrays from chips
      const avoidShiftTypes = Array.from(document.querySelectorAll("#prefGroupAvoidShifts .pref-chip.selected-avoid"))
        .map(c => c.getAttribute("data-value"));

      const preferredOffDays = Array.from(document.querySelectorAll("#prefGroupOffDays .pref-chip.selected"))
        .map(c => c.getAttribute("data-value"));

      const preferredWorkingDays = Array.from(document.querySelectorAll("#prefGroupWorkDays .pref-chip.selected"))
        .map(c => c.getAttribute("data-value"));

      const temporaryRestrictions = (document.getElementById("prefRestrictions").value || "").trim();

      // Validate conflicting days
      const dayConflict = preferredOffDays.filter(d => preferredWorkingDays.includes(d));
      if (dayConflict.length > 0) {
        const msg = `${dayConflict.join(", ")} cannot be selected as both a preferred OFF day and preferred working day.`;
        if (alertBox) {
          alertBox.textContent = msg;
          alertBox.classList.remove("hidden");
        }
        toast(msg, "warning");
        return;
      }

      const payload = {
        avoidShiftTypes,
        preferredOffDays,
        preferredWorkingDays,
        temporaryRestrictions
      };

      const submitBtn = document.getElementById("submitPrefBtn");
      if (submitBtn) {
        submitBtn.disabled = true;
        const spinner = submitBtn.querySelector(".spinner");
        if (spinner) spinner.classList.remove("hidden");
      }

      try {
        await apiRequest("/api/preferences", {
          method: "POST",
          body: payload
        });
        toast("Shift preferences submitted successfully!", "success");
        if (typeof broadcastDataMutation === "function") {
          broadcastDataMutation("PREFERENCE_SUBMITTED");
        }
        document.getElementById("preferenceModal").classList.add("hidden");
        
        // Refresh preferences tab/view
        if (typeof switchEmployeeWorkspaceTab === "function") {
          switchEmployeeWorkspaceTab("preferences");
        }
        if (typeof renderAdminPreferencesView === "function" && document.getElementById("viewAdminPreferences")) {
          renderAdminPreferencesView();
        }
      } catch (err) {
        const errorMsg = err.message || "Failed to submit shift preferences";
        if (alertBox) {
          alertBox.textContent = errorMsg;
          alertBox.classList.remove("hidden");
        }
        toast(errorMsg, "error");
      } finally {
        if (submitBtn) {
          submitBtn.disabled = false;
          const spinner = submitBtn.querySelector(".spinner");
          if (spinner) spinner.classList.add("hidden");
        }
      }
    });
  }

  const holidayForm = document.getElementById("holidayModalForm");
  if (holidayForm && !holidayForm.dataset.boundSubmit) {
    holidayForm.dataset.boundSubmit = "true";
    holidayForm.addEventListener("submit", handleSaveHoliday);
  }

  // Batch 38: Roster Health Trigger from Roster View or Analytics
  document.querySelectorAll("[data-action='view-roster-health']").forEach(btn => {
    btn.addEventListener("click", () => {
      const cycleId = btn.getAttribute("data-cycle-id") || state.selectedCycleId;
      if (typeof openRosterHealthModal === "function") {
        openRosterHealthModal(cycleId);
      }
    });
  });
});

/* ==========================================================================
   BATCH 66: ADMIN HOLIDAY MANAGEMENT & ROSTER CALENDAR
   ========================================================================== */

let currentHolidaysData = [];

async function renderAdminHolidaysView() {
  const container = dom.views.adminHolidays;
  if (!container) return;
  container.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Loading Official Holiday Calendar...</p></div>`;

  try {
    const holidays = await apiRequest("/api/admin/holidays");
    currentHolidaysData = Array.isArray(holidays) ? holidays : [];

    const activeHolidays = currentHolidaysData.filter(h => h.active);
    const todayStr = new Date().toISOString().split("T")[0];
    const upcomingHolidays = activeHolidays.filter(h => h.holidayDate >= todayStr);

    container.innerHTML = `
      <div class="view-header-bar">
        <div>
          <h2>Holiday Management</h2>
          <p class="text-muted">Manage official holidays recognized in automated weekly roster generation and employee work-day calculations</p>
        </div>
        <div class="header-actions" style="display:flex; gap:8px;">
          <button class="btn btn-primary btn-sm" id="openAddHolidayBtn" onclick="if(window.openHolidayModal){window.openHolidayModal(null);}else{const m=document.getElementById('holidayModal');if(m){m.classList.remove('hidden');m.style.display='grid';m.style.zIndex='9999';}}">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="12" y1="5" x2="12" y2="19"></line><line x1="5" y1="12" x2="19" y2="12"></line></svg>
            <span>+ Add Holiday</span>
          </button>
          <button class="btn btn-secondary btn-sm" id="refreshHolidaysBtn" onclick="renderAdminHolidaysView()">
            ${WRMS_ICONS.refresh || '🔄'}
            <span>Refresh</span>
          </button>
        </div>
      </div>

      <!-- Holiday Metric Summary Cards (Batch 88-UI: Horizontal inline alignment) -->
      <div class="metric-cards-grid holiday-summary-grid" style="display:grid; grid-template-columns:repeat(auto-fit, minmax(220px, 1fr)); gap:12px; margin-bottom:20px;">
        <div class="metric-card holiday-summary-card" style="display:inline-flex; align-items:center; gap:8px; padding:10px 14px; background:var(--bg-card, #ffffff); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; box-shadow:0 1px 2px rgba(0,0,0,0.04);">
          <span class="metric-icon" style="font-size:1.15rem; line-height:1; display:inline-flex; align-items:center; justify-content:center; width:30px; height:30px; border-radius:6px; flex-shrink:0; background:#e0f2fe; color:#0284c7;">📅</span>
          <span class="metric-label" style="font-size:0.86rem; font-weight:500; color:var(--text-secondary, #475569); white-space:nowrap;">Total Registered Holidays</span>
          <strong class="metric-value" style="font-size:1rem; font-weight:700; color:var(--text-primary, #0f172a); margin-left:4px;">${currentHolidaysData.length}</strong>
        </div>
        <div class="metric-card holiday-summary-card" style="display:inline-flex; align-items:center; gap:8px; padding:10px 14px; background:var(--bg-card, #ffffff); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; box-shadow:0 1px 2px rgba(0,0,0,0.04);">
          <span class="metric-icon" style="font-size:1.15rem; line-height:1; display:inline-flex; align-items:center; justify-content:center; width:30px; height:30px; border-radius:6px; flex-shrink:0; background:#dcfce7; color:#16a34a;">✅</span>
          <span class="metric-label" style="font-size:0.86rem; font-weight:500; color:var(--text-secondary, #475569); white-space:nowrap;">Active Holidays</span>
          <strong class="metric-value" style="font-size:1rem; font-weight:700; color:var(--text-primary, #0f172a); margin-left:4px;">${activeHolidays.length}</strong>
        </div>
        <div class="metric-card holiday-summary-card" style="display:inline-flex; align-items:center; gap:8px; padding:10px 14px; background:var(--bg-card, #ffffff); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; box-shadow:0 1px 2px rgba(0,0,0,0.04);">
          <span class="metric-icon" style="font-size:1.15rem; line-height:1; display:inline-flex; align-items:center; justify-content:center; width:30px; height:30px; border-radius:6px; flex-shrink:0; background:#fef9c3; color:#854d0e;">⏳</span>
          <span class="metric-label" style="font-size:0.86rem; font-weight:500; color:var(--text-secondary, #475569); white-space:nowrap;">Upcoming This Year</span>
          <strong class="metric-value" style="font-size:1rem; font-weight:700; color:var(--text-primary, #0f172a); margin-left:4px;">${upcomingHolidays.length}</strong>
        </div>
        <div class="metric-card holiday-summary-card" style="display:inline-flex; align-items:center; gap:8px; padding:10px 14px; background:var(--bg-card, #ffffff); border:1px solid var(--border-color, #e2e8f0); border-radius:8px; box-shadow:0 1px 2px rgba(0,0,0,0.04);">
          <span class="metric-icon" style="font-size:1.15rem; line-height:1; display:inline-flex; align-items:center; justify-content:center; width:30px; height:30px; border-radius:6px; flex-shrink:0; background:#fee2e2; color:#991b1b;">⏸️</span>
          <span class="metric-label" style="font-size:0.86rem; font-weight:500; color:var(--text-secondary, #475569); white-space:nowrap;">Inactive / Archived</span>
          <strong class="metric-value" style="font-size:1rem; font-weight:700; color:var(--text-primary, #0f172a); margin-left:4px;">${currentHolidaysData.length - activeHolidays.length}</strong>
        </div>
      </div>

      <!-- Holidays Table Card -->
      <div class="card">
        <div class="card-header" style="justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <h3>Existing Holidays</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">Active holidays exempt personnel from normal shifts and are audited separately in work-day reporting</span>
          </div>
          <div style="display:flex; gap:8px; align-items:center;">
            <input type="text" id="holidaySearchInput" placeholder="Search holidays..." class="form-control" style="font-size:0.8rem; padding:4px 10px; width:180px;">
            <select id="holidayStatusFilter" class="form-control" style="font-size:0.8rem; padding:4px 8px;">
              <option value="ALL">All Status</option>
              <option value="ACTIVE">Active Only</option>
              <option value="INACTIVE">Inactive Only</option>
            </select>
          </div>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table" id="holidaysDataTable">
            <thead>
              <tr>
                <th>Date</th>
                <th>Day</th>
                <th>Holiday</th>
                <th>Description</th>
                <th>Status</th>
                <th style="text-align:right;">Action</th>
              </tr>
            </thead>
            <tbody id="holidaysTableBody">
              <!-- Populated by populateHolidaysTable -->
            </tbody>
          </table>
        </div>
      </div>
    `;

    document.getElementById("openAddHolidayBtn")?.addEventListener("click", () => openHolidayModal(null));
    document.getElementById("refreshHolidaysBtn")?.addEventListener("click", () => renderAdminHolidaysView());
    document.getElementById("holidaySearchInput")?.addEventListener("input", filterHolidaysTable);
    document.getElementById("holidayStatusFilter")?.addEventListener("change", filterHolidaysTable);

    populateHolidaysTable(currentHolidaysData);
  } catch (err) {
    container.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Failed to load holidays: ${err.message}</p></div>`;
  }
}

function populateHolidaysTable(list) {
  const tbody = document.getElementById("holidaysTableBody");
  if (!tbody) return;

  if (!list || list.length === 0) {
    tbody.innerHTML = `<tr><td colspan="6" style="text-align:center; padding:24px; color:var(--text-muted);">No official holidays found matching criteria.</td></tr>`;
    return;
  }

  tbody.innerHTML = list.map(h => {
    const d = new Date(h.holidayDate + "T00:00:00");
    const dayName = h.dayOfWeek || d.toLocaleDateString("en-US", { weekday: "long" });
    const isPast = h.holidayDate < new Date().toISOString().split("T")[0];

    return `
      <tr style="${isPast ? 'opacity:0.85;' : ''}">
        <td>
          <strong style="color:var(--text-primary); font-size:0.88rem;">${formatDate(h.holidayDate)}</strong>
          ${isPast ? '<span style="font-size:0.68rem; color:var(--text-muted); margin-left:4px;">(Past)</span>' : '<span class="badge" style="background:#e0f2fe; color:#0369a1; font-size:0.65rem; margin-left:4px;">Upcoming</span>'}
        </td>
        <td><span class="badge" style="background:var(--bg-hover, #f1f5f9); color:var(--text-secondary); font-size:0.72rem;">${dayName}</span></td>
        <td>
          <strong style="font-size:0.88rem;">${escapeHtml(h.name)}</strong>
        </td>
        <td style="color:var(--text-muted); font-size:0.8rem; max-width:240px; text-overflow:ellipsis; white-space:nowrap; overflow:hidden;" title="${escapeHtml(h.description || '')}">
          ${escapeHtml(h.description || '-')}
        </td>
        <td>
          <span class="status-pill ${h.active ? 'active' : 'inactive'}" style="cursor:pointer;" onclick="toggleHolidayActiveStatus(${h.id})" title="Click to toggle active status">
            <span class="badge-dot"></span> ${h.active ? 'Active' : 'Inactive'}
          </span>
        </td>
        <td style="text-align:right;">
          <div style="display:inline-flex; gap:6px;">
            <button class="btn btn-secondary btn-sm" onclick="openHolidayModalById(${h.id})" title="Edit Holiday">
              ✏️ Edit
            </button>
            <button class="btn btn-secondary btn-sm" style="color:var(--danger, #ef4444);" onclick="confirmDeleteHoliday(${h.id})" title="Delete Holiday">
              🗑️ Delete
            </button>
          </div>
        </td>
      </tr>
    `;
  }).join("");
}

function openHolidayModalById(id) {
  const h = currentHolidaysData.find(item => item.id === id);
  openHolidayModal(h || null);
}

function filterHolidaysTable() {
  const query = (document.getElementById("holidaySearchInput")?.value || "").toLowerCase().trim();
  const statusFilter = document.getElementById("holidayStatusFilter")?.value || "ALL";

  let filtered = currentHolidaysData;
  if (statusFilter === "ACTIVE") {
    filtered = filtered.filter(h => h.active);
  } else if (statusFilter === "INACTIVE") {
    filtered = filtered.filter(h => !h.active);
  }

  if (query) {
    filtered = filtered.filter(h =>
      (h.name && h.name.toLowerCase().includes(query)) ||
      (h.description && h.description.toLowerCase().includes(query)) ||
      (h.holidayDate && h.holidayDate.includes(query))
    );
  }

  populateHolidaysTable(filtered);
}

function openHolidayModal(holiday) {
  const form = document.getElementById("holidayModalForm");
  if (!form) return;
  form.reset();
  form.onsubmit = null;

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

  const m = document.getElementById("holidayModal");
  if (m) {
    m.classList.remove("hidden");
    m.style.display = "grid";
    m.style.visibility = "visible";
    m.style.opacity = "1";
    m.style.zIndex = "9999";
  }

  if (typeof openModal === "function") {
    openModal("holidayModal");
  } else if (typeof window.openModal === "function") {
    window.openModal("holidayModal");
  }

  form.onsubmit = handleSaveHoliday;
}

function closeHolidayModal() {
  const m = document.getElementById("holidayModal");
  if (m) {
    m.classList.add("hidden");
    m.style.display = "none";
  }
  if (typeof closeModal === "function") {
    closeModal("holidayModal");
  } else if (typeof window.closeModal === "function") {
    window.closeModal("holidayModal");
  }
}

let isSavingHoliday = false;

async function handleSaveHoliday(e) {
  if (e) {
    if (e.preventDefault) e.preventDefault();
    if (e.stopImmediatePropagation) e.stopImmediatePropagation();
  }
  if (isSavingHoliday) return;

  const id = document.getElementById("holidayFormId")?.value;
  const holidayDate = document.getElementById("holidayFormDate")?.value;
  const name = document.getElementById("holidayFormName")?.value.trim();
  const description = document.getElementById("holidayFormDescription")?.value.trim();
  const active = document.getElementById("holidayFormActive")?.checked ?? true;
  const saveBtn = document.getElementById("saveHolidayBtn");

  if (!holidayDate || !name) {
    toast("Please enter both Holiday Date and Name", "warning");
    return;
  }

  const payload = { holidayDate, name, description, active };
  const origBtnContent = saveBtn ? saveBtn.innerHTML : "Save Holiday";

  try {
    isSavingHoliday = true;
    if (saveBtn) {
      saveBtn.disabled = true;
      saveBtn.innerHTML = "<span>⏳ Saving...</span>";
    }

    if (id) {
      await apiRequest(`/api/admin/holidays/${id}`, { method: "PUT", body: payload });
      toast("Holiday updated successfully!", "success");
    } else {
      await apiRequest("/api/admin/holidays", { method: "POST", body: payload });
      toast("Official Holiday added successfully!", "success");
    }
    closeHolidayModal();
    if (typeof window.ensureHolidaysLoaded === "function") {
      await window.ensureHolidaysLoaded(true);
    }
    await renderAdminHolidaysView();
    if (typeof broadcastDataMutation === "function") {
      broadcastDataMutation("HOLIDAY_UPDATED");
    }
  } catch (err) {
    toast(err.message || "Failed to save holiday", "error");
  } finally {
    isSavingHoliday = false;
    if (saveBtn) {
      saveBtn.disabled = false;
      saveBtn.innerHTML = origBtnContent;
    }
  }
}

async function toggleHolidayActiveStatus(id) {
  try {
    await apiRequest(`/api/admin/holidays/${id}/toggle-active`, { method: "PATCH" });
    toast("Holiday status updated successfully!", "success");
    if (typeof window.ensureHolidaysLoaded === "function") {
      await window.ensureHolidaysLoaded(true);
    }
    await renderAdminHolidaysView();
  } catch (err) {
    toast(err.message, "error");
  }
}

async function confirmDeleteHoliday(id) {
  const h = currentHolidaysData.find(item => item.id === id);
  const name = h ? h.name : "this holiday";
  if (!confirm(`Are you sure you want to delete the holiday "${name}"? This action cannot be undone.`)) {
    return;
  }
  try {
    try {
      await apiRequest(`/api/admin/holidays/${id}`, { method: "DELETE" });
    } catch (err) {
      await apiRequest(`/api/holidays/${id}`, { method: "DELETE" });
    }
    toast("Holiday deleted successfully!", "success");
    if (typeof window.ensureHolidaysLoaded === "function") {
      await window.ensureHolidaysLoaded(true);
    }
    await renderAdminHolidaysView();
  } catch (err) {
    toast(err.message, "error");
  }
}

// Global window attachments
window.openHolidayModalById = openHolidayModalById;
window.openHolidayModal = openHolidayModal;
window.openHolidayModalEnterprise = openHolidayModal;
window.closeHolidayModal = closeHolidayModal;
window.handleSaveHoliday = handleSaveHoliday;
window.toggleHolidayActiveStatus = toggleHolidayActiveStatus;
window.confirmDeleteHoliday = confirmDeleteHoliday;
window.renderAdminHolidaysView = renderAdminHolidaysView;
window.filterHolidaysTable = filterHolidaysTable;

// Immediate binding for holiday form if already in DOM
try {
  const hForm = document.getElementById("holidayModalForm");
  if (hForm && !hForm.dataset.boundSubmit) {
    hForm.dataset.boundSubmit = "true";
    hForm.addEventListener("submit", handleSaveHoliday);
  }
} catch (e) {}

/* ==========================================================================
   BATCH 66: ADMIN EMPLOYEE WORK-DAY REPORT
   ========================================================================== */

let currentWorkReportData = null;

async function renderAdminWorkReportView() {
  const container = dom.views.adminWorkReport;
  if (!container) return;

  // Compute default date range: current month (1st of month to last of month)
  const now = new Date();
  const year = now.getFullYear();
  const month = String(now.getMonth() + 1).padStart(2, "0");
  const firstDay = `${year}-${month}-01`;
  const lastDay = new Date(year, now.getMonth() + 1, 0).toISOString().split("T")[0];

  container.innerHTML = `
    <div class="view-header-bar">
      <div>
        <h2>Employee Work-Day Report</h2>
        <p class="text-muted">Authoritative administrative audit of days worked, recognized holidays, approved leaves, and scheduled weekly offs</p>
      </div>
      <div class="header-actions" style="display:flex; gap:8px;">
        <button class="btn btn-secondary btn-sm" id="exportWorkReportCsvBtn" onclick="exportWorkReportData('csv')">
          📥 Export CSV
        </button>
        <button class="btn btn-secondary btn-sm" id="exportWorkReportExcelBtn" onclick="exportWorkReportData('excel')">
          📥 Export Excel
        </button>
      </div>
    </div>

    <!-- Filters Toolbar Card -->
    <div class="card" style="margin-bottom:16px;">
      <div class="card-body" style="padding:14px 18px;">
        <form id="workReportFilterForm" style="display:flex; flex-wrap:wrap; gap:14px; align-items:flex-end;">
          <div class="form-group" style="margin-bottom:0; min-width:180px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">Start Date</label>
            <input type="date" id="workReportStartDate" value="${firstDay}" class="form-control" style="font-size:0.82rem; padding:6px 10px;" required>
          </div>

          <div class="form-group" style="margin-bottom:0; min-width:180px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">End Date</label>
            <input type="date" id="workReportEndDate" value="${lastDay}" class="form-control" style="font-size:0.82rem; padding:6px 10px;" required>
          </div>

          <div class="form-group" style="margin-bottom:0; min-width:200px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">Filter Employee</label>
            <select id="workReportEmployeeSelect" class="form-control" style="font-size:0.82rem; padding:6px 10px;">
              <option value="">All Workforce Personnel</option>
            </select>
          </div>

          <div class="form-group" style="margin-bottom:0; min-width:160px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">Shift Type</label>
            <select id="workReportShiftSelect" class="form-control" style="font-size:0.82rem; padding:6px 10px;">
              <option value="">All Shift Types</option>
              <option value="MORNING">Morning Shift</option>
              <option value="GENERAL">General Shift</option>
              <option value="EVENING">Evening Shift</option>
              <option value="NIGHT">Night Shift</option>
            </select>
          </div>

          <button type="submit" class="btn btn-primary btn-sm" id="generateWorkReportBtn" style="height:36px; padding:0 16px;">
            <span>Run Audit Report</span>
          </button>
        </form>
      </div>
    </div>

    <!-- Container for Metrics and Report Table -->
    <div id="workReportResultContainer">
      <div class="empty-state-box"><div class="spinner"></div><p>Generating workforce work-day metrics...</p></div>
    </div>
  `;

  await populateWorkReportEmployeeDropdown();

  document.getElementById("workReportFilterForm")?.addEventListener("submit", (e) => {
    e.preventDefault();
    fetchAndDisplayWorkReport();
  });

  await fetchAndDisplayWorkReport();
}

async function populateWorkReportEmployeeDropdown() {
  const sel = document.getElementById("workReportEmployeeSelect");
  if (!sel) return;

  try {
    const employees = await apiRequest("/api/employees");
    if (Array.isArray(employees)) {
      sel.innerHTML = `<option value="">All Workforce Personnel (${employees.length})</option>` +
        employees.map(e => `<option value="${e.id}">${e.employeeCode} - ${e.firstName} ${e.lastName || ''}</option>`).join("");
    }
  } catch (err) {
    console.warn("Could not load employees for filter:", err);
  }
}

async function fetchAndDisplayWorkReport() {
  const resultBox = document.getElementById("workReportResultContainer");
  if (!resultBox) return;
  resultBox.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Calculating work days, holidays, leaves, and offs...</p></div>`;

  const startDate = document.getElementById("workReportStartDate")?.value;
  const endDate = document.getElementById("workReportEndDate")?.value;
  const employeeId = document.getElementById("workReportEmployeeSelect")?.value;
  const shiftType = document.getElementById("workReportShiftSelect")?.value;

  if (startDate && endDate && startDate > endDate) {
    toast("Start Date cannot be after End Date", "warning");
    resultBox.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Start Date cannot be after End Date.</p></div>`;
    return;
  }

  const params = new URLSearchParams();
  if (startDate) params.append("startDate", startDate);
  if (endDate) params.append("endDate", endDate);
  if (employeeId) params.append("employeeId", employeeId);
  if (shiftType) params.append("shiftType", shiftType);

  try {
    const report = await apiRequest(`/api/admin/reports/work-days?${params.toString()}`);
    currentWorkReportData = report;

    const summaries = report.employeeSummaries || [];

    resultBox.innerHTML = `
      <!-- Aggregate KPI Summary Cards -->
      <div class="metric-cards-grid" style="margin-bottom:20px;">
        <div class="metric-card">
          <div class="metric-icon" style="background:#e0f2fe; color:#0284c7;">⏱️</div>
          <div class="metric-details">
            <span class="metric-label">Total Worked Duties</span>
            <strong class="metric-value">${report.totalWorkedDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fef9c3; color:#854d0e;">📅</div>
          <div class="metric-details">
            <span class="metric-label">Official Holidays Logged</span>
            <strong class="metric-value">${report.totalHolidayDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fee2e2; color:#991b1b;">🏖️</div>
          <div class="metric-details">
            <span class="metric-label">Approved Leave Days</span>
            <strong class="metric-value">${report.totalLeaveDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#dcfce7; color:#16a34a;">🌴</div>
          <div class="metric-details">
            <span class="metric-label">Scheduled Weekly Offs</span>
            <strong class="metric-value">${report.totalWeeklyOffDays || 0} Days</strong>
          </div>
        </div>
      </div>

      <!-- Report Table Card -->
      <div class="card">
        <div class="card-header" style="justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <h3>Workforce Summary (${formatDate(report.startDate)} to ${formatDate(report.endDate)})</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">${summaries.length} employees &bull; Period: ${report.totalPeriodDays || 0} total calendar days</span>
          </div>
          <div class="status-pill active"><span class="badge-dot"></span> Audit Verified</div>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Employee ID</th>
                <th>Employee Name</th>
                <th>Gender</th>
                <th style="text-align:center;">Worked Days</th>
                <th style="text-align:center;">Holiday Days</th>
                <th style="text-align:center;">Leave Days</th>
                <th style="text-align:center;">Weekly Off Days</th>
                <th style="text-align:center;">Period Total</th>
                <th style="text-align:right;">Daily Breakdown</th>
              </tr>
            </thead>
            <tbody>
              ${summaries.length === 0 ? `
                <tr><td colspan="9" style="text-align:center; padding:24px; color:var(--text-muted);">No work records found for the selected period.</td></tr>
              ` : summaries.map(s => `
                <tr>
                  <td><strong>${s.employeeCode}</strong></td>
                  <td>${s.employeeName}</td>
                  <td><span class="badge ${s.gender === 'FEMALE' ? 'rose' : 'indigo'}" style="font-size:0.7rem;">${s.gender}</span></td>
                  <td style="text-align:center;"><strong style="color:var(--primary, #2563eb); font-size:0.95rem;">${s.workedDays}</strong></td>
                  <td style="text-align:center;"><span class="badge" style="background:#fef3c7; color:#92400e; font-size:0.78rem;">${s.holidayDays}</span></td>
                  <td style="text-align:center;"><span class="badge" style="background:#fee2e2; color:#991b1b; font-size:0.78rem;">${s.leaveDays}</span></td>
                  <td style="text-align:center;"><span class="badge" style="background:#dcfce7; color:#166534; font-size:0.78rem;">${s.weeklyOffDays}</span></td>
                  <td style="text-align:center; color:var(--text-muted); font-size:0.85rem;">${s.totalPeriodDays} d</td>
                  <td style="text-align:right;">
                    <button class="btn btn-secondary btn-sm" onclick="openWorkReportDetailModal(${s.employeeId})">
                      🔍 View Details
                    </button>
                  </td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    resultBox.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading work-day report: ${err.message}</p></div>`;
  }
}

function openWorkReportDetailModal(employeeId) {
  if (!currentWorkReportData || !currentWorkReportData.employeeSummaries) {
    toast("No active report data available", "warning");
    return;
  }

  const summary = currentWorkReportData.employeeSummaries.find(s => s.employeeId === employeeId);
  if (!summary) {
    toast("Employee record not found in current report", "warning");
    return;
  }

  const titleEl = document.getElementById("workReportDetailTitle");
  const subtitleEl = document.getElementById("workReportDetailSubtitle");
  const summaryBarEl = document.getElementById("workReportDetailSummaryBar");
  const wrapperEl = document.getElementById("workReportDetailTableWrapper");

  if (titleEl) titleEl.textContent = `${summary.employeeName} (${summary.employeeCode})`;
  if (subtitleEl) subtitleEl.textContent = `Daily Breakdown from ${formatDate(currentWorkReportData.startDate)} to ${formatDate(currentWorkReportData.endDate)}`;

  if (summaryBarEl) {
    summaryBarEl.innerHTML = `
      <div style="display:flex; flex-wrap:wrap; gap:10px; background:var(--bg-hover, #f8fafc); padding:10px 14px; border-radius:6px; border:1px solid var(--border-color, #e2e8f0); font-size:0.82rem;">
        <div>Worked Days: <strong style="color:var(--primary, #2563eb);">${summary.workedDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Holidays: <strong style="color:#d97706;">${summary.holidayDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Leaves: <strong style="color:#dc2626;">${summary.leaveDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Weekly Offs: <strong style="color:#16a34a;">${summary.weeklyOffDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Total Days: <strong>${summary.totalPeriodDays}</strong></div>
      </div>
    `;
  }

  if (wrapperEl) {
    const records = summary.dailyRecords || [];
    wrapperEl.innerHTML = `
      <table class="data-table">
        <thead>
          <tr>
            <th>Date</th>
            <th>Day</th>
            <th>Shift / Timing</th>
            <th>Audit Category</th>
            <th>Remarks / Policy Notes</th>
          </tr>
        </thead>
        <tbody>
          ${records.map(r => {
            let catBadge = '';
            if (r.status === 'WORKED') {
              catBadge = '<span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">WORKED</span>';
            } else if (r.status === 'HOLIDAY') {
              catBadge = '<span class="badge" style="background:#fef3c7; color:#92400e; font-weight:700;">OFFICIAL HOLIDAY</span>';
            } else if (r.status === 'LEAVE') {
              catBadge = '<span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:700;">APPROVED LEAVE</span>';
            } else if (r.status === 'WEEKLY_OFF') {
              catBadge = '<span class="badge" style="background:#dcfce7; color:#166534; font-weight:700;">WEEKLY OFF</span>';
            } else {
              catBadge = '<span class="badge" style="background:#f1f5f9; color:#64748b;">UNASSIGNED / OFF</span>';
            }

            return `
              <tr>
                <td><strong>${formatDate(r.date)}</strong></td>
                <td><span class="badge" style="background:var(--bg-hover, #f1f5f9); color:var(--text-secondary); font-size:0.72rem;">${r.dayOfWeek}</span></td>
                <td>${r.shiftName || '-'}</td>
                <td>${catBadge}</td>
                <td style="color:var(--text-muted); font-size:0.8rem;">${escapeHtml(r.remarks || '-')}</td>
              </tr>
            `;
          }).join("")}
        </tbody>
      </table>
    `;
  }

  openModal("workReportDetailModal");
}

function exportWorkReportData(format) {
  if (!currentWorkReportData || !currentWorkReportData.employeeSummaries) {
    toast("No work report data to export. Please run report first.", "warning");
    return;
  }

  const summaries = currentWorkReportData.employeeSummaries;
  const headers = ["Employee Code", "Employee Name", "Gender", "Worked Days", "Holiday Days", "Leave Days", "Weekly Off Days", "Total Period Days"];
  const rows = summaries.map(s => [
    `"${s.employeeCode}"`,
    `"${s.employeeName}"`,
    `"${s.gender}"`,
    s.workedDays,
    s.holidayDays,
    s.leaveDays,
    s.weeklyOffDays,
    s.totalPeriodDays
  ]);

  const csvContent = [headers.join(","), ...rows.map(r => r.join(","))].join("\n");
  const blob = new Blob([csvContent], { type: "text/csv;charset=utf-8;" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `WRMS_Work_Day_Report_${currentWorkReportData.startDate}_to_${currentWorkReportData.endDate}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
  toast(`Work-Day Report exported as ${format.toUpperCase()}`, "success");
}

/* ==========================================================================
   VIEW 23: ADMIN WEEKLY EMPLOYEE WORK SUMMARY (BATCH 72)
   ========================================================================== */

let currentWeeklyWorkSummaryData = null;
let currentWeeklyWorkSummaryMonday = null;

function getMondayOfWeekDateStr(d) {
  let dt;
  if (!d) {
    dt = new Date();
  } else if (typeof d === "string") {
    const parts = d.split("-");
    if (parts.length === 3) {
      dt = new Date(parseInt(parts[0], 10), parseInt(parts[1], 10) - 1, parseInt(parts[2], 10));
    } else {
      dt = new Date(d);
    }
  } else {
    dt = new Date(d.getTime());
  }
  const day = dt.getDay(); // 0 is Sun, 1 is Mon...
  const diff = dt.getDate() - day + (day === 0 ? -6 : 1);
  const mon = new Date(dt.getFullYear(), dt.getMonth(), diff);
  const year = mon.getFullYear();
  const month = String(mon.getMonth() + 1).padStart(2, "0");
  const date = String(mon.getDate()).padStart(2, "0");
  return `${year}-${month}-${date}`;
}

function shiftMondayByWeeks(mondayStr, weekOffset) {
  const parts = mondayStr.split("-");
  const dt = new Date(parseInt(parts[0], 10), parseInt(parts[1], 10) - 1, parseInt(parts[2], 10));
  dt.setDate(dt.getDate() + (weekOffset * 7));
  const year = dt.getFullYear();
  const month = String(dt.getMonth() + 1).padStart(2, "0");
  const date = String(dt.getDate()).padStart(2, "0");
  return `${year}-${month}-${date}`;
}

async function renderAdminWeeklyWorkSummaryView() {
  const container = dom.views.adminWeeklyWorkSummary;
  if (!container) return;

  if (!currentWeeklyWorkSummaryMonday) {
    currentWeeklyWorkSummaryMonday = getMondayOfWeekDateStr(new Date());
  }

  container.innerHTML = `
    <div class="view-header-bar">
      <div>
        <h2>Weekly Employee Work Summary</h2>
        <p class="text-muted">Admin-only weekly workforce audit: days worked, leaves, holidays, weekly offs, and unaccounted days</p>
      </div>
      <div class="header-actions" style="display:flex; gap:8px;">
        <button class="btn btn-secondary btn-sm" id="exportWeeklySummaryCsvBtn" onclick="exportWeeklySummaryData('csv')">
          📥 Export CSV
        </button>
      </div>
    </div>

    <!-- Week Selector & Filter Toolbar Card -->
    <div class="card" style="margin-bottom:16px;">
      <div class="card-body" style="padding:14px 18px;">
        <form id="weeklySummaryFilterForm" style="display:flex; flex-wrap:wrap; gap:12px; align-items:flex-end;">
          <div style="display:flex; gap:6px; align-items:flex-end;">
            <button type="button" class="btn btn-secondary btn-sm" id="weeklySummaryPrevWeekBtn" style="height:36px; padding:0 12px;" title="Previous Week">
              ◀ Prev Week
            </button>
            <button type="button" class="btn btn-secondary btn-sm" id="weeklySummaryCurrentWeekBtn" style="height:36px; padding:0 12px;" title="Current Week">
              Current Week
            </button>
            <button type="button" class="btn btn-secondary btn-sm" id="weeklySummaryNextWeekBtn" style="height:36px; padding:0 12px;" title="Next Week">
              Next Week ▶
            </button>
          </div>

          <div class="form-group" style="margin-bottom:0; min-width:180px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">Week Starting (Monday)</label>
            <input type="date" id="weeklySummaryDatePicker" value="${currentWeeklyWorkSummaryMonday}" class="form-control" style="font-size:0.82rem; padding:6px 10px;" required>
          </div>

          <div class="form-group" style="margin-bottom:0; min-width:200px;">
            <label style="font-size:0.75rem; font-weight:600; margin-bottom:4px; display:block;">Filter Employee</label>
            <select id="weeklySummaryEmployeeSelect" class="form-control" style="font-size:0.82rem; padding:6px 10px;">
              <option value="">All Workforce Personnel</option>
            </select>
          </div>

          <button type="submit" class="btn btn-primary btn-sm" id="generateWeeklySummaryBtn" style="height:36px; padding:0 16px;">
            <span>Generate Summary</span>
          </button>
        </form>
      </div>
    </div>

    <!-- Container for Metrics and Summary Table -->
    <div id="weeklySummaryResultContainer">
      <div class="empty-state-box"><div class="spinner"></div><p>Calculating weekly employee work summary...</p></div>
    </div>
  `;

  // Attach button event listeners
  document.getElementById("weeklySummaryPrevWeekBtn")?.addEventListener("click", () => {
    currentWeeklyWorkSummaryMonday = shiftMondayByWeeks(currentWeeklyWorkSummaryMonday, -1);
    const dateInput = document.getElementById("weeklySummaryDatePicker");
    if (dateInput) dateInput.value = currentWeeklyWorkSummaryMonday;
    fetchAndDisplayWeeklySummary();
  });

  document.getElementById("weeklySummaryCurrentWeekBtn")?.addEventListener("click", () => {
    currentWeeklyWorkSummaryMonday = getMondayOfWeekDateStr(new Date());
    const dateInput = document.getElementById("weeklySummaryDatePicker");
    if (dateInput) dateInput.value = currentWeeklyWorkSummaryMonday;
    fetchAndDisplayWeeklySummary();
  });

  document.getElementById("weeklySummaryNextWeekBtn")?.addEventListener("click", () => {
    currentWeeklyWorkSummaryMonday = shiftMondayByWeeks(currentWeeklyWorkSummaryMonday, 1);
    const dateInput = document.getElementById("weeklySummaryDatePicker");
    if (dateInput) dateInput.value = currentWeeklyWorkSummaryMonday;
    fetchAndDisplayWeeklySummary();
  });

  document.getElementById("weeklySummaryDatePicker")?.addEventListener("change", (e) => {
    if (e.target.value) {
      currentWeeklyWorkSummaryMonday = getMondayOfWeekDateStr(e.target.value);
      e.target.value = currentWeeklyWorkSummaryMonday;
    }
  });

  document.getElementById("weeklySummaryFilterForm")?.addEventListener("submit", (e) => {
    e.preventDefault();
    const dateInput = document.getElementById("weeklySummaryDatePicker");
    if (dateInput && dateInput.value) {
      currentWeeklyWorkSummaryMonday = getMondayOfWeekDateStr(dateInput.value);
      dateInput.value = currentWeeklyWorkSummaryMonday;
    }
    fetchAndDisplayWeeklySummary();
  });

  await populateWeeklySummaryEmployeeDropdown();
  await fetchAndDisplayWeeklySummary();
}

async function populateWeeklySummaryEmployeeDropdown() {
  const sel = document.getElementById("weeklySummaryEmployeeSelect");
  if (!sel) return;

  try {
    const employees = await apiRequest("/api/employees");
    if (Array.isArray(employees)) {
      sel.innerHTML = `<option value="">All Workforce Personnel (${employees.length})</option>` +
        employees.map(e => `<option value="${e.id}">${e.employeeCode} - ${e.firstName} ${e.lastName || ''}</option>`).join("");
    }
  } catch (err) {
    console.warn("Could not load employees for weekly summary filter:", err);
  }
}

async function fetchAndDisplayWeeklySummary() {
  const resultBox = document.getElementById("weeklySummaryResultContainer");
  if (!resultBox) return;

  resultBox.innerHTML = `<div class="empty-state-box"><div class="spinner"></div><p>Calculating weekly work days, leaves, holidays, and offs...</p></div>`;

  const weekStart = currentWeeklyWorkSummaryMonday || getMondayOfWeekDateStr(new Date());
  const employeeId = document.getElementById("weeklySummaryEmployeeSelect")?.value;

  const params = new URLSearchParams();
  if (weekStart) params.append("weekStart", weekStart);
  if (employeeId) params.append("employeeId", employeeId);

  try {
    const report = await apiRequest(`/api/admin/reports/weekly-work-summary?${params.toString()}`);
    currentWeeklyWorkSummaryData = report;

    const summaries = report.employeeSummaries || [];

    resultBox.innerHTML = `
      <!-- Aggregate Summary Cards -->
      <div class="metric-cards-grid" style="margin-bottom:20px;">
        <div class="metric-card">
          <div class="metric-icon" style="background:#ede9fe; color:#6d28d9;">👥</div>
          <div class="metric-details">
            <span class="metric-label">Total Employees</span>
            <strong class="metric-value">${report.totalEmployees || 0}</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#e0f2fe; color:#0284c7;">⏱️</div>
          <div class="metric-details">
            <span class="metric-label">Total Worked Days</span>
            <strong class="metric-value">${report.totalWorkedDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fee2e2; color:#991b1b;">🏖️</div>
          <div class="metric-details">
            <span class="metric-label">Total Leave Days</span>
            <strong class="metric-value">${report.totalLeaveDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#fef9c3; color:#854d0e;">📅</div>
          <div class="metric-details">
            <span class="metric-label">Total Holiday Days</span>
            <strong class="metric-value">${report.totalHolidayDays || 0} Days</strong>
          </div>
        </div>
        <div class="metric-card">
          <div class="metric-icon" style="background:#dcfce7; color:#16a34a;">🌴</div>
          <div class="metric-details">
            <span class="metric-label">Total Weekly Off Days</span>
            <strong class="metric-value">${report.totalWeeklyOffDays || 0} Days</strong>
          </div>
        </div>
      </div>

      <!-- Main Summary Table Card -->
      <div class="card">
        <div class="card-header" style="justify-content:space-between; align-items:center; flex-wrap:wrap; gap:10px;">
          <div>
            <h3>Weekly Work Summary (${formatDate(report.weekStartDate)} to ${formatDate(report.weekEndDate)})</h3>
            <span style="font-size:0.76rem; color:var(--text-muted);">${summaries.length} employees &bull; Week total: 7 calendar days per employee</span>
          </div>
          <div class="status-pill active"><span class="badge-dot"></span> Admin Audit Verified</div>
        </div>
        <div class="card-body" style="padding:0; overflow-x:auto;">
          <table class="data-table">
            <thead>
              <tr>
                <th>Employee ID</th>
                <th>Employee Name</th>
                <th>Gender</th>
                <th style="text-align:center;">Worked</th>
                <th style="text-align:center;">Leave</th>
                <th style="text-align:center;">Holiday</th>
                <th style="text-align:center;">Weekly Off</th>
                <th style="text-align:center;">Absent / Unassigned</th>
                <th style="text-align:center;">Total</th>
                <th style="text-align:right;">Daily Breakdown</th>
              </tr>
            </thead>
            <tbody>
              ${summaries.length === 0 ? `
                <tr><td colspan="10" style="text-align:center; padding:24px; color:var(--text-muted);">No workforce data found for the selected week.</td></tr>
              ` : summaries.map(s => `
                <tr>
                  <td><strong>${escapeHtml(s.employeeCode)}</strong></td>
                  <td>${escapeHtml(s.employeeName)}</td>
                  <td><span class="badge ${s.gender === 'FEMALE' ? 'rose' : 'indigo'}" style="font-size:0.7rem;">${escapeHtml(s.gender || 'OTHER')}</span></td>
                  <td style="text-align:center;"><strong style="color:var(--primary, #2563eb); font-size:0.95rem;">${s.workedDays}</strong></td>
                  <td style="text-align:center;"><span class="badge" style="background:#fee2e2; color:#991b1b; font-size:0.78rem;">${s.leaveDays}</span></td>
                  <td style="text-align:center;"><span class="badge" style="background:#fef3c7; color:#92400e; font-size:0.78rem;">${s.holidayDays}</span></td>
                  <td style="text-align:center;"><span class="badge" style="background:#dcfce7; color:#166534; font-size:0.78rem;">${s.weeklyOffDays}</span></td>
                  <td style="text-align:center;"><span class="badge" style="background:#f1f5f9; color:#64748b; font-size:0.78rem;">${s.absentDays}</span></td>
                  <td style="text-align:center; font-weight:600; font-size:0.88rem;">${s.totalDays} / 7</td>
                  <td style="text-align:right;">
                    <button class="btn btn-secondary btn-sm" onclick="openWeeklyWorkSummaryDetailModal(${s.employeeId})">
                      🔍 Breakdown
                    </button>
                  </td>
                </tr>
              `).join("")}
            </tbody>
          </table>
        </div>
      </div>
    `;
  } catch (err) {
    resultBox.innerHTML = `<div class="empty-state-box"><p style="color:var(--danger)">Error loading weekly work summary: ${escapeHtml(err.message)}</p></div>`;
  }
}

function openWeeklyWorkSummaryDetailModal(employeeId) {
  if (!currentWeeklyWorkSummaryData || !currentWeeklyWorkSummaryData.employeeSummaries) {
    toast("No active weekly summary data available", "warning");
    return;
  }

  const summary = currentWeeklyWorkSummaryData.employeeSummaries.find(s => s.employeeId === employeeId);
  if (!summary) {
    toast("Employee record not found in current summary", "warning");
    return;
  }

  const titleEl = document.getElementById("weeklyWorkSummaryDetailTitle");
  const subtitleEl = document.getElementById("weeklyWorkSummaryDetailSubtitle");
  const summaryBarEl = document.getElementById("weeklyWorkSummaryDetailSummaryBar");
  const wrapperEl = document.getElementById("weeklyWorkSummaryDetailTableWrapper");

  if (titleEl) titleEl.textContent = `${summary.employeeName} (${summary.employeeCode})`;
  if (subtitleEl) subtitleEl.textContent = `Week: ${formatDate(currentWeeklyWorkSummaryData.weekStartDate)} to ${formatDate(currentWeeklyWorkSummaryData.weekEndDate)}`;

  if (summaryBarEl) {
    summaryBarEl.innerHTML = `
      <div style="display:flex; flex-wrap:wrap; gap:10px; background:var(--bg-hover, #f8fafc); padding:10px 14px; border-radius:6px; border:1px solid var(--border-color, #e2e8f0); font-size:0.82rem;">
        <div>Worked: <strong style="color:var(--primary, #2563eb);">${summary.workedDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Leaves: <strong style="color:#dc2626;">${summary.leaveDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Holidays: <strong style="color:#d97706;">${summary.holidayDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Weekly Offs: <strong style="color:#16a34a;">${summary.weeklyOffDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Absent/Unassigned: <strong style="color:#64748b;">${summary.absentDays}</strong></div>
        <div style="color:var(--text-muted);">&bull;</div>
        <div>Total Accounted: <strong>${summary.totalDays} / 7</strong></div>
      </div>
    `;
  }

  if (wrapperEl) {
    const records = summary.dailyRecords || [];
    wrapperEl.innerHTML = `
      <table class="data-table">
        <thead>
          <tr>
            <th>Date</th>
            <th>Day</th>
            <th>Audit Status</th>
            <th>Shift / Assignment</th>
            <th>Remarks / Details</th>
          </tr>
        </thead>
        <tbody>
          ${records.map(r => {
            let catBadge = '';
            if (r.status === 'WORKED') {
              catBadge = '<span class="badge" style="background:#e0f2fe; color:#0369a1; font-weight:700;">WORKED</span>';
            } else if (r.status === 'HOLIDAY') {
              catBadge = '<span class="badge" style="background:#fef3c7; color:#92400e; font-weight:700;">OFFICIAL HOLIDAY</span>';
            } else if (r.status === 'LEAVE') {
              catBadge = '<span class="badge" style="background:#fee2e2; color:#991b1b; font-weight:700;">APPROVED LEAVE</span>';
            } else if (r.status === 'WEEKLY_OFF') {
              catBadge = '<span class="badge" style="background:#dcfce7; color:#166534; font-weight:700;">WEEKLY OFF</span>';
            } else {
              catBadge = '<span class="badge" style="background:#f1f5f9; color:#64748b;">ABSENT / UNASSIGNED</span>';
            }

            return `
              <tr>
                <td><strong>${formatDate(r.date)}</strong></td>
                <td><span class="badge" style="background:var(--bg-hover, #f1f5f9); color:var(--text-secondary); font-size:0.72rem;">${escapeHtml(r.dayOfWeek)}</span></td>
                <td>${catBadge}</td>
                <td>${escapeHtml(r.shiftName || '-')}</td>
                <td style="color:var(--text-muted); font-size:0.8rem;">${escapeHtml(r.remarks || '-')}</td>
              </tr>
            `;
          }).join("")}
        </tbody>
      </table>
    `;
  }

  openModal("weeklyWorkSummaryDetailModal");
}

function exportWeeklySummaryData(format) {
  if (!currentWeeklyWorkSummaryData || !currentWeeklyWorkSummaryData.employeeSummaries) {
    toast("No weekly work summary data to export. Please generate summary first.", "warning");
    return;
  }

  const summaries = currentWeeklyWorkSummaryData.employeeSummaries;
  const headers = ["Employee Code", "Employee Name", "Gender", "Worked Days", "Leave Days", "Holiday Days", "Weekly Off Days", "Absent Days", "Total Days Accounted"];
  const rows = summaries.map(s => [
    `"${s.employeeCode}"`,
    `"${s.employeeName}"`,
    `"${s.gender}"`,
    s.workedDays,
    s.leaveDays,
    s.holidayDays,
    s.weeklyOffDays,
    s.absentDays,
    s.totalDays
  ]);

  const csvContent = [headers.join(","), ...rows.map(r => r.join(","))].join("\n");
  const blob = new Blob([csvContent], { type: "text/csv;charset=utf-8;" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `WRMS_Weekly_Work_Summary_${currentWeeklyWorkSummaryData.weekStartDate}_to_${currentWeeklyWorkSummaryData.weekEndDate}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
  toast(`Weekly Work Summary exported as ${format.toUpperCase()}`, "success");
}

window.renderAdminWeeklyWorkSummaryView = renderAdminWeeklyWorkSummaryView;
window.openWeeklyWorkSummaryDetailModal = openWeeklyWorkSummaryDetailModal;
window.exportWeeklySummaryData = exportWeeklySummaryData;
window.viewVersionDetails = viewVersionDetails;
window.renderRosterVersionsView = renderRosterVersionsView;
window.confirmRestoreVersion = confirmRestoreVersion;
window.compareVersionsByIds = compareVersionsByIds;
