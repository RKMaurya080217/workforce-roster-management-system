/* ==========================================================================
   WRMS PHASE 4 — HISTORICAL ROSTER IMPORT WORKSPACE
   Admin-only module integrating with /api/admin/roster-imports/**
   ========================================================================== */
(function (global) {
  "use strict";

  const API_BASE = "/api/admin/roster-imports";
  const MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024;
  const ALLOWED_EXTENSIONS = new Set(["csv", "xls", "xlsx", "pdf", "jpg", "jpeg", "png"]);
  const IMAGE_EXTENSIONS = new Set(["jpg", "jpeg", "png"]);
  const ROWS_PER_PAGE = 40;
  const MATRIX_EMPLOYEES_PER_PAGE = 25;

  const hiState = {
    mode: "list", // "list" | "detail"
    page: 0,
    size: 10,
    statusFilter: "",
    listResponse: null,
    capabilities: null,
    summaryCounts: {
      total: null,
      PENDING_REVIEW: null,
      IMPORTED: null,
      ROLLED_BACK: null,
      FAILED: null
    },
    listLoading: false,
    listError: null,
    selectedFile: null,
    selectedPreviewUrl: null,
    sessionPreviewUrls: {},
    uploadNotes: "",
    uploadError: null,
    submittingUpload: false,
    currentBatch: null,
    detailLoading: false,
    detailError: null,
    conflictReport: null,
    conflictValidatedVersion: null,
    conflictValidatedAt: null,
    validating: false,
    validateError: null,
    previewLayout: "table", // "table" | "matrix"
    activeSheetFilter: "ALL",
    previewCellPage: 0,
    matrixRowPage: 0,
    verifiedEmployees: [],
    employeesLoaded: false,
    editTarget: null, // { sheetName, rowNumber, cellColumnIndex, cellDate, mode: "row"|"cell" }
    submittingDraft: false,
    draftError: null,
    versionConflictBanner: null,
    confirmModalOpen: false,
    submittingConfirm: false,
    confirmError: null,
    rollbackModalOpen: false,
    submittingRollback: false,
    rollbackError: null,
    operationBanner: null
  };

  function esc(val) {
    if (typeof global.escapeHTML === "function") {
      return global.escapeHTML(val);
    }
    if (val === null || val === undefined) return "";
    return String(val)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#039;");
  }

  function showToast(msg, type) {
    if (typeof global.toast === "function") {
      global.toast(esc(msg), type || "info");
    }
  }

  function getAppState() {
    try {
      if (typeof state !== "undefined" && state) return state;
    } catch (_) {}
    return global.state || null;
  }

  function getAppDom() {
    try {
      if (typeof dom !== "undefined" && dom) return dom;
    } catch (_) {}
    return global.dom || null;
  }

  function isAdminAuthorized() {
    const st = getAppState();
    const profile = st && st.profile;
    return Boolean(profile && profile.role === "ROLE_ADMIN");
  }

  function getAuthToken() {
    const st = getAppState();
    if (st && st.token) return st.token;
    try {
      return sessionStorage.getItem("wrmsToken");
    } catch (_) {
      return null;
    }
  }

  function formatBytes(bytes) {
    if (bytes === null || bytes === undefined || isNaN(bytes)) return "0 B";
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
  }

  function formatTimestamp(ts) {
    if (!ts) return "-";
    if (typeof global.formatDateTime === "function") {
      try {
        return global.formatDateTime(ts);
      } catch (_) {}
    }
    return String(ts).replace("T", " ").substring(0, 19);
  }

  function formatDayName(dateStr) {
    if (!dateStr) return "-";
    const parts = String(dateStr).split("-");
    if (parts.length !== 3) return "-";
    const d = new Date(Number(parts[0]), Number(parts[1]) - 1, Number(parts[2]));
    if (isNaN(d.getTime())) return "-";
    return d.toLocaleDateString("en-US", { weekday: "short" });
  }

  function extractFileExtension(filename) {
    if (!filename || typeof filename !== "string") return "";
    const dot = filename.lastIndexOf(".");
    if (dot < 0 || dot === filename.length - 1) return "";
    return filename.substring(dot + 1).toLowerCase();
  }

  function validateFileSelectionClient(file) {
    if (!file) return "Please choose a CSV, XLS, XLSX, PDF, JPG, JPEG, or PNG file to upload.";
    const ext = extractFileExtension(file.name);
    if (!ALLOWED_EXTENSIONS.has(ext)) {
      return `Unsupported file extension '${ext ? "." + ext : "(none)"}'. Supported: .csv, .xls, .xlsx, .pdf, .jpg, .jpeg, .png.`;
    }
    if (file.size <= 0) {
      return `Selected file '${file.name}' is empty (0 bytes).`;
    }
    const maxBytes = (hiState.capabilities && hiState.capabilities.maxFileSizeBytes) || MAX_FILE_SIZE_BYTES;
    if (file.size > maxBytes) {
      return `Selected file '${file.name}' (${formatBytes(file.size)}) exceeds the ${formatBytes(maxBytes)} upload limit.`;
    }
    return null;
  }

  function revokeSelectedPreview() {
    if (hiState.selectedPreviewUrl && typeof URL !== "undefined" && typeof URL.revokeObjectURL === "function") {
      try {
        URL.revokeObjectURL(hiState.selectedPreviewUrl);
      } catch (_) {}
    }
    hiState.selectedPreviewUrl = null;
  }

  function createObjectUrlSafe(file) {
    if (!file || typeof URL === "undefined" || typeof URL.createObjectURL !== "function") return null;
    try {
      return URL.createObjectURL(file);
    } catch (_) {
      return null;
    }
  }

  async function hiRequest(endpoint, options = {}) {
    const headers = { Accept: "application/json", ...(options.headers || {}) };
    const token = getAuthToken();
    if (token) {
      headers["Authorization"] = `Bearer ${token}`;
    }
    let fetchBody = options.body;
    const isFormData = typeof FormData !== "undefined" && fetchBody instanceof FormData;
    if (fetchBody && !isFormData && typeof fetchBody !== "string") {
      headers["Content-Type"] = "application/json";
      fetchBody = JSON.stringify(fetchBody);
    }

    const controller = new AbortController();
    const timeoutMs = options.timeout || 30000;
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    let response;
    try {
      response = await fetch(endpoint, {
        method: (options.method || "GET").toUpperCase(),
        headers,
        body: fetchBody,
        signal: controller.signal
      });
    } catch (networkErr) {
      clearTimeout(timer);
      const isTimeout = networkErr && networkErr.name === "AbortError";
      const err = new Error(
        isTimeout
          ? "Request timed out. Reload the batch status before retrying a confirmation or rollback."
          : "Network interruption occurred. Verify server connectivity and reload the batch status before retrying."
      );
      err.status = 0;
      err.isNetwork = true;
      throw err;
    } finally {
      clearTimeout(timer);
    }

    if (response.status === 401) {
      if (typeof global.handleLogout === "function") {
        global.handleLogout();
      }
      const err = new Error("Session expired or unauthorized (HTTP 401). Please sign in again.");
      err.status = 401;
      throw err;
    }

    const text = await response.text();
    let payload = null;
    if (text && text.trim()) {
      try {
        payload = JSON.parse(text);
      } catch (_) {
        payload = null;
      }
    }

    if (!response.ok) {
      let msg = "";
      if (payload) {
        if (payload.validationErrors && typeof payload.validationErrors === "object") {
          msg = Object.values(payload.validationErrors).join(", ");
        } else if (payload.message) {
          msg = payload.message;
        } else if (payload.error) {
          msg = payload.error;
        }
      }
      if (!msg) {
        if (response.status === 403) msg = "Access denied: Administrator role required (HTTP 403).";
        else if (response.status === 404) msg = "Requested import batch was not found (HTTP 404).";
        else if (response.status === 409) msg = "Concurrent modification conflict detected. Reload latest batch version.";
        else if (response.status === 413) msg = "Uploaded file exceeds server request limit (HTTP 413). Maximum is 10 MB.";
        else if (response.status === 415) msg = "Unsupported media/file type rejected by server (HTTP 415).";
        else if (response.status >= 500) msg = "Unexpected server error occurred while processing import request (HTTP 500).";
        else msg = `Request failed (HTTP ${response.status}).`;
      }
      const err = new Error(msg);
      err.status = response.status;
      err.payload = payload;
      throw err;
    }

    return payload;
  }

  function isVersionConflictError(err) {
    if (!err) return false;
    return err.status === 409 || /concurrent modification|expected version|optimistic/i.test(err.message || "");
  }

  function getContainer() {
    const appDom = getAppDom();
    return (appDom && appDom.views && appDom.views.historicalImport)
      || document.getElementById("viewHistoricalImport");
  }

  async function ensureVerifiedEmployeesLoaded() {
    if (hiState.employeesLoaded && hiState.verifiedEmployees.length > 0) return;
    try {
      const list = await hiRequest("/api/employees");
      if (Array.isArray(list)) {
        hiState.verifiedEmployees = list.slice().sort((a, b) =>
          (a.employeeCode || "").localeCompare(b.employeeCode || "")
        );
        hiState.employeesLoaded = true;
      }
    } catch (_) {
      // Leave existing cache empty if unavailable
    }
  }

  async function renderHistoricalImportView() {
    const container = getContainer();
    if (!container) return;

    if (!isAdminAuthorized()) {
      container.innerHTML = `
        <div class="card hi-card hi-access-denied" role="alert">
          <div class="hi-status-pill hi-pill-red">Access Restricted</div>
          <h2>Administrator Access Required</h2>
          <p>Historical Roster Import is restricted to authorized WRMS Administrators.</p>
        </div>
      `;
      return;
    }

    if (hiState.mode === "detail" && hiState.currentBatch) {
      renderWorkspace();
      return;
    }
    hiState.mode = "list";
    await loadDashboardData();
  }

  async function loadDashboardData() {
    hiState.listLoading = true;
    hiState.listError = null;
    renderWorkspace();

    const params = new URLSearchParams({
      page: String(hiState.page),
      size: String(hiState.size)
    });
    if (hiState.statusFilter) {
      params.set("status", hiState.statusFilter);
    }

    try {
      const [pageData, allCount, pendingCount, importedCount, rolledBackCount, failedCount, caps] = await Promise.all([
        hiRequest(`${API_BASE}?${params.toString()}`),
        hiRequest(`${API_BASE}?page=0&size=1`).catch(() => null),
        hiRequest(`${API_BASE}?page=0&size=1&status=PENDING_REVIEW`).catch(() => null),
        hiRequest(`${API_BASE}?page=0&size=1&status=IMPORTED`).catch(() => null),
        hiRequest(`${API_BASE}?page=0&size=1&status=ROLLED_BACK`).catch(() => null),
        hiRequest(`${API_BASE}?page=0&size=1&status=FAILED`).catch(() => null),
        hiRequest(`${API_BASE}/capabilities`).catch(() => null)
      ]);
      hiState.listResponse = pageData;
      if (caps) hiState.capabilities = caps;
      hiState.summaryCounts = {
        total: allCount && typeof allCount.totalElements === "number" ? allCount.totalElements : null,
        PENDING_REVIEW: pendingCount && typeof pendingCount.totalElements === "number" ? pendingCount.totalElements : null,
        IMPORTED: importedCount && typeof importedCount.totalElements === "number" ? importedCount.totalElements : null,
        ROLLED_BACK: rolledBackCount && typeof rolledBackCount.totalElements === "number" ? rolledBackCount.totalElements : null,
        FAILED: failedCount && typeof failedCount.totalElements === "number" ? failedCount.totalElements : null
      };
    } catch (err) {
      hiState.listError = err.message || "Failed to load historical import batches.";
    } finally {
      hiState.listLoading = false;
      renderWorkspace();
    }
  }

  async function openBatchDetail(batchId) {
    hiState.mode = "detail";
    hiState.detailLoading = true;
    hiState.detailError = null;
    hiState.validateError = null;
    hiState.draftError = null;
    hiState.confirmError = null;
    hiState.rollbackError = null;
    hiState.versionConflictBanner = null;
    hiState.editTarget = null;
    hiState.confirmModalOpen = false;
    hiState.rollbackModalOpen = false;
    hiState.activeSheetFilter = "ALL";
    hiState.previewCellPage = 0;
    hiState.matrixRowPage = 0;
    renderWorkspace();

    try {
      const [batch] = await Promise.all([
        hiRequest(`${API_BASE}/${batchId}`),
        ensureVerifiedEmployeesLoaded()
      ]);
      hiState.currentBatch = batch;
      if (hiState.conflictValidatedVersion !== batch.version) {
        hiState.conflictReport = null;
        hiState.conflictValidatedVersion = null;
        hiState.conflictValidatedAt = null;
      }
    } catch (err) {
      hiState.detailError = err.message || "Unable to load batch details.";
    } finally {
      hiState.detailLoading = false;
      renderWorkspace();
    }
  }

  function batchStatusBadge(status) {
    switch (status) {
      case "PENDING_REVIEW":
        return `<span class="hi-status-pill hi-pill-yellow">Pending Review</span>`;
      case "IMPORTED":
        return `<span class="hi-status-pill hi-pill-green">Imported</span>`;
      case "ROLLED_BACK":
        return `<span class="hi-status-pill hi-pill-grey">Rolled Back</span>`;
      case "FAILED":
        return `<span class="hi-status-pill hi-pill-red">Failed</span>`;
      default:
        return `<span class="hi-status-pill hi-pill-grey">${esc(status || "Unknown")}</span>`;
    }
  }

  function cellStatusBadge(validationStatus) {
    switch (validationStatus) {
      case "VALID":
        return `<span class="hi-status-pill hi-pill-green">Valid</span>`;
      case "NEEDS_REVIEW":
      case "AMBIGUOUS":
        return `<span class="hi-status-pill hi-pill-yellow">Warning / Review</span>`;
      case "UNKNOWN":
        return `<span class="hi-status-pill hi-pill-red">Blocking Error</span>`;
      case "BLANK":
      default:
        return `<span class="hi-status-pill hi-pill-grey">Unresolved / Blank</span>`;
    }
  }

  function employeeMatchBadge(match) {
    const status = match && match.status ? match.status : "UNMATCHED";
    switch (status) {
      case "EXACT_CODE":
        return `<span class="hi-status-pill hi-pill-green">Exact Code</span>`;
      case "EXACT_EMAIL":
        return `<span class="hi-status-pill hi-pill-green">Exact Email</span>`;
      case "EXACT_NAME":
        return `<span class="hi-status-pill hi-pill-green">Exact Name</span>`;
      case "FUZZY_SUGGESTION":
        return `<span class="hi-status-pill hi-pill-yellow">Fuzzy Suggestion (Review)</span>`;
      case "AMBIGUOUS":
        return `<span class="hi-status-pill hi-pill-red">Ambiguous Name</span>`;
      case "UNMATCHED":
      default:
        return `<span class="hi-status-pill hi-pill-red">Unmatched Employee</span>`;
    }
  }

  function confidenceBadge(level, score) {
    const pct = (score !== null && score !== undefined && !isNaN(score))
      ? ` (${Math.round(Number(score) * 100)}%)`
      : "";
    switch (level) {
      case "HIGH":
        return `<span class="hi-status-pill hi-pill-green">High Conf${esc(pct)}</span>`;
      case "MEDIUM":
        return `<span class="hi-status-pill hi-pill-yellow">Medium Conf${esc(pct)}</span>`;
      case "LOW":
        return `<span class="hi-status-pill hi-pill-red">Low Conf${esc(pct)}</span>`;
      default:
        return `<span class="hi-status-pill hi-pill-grey">Unverified</span>`;
    }
  }

  function renderWorkspace() {
    const container = getContainer();
    if (!container) return;
    if (!isAdminAuthorized()) return;

    if (hiState.mode === "detail") {
      container.innerHTML = renderDetailShell();
    } else {
      container.innerHTML = renderDashboardShell();
    }
    bindWorkspaceEvents();
  }

  function renderDashboardShell() {
    const counts = hiState.summaryCounts;
    const fmtCount = v => (v === null || v === undefined ? "—" : String(v));
    const list = hiState.listResponse;
    const rows = list && Array.isArray(list.content) ? list.content : [];

    return `
      <div class="hi-workspace">
        <div class="hi-kpi-grid" aria-label="Historical Import Summary">
          <div class="card hi-kpi-card">
            <span class="hi-kpi-label">Total Import Batches</span>
            <strong class="hi-kpi-value">${fmtCount(counts.total)}</strong>
          </div>
          <div class="card hi-kpi-card hi-kpi-warn">
            <span class="hi-kpi-label">Pending Review</span>
            <strong class="hi-kpi-value">${fmtCount(counts.PENDING_REVIEW)}</strong>
          </div>
          <div class="card hi-kpi-card hi-kpi-ok">
            <span class="hi-kpi-label">Successfully Imported</span>
            <strong class="hi-kpi-value">${fmtCount(counts.IMPORTED)}</strong>
          </div>
          <div class="card hi-kpi-card hi-kpi-muted">
            <span class="hi-kpi-label">Rolled Back</span>
            <strong class="hi-kpi-value">${fmtCount(counts.ROLLED_BACK)}</strong>
          </div>
          <div class="card hi-kpi-card hi-kpi-err">
            <span class="hi-kpi-label">Failed Imports</span>
            <strong class="hi-kpi-value">${fmtCount(counts.FAILED)}</strong>
          </div>
        </div>

        ${renderUploadCard()}

        <div class="card hi-card">
          <div class="hi-section-header">
            <div>
              <h2>Import Batch History</h2>
              <p class="hi-subtext">Review staged uploads, verify conflicts before committing, or roll back confirmed historical batches.</p>
            </div>
            <div class="hi-toolbar">
              <label for="hiStatusFilterSelect" class="sr-only">Filter by batch status</label>
              <select id="hiStatusFilterSelect" class="hi-select" aria-label="Filter batches by status">
                <option value="" ${hiState.statusFilter === "" ? "selected" : ""}>All Statuses</option>
                <option value="PENDING_REVIEW" ${hiState.statusFilter === "PENDING_REVIEW" ? "selected" : ""}>Pending Review</option>
                <option value="IMPORTED" ${hiState.statusFilter === "IMPORTED" ? "selected" : ""}>Imported</option>
                <option value="ROLLED_BACK" ${hiState.statusFilter === "ROLLED_BACK" ? "selected" : ""}>Rolled Back</option>
                <option value="FAILED" ${hiState.statusFilter === "FAILED" ? "selected" : ""}>Failed</option>
              </select>
              <button type="button" id="hiRefreshListBtn" class="btn btn-secondary btn-sm" ${hiState.listLoading ? "disabled" : ""}>Refresh</button>
            </div>
          </div>

          ${hiState.listLoading ? `<div class="empty-state-box"><div class="spinner"></div><p>Loading historical import batches...</p></div>` : ""}
          ${!hiState.listLoading && hiState.listError ? `
            <div class="hi-alert hi-alert-error" role="alert">
              <strong>Unable to load batches:</strong> ${esc(hiState.listError)}
            </div>
          ` : ""}
          ${!hiState.listLoading && !hiState.listError && rows.length === 0 ? `
            <div class="empty-state-box">
              <p><strong>No historical import batches found</strong>${hiState.statusFilter ? ` for status <code>${esc(hiState.statusFilter)}</code>` : ""}.</p>
              <p class="hi-subtext">Upload a CSV, XLS, or XLSX historical roster file above to create a reviewable staging batch.</p>
            </div>
          ` : ""}
          ${!hiState.listLoading && !hiState.listError && rows.length > 0 ? `
            <div class="table-responsive">
              <table class="data-table hi-table">
                <thead>
                  <tr>
                    <th>Batch Code</th>
                    <th>Source File</th>
                    <th>Format</th>
                    <th>Uploaded By</th>
                    <th>Upload Date</th>
                    <th>Status</th>
                    <th>Cycles</th>
                    <th>Assignments</th>
                    <th>Action</th>
                  </tr>
                </thead>
                <tbody>
                  ${rows.map(b => `
                    <tr>
                      <td><code>${esc(b.batchCode)}</code></td>
                      <td>${esc(b.sourceFilename)}</td>
                      <td><span class="hi-format-tag">${esc(b.sourceFormat)}</span></td>
                      <td>${esc(b.uploadedBy)}</td>
                      <td>${esc(formatTimestamp(b.uploadedAt))}</td>
                      <td>${batchStatusBadge(b.status)}</td>
                      <td>${b.importedCyclesCount ?? 0}</td>
                      <td>${b.importedAssignmentsCount ?? 0}</td>
                      <td class="hi-actions-cell">
                        <button type="button" class="btn btn-primary btn-xs hi-open-batch-btn" data-batch-id="${b.id}">
                          ${b.status === "PENDING_REVIEW" ? "Review Draft" : "View Details"}
                        </button>
                        ${b.status === "IMPORTED" ? `
                          <button type="button" class="btn btn-danger btn-xs hi-quick-rollback-btn" data-batch-id="${b.id}">
                            Rollback
                          </button>
                        ` : ""}
                      </td>
                    </tr>
                  `).join("")}
                </tbody>
              </table>
            </div>
            <div class="hi-pagination-bar">
              <span class="hi-subtext">
                Page ${(list.page || 0) + 1} of ${Math.max(1, list.totalPages || 1)} (${list.totalElements ?? rows.length} total batch(es))
              </span>
              <div class="hi-pagination-controls">
                <button type="button" id="hiPrevPageBtn" class="btn btn-secondary btn-xs" ${list.first ? "disabled" : ""}>Previous</button>
                <button type="button" id="hiNextPageBtn" class="btn btn-secondary btn-xs" ${list.last ? "disabled" : ""}>Next</button>
              </div>
            </div>
          ` : ""}
        </div>
      </div>
    `;
  }

  function renderUploadCard() {
    const f = hiState.selectedFile;
    const ext = f ? extractFileExtension(f.name) : "";
    const caps = hiState.capabilities;
    const maxPages = caps && caps.maxPdfPages ? caps.maxPdfPages : 25;
    const maxW = caps && caps.maxImageWidth ? caps.maxImageWidth : 6000;
    const maxH = caps && caps.maxImageHeight ? caps.maxImageHeight : 6000;
    const ocrAvailable = caps ? Boolean(caps.ocrAvailable) : null;

    return `
      <div class="card hi-card">
        <div class="hi-section-header">
          <div>
            <h2>Upload Historical Roster File (Staging Only)</h2>
            <p class="hi-subtext">
              Supported: <strong>.csv, .xls, .xlsx, .pdf, .jpg, .jpeg, .png</strong>
              &bull; Limits: max <strong>10 MB</strong>, PDF up to <strong>${maxPages} pages</strong>, Images up to <strong>${maxW}&times;${maxH}px</strong>.
              Uploads always enter <code>PENDING_REVIEW</code>.
            </p>
          </div>
          <div class="hi-cap-pills">
            ${ocrAvailable === true
              ? `<span class="hi-status-pill hi-pill-green">OCR Ready (Tesseract)</span>`
              : ocrAvailable === false
                ? `<span class="hi-status-pill hi-pill-yellow">OCR Unavailable</span>`
                : `<span class="hi-status-pill hi-pill-grey">Checking OCR...</span>`}
            <span class="hi-status-pill hi-pill-grey">AI Vision: Disabled</span>
          </div>
        </div>

        ${ocrAvailable === false && caps ? `
          <div class="hi-alert hi-alert-warn" role="status">
            <strong>OCR Notice:</strong> ${esc(caps.ocrStatusMessage || "Local Tesseract OCR is not configured.")}
            ${Array.isArray(caps.ocrSetupInstructions) && caps.ocrSetupInstructions.length > 0 ? `
              <ul class="hi-setup-list">${caps.ocrSetupInstructions.map(step => `<li>${esc(step)}</li>`).join("")}</ul>
            ` : ""}
          </div>
        ` : ""}

        <div id="hiDropzone" class="hi-dropzone ${f ? "has-file" : ""}" tabindex="0" role="button" aria-label="Select or drag and drop historical roster file">
          <input type="file" id="hiFileInput" accept=".csv,.xls,.xlsx,.pdf,.jpg,.jpeg,.png" class="hi-file-input" aria-label="Choose CSV, Excel, PDF, or image file">
          ${f ? `
            <div class="hi-selected-file">
              ${IMAGE_EXTENSIONS.has(ext) && hiState.selectedPreviewUrl ? `
                <img src="${esc(hiState.selectedPreviewUrl)}" alt="Selected roster screenshot preview" class="hi-upload-thumb">
              ` : ""}
              <strong>${esc(f.name)}</strong>
              <span class="hi-subtext">${formatBytes(f.size)} &bull; ${esc(ext.toUpperCase())} &bull; Ready to stage</span>
              <button type="button" id="hiClearFileBtn" class="btn btn-outline btn-xs" ${hiState.submittingUpload ? "disabled" : ""}>Clear File</button>
            </div>
          ` : `
            <div class="hi-dropzone-prompt">
              <strong>Drag &amp; drop historical roster file here</strong>
              <span class="hi-subtext">or click to browse (.csv, .xls, .xlsx, .pdf, .jpg, .jpeg, .png up to 10 MB)</span>
            </div>
          `}
        </div>

        <div class="hi-upload-controls">
          <div class="hi-field-grow">
            <label for="hiUploadNotes" class="hi-label">Batch Notes (Optional)</label>
            <input type="text" id="hiUploadNotes" class="hi-input" maxlength="500" placeholder="e.g. January 2025 Operations Historical Roster" value="${esc(hiState.uploadNotes)}" ${hiState.submittingUpload ? "disabled" : ""}>
          </div>
          <div class="hi-upload-btn-wrap">
            <button type="button" id="hiUploadSubmitBtn" class="btn btn-primary" ${(!f || hiState.submittingUpload) ? "disabled" : ""}>
              ${hiState.submittingUpload ? "Uploading & Extracting..." : "Stage Historical File"}
            </button>
          </div>
        </div>

        ${hiState.uploadError ? `
          <div class="hi-alert hi-alert-error" role="alert">
            <strong>Upload / Extraction Rejected:</strong> ${esc(hiState.uploadError)}
          </div>
        ` : ""}
      </div>
    `;
  }

  function renderDetailShell() {
    if (hiState.detailLoading) {
      return `
        <div class="card hi-card">
          <div class="empty-state-box"><div class="spinner"></div><p>Loading historical batch details...</p></div>
        </div>
      `;
    }
    if (hiState.detailError || !hiState.currentBatch) {
      return `
        <div class="card hi-card">
          <button type="button" id="hiBackToListBtn" class="btn btn-secondary btn-sm">&larr; Back to Import History</button>
          <div class="hi-alert hi-alert-error" style="margin-top:14px;" role="alert">
            <strong>Error:</strong> ${esc(hiState.detailError || "Batch details unavailable.")}
          </div>
        </div>
      `;
    }

    const b = hiState.currentBatch;
    const isPending = b.status === "PENDING_REVIEW";
    const isImported = b.status === "IMPORTED";
    const roster = b.extractedRoster || { sheetNames: [], detectedDates: [], rows: [] };
    const val = b.validationResult || {};
    const report = hiState.conflictReport;
    const validationFresh = Boolean(report && hiState.conflictValidatedVersion === b.version);

    return `
      <div class="hi-workspace">
        <div class="hi-detail-topbar">
          <div class="hi-detail-nav-group">
            <button type="button" id="hiBackToListBtn" class="btn btn-secondary btn-sm">&larr; Back to History</button>
            <button type="button" id="hiReloadBatchBtn" class="btn btn-outline btn-sm">Reload Batch (v${b.version ?? 0})</button>
          </div>
          <div class="hi-detail-action-group">
            ${isPending ? `
              <button type="button" id="hiValidateBtn" class="btn btn-primary btn-sm" ${hiState.validating ? "disabled" : ""}>
                ${hiState.validating ? "Validating..." : "Validate Import"}
              </button>
              <button type="button" id="hiOpenConfirmModalBtn" class="btn btn-success btn-sm" ${(!validationFresh || !report.canConfirm || hiState.submittingConfirm) ? "disabled" : ""}>
                Confirm Historical Import
              </button>
            ` : ""}
            ${isImported ? `
              <button type="button" id="hiOpenRollbackModalBtn" class="btn btn-danger btn-sm" ${hiState.submittingRollback ? "disabled" : ""}>
                Rollback Batch
              </button>
            ` : ""}
          </div>
        </div>

        ${hiState.operationBanner ? `
          <div class="hi-alert hi-alert-${esc(hiState.operationBanner.type)}" role="status">
            ${esc(hiState.operationBanner.message)}
          </div>
        ` : ""}

        ${hiState.versionConflictBanner ? `
          <div class="hi-alert hi-alert-warn" role="alert">
            <strong>Concurrent Draft Update Detected:</strong> ${esc(hiState.versionConflictBanner)}
          </div>
        ` : ""}

        ${renderBatchMetadataCard(b, roster, val)}
        ${renderSourceInspectionCard(b, roster)}
        ${renderValidationAndConflictPanel(b, report, validationFresh)}
        ${hiState.editTarget && isPending ? renderCorrectionPanel(b) : ""}
        ${renderPreviewGridCard(b, roster)}
        ${hiState.confirmModalOpen ? renderConfirmModal(b, report) : ""}
        ${hiState.rollbackModalOpen ? renderRollbackModal(b) : ""}
      </div>
    `;
  }

  function renderBatchMetadataCard(b, roster, val) {
    const dates = roster.detectedDates || [];
    const dateRange = dates.length > 0 ? `${dates[0]} to ${dates[dates.length - 1]}` : "-";
    const totalRows = val.totalRows ?? (roster.rows ? roster.rows.length : 0);
    const validCells = val.validCells ?? 0;
    const totalCells = val.totalCells ?? 0;
    const invalidCells = (val.unknownShiftCells ?? 0) + (val.reviewRequiredCells ?? 0);
    const unresolvedCount = (val.unmatchedEmployees ?? 0) + (val.ambiguousEmployees ?? 0) + (val.fuzzySuggestedEmployees ?? 0) + invalidCells;
    const srcMeta = roster.sourceMetadata || null;
    const extractionWarnCodes = new Set(["OCR_UNAVAILABLE", "SCANNED_PAGE_REQUIRES_OCR", "LOW_CONFIDENCE_EXTRACTION", "UNREADABLE_CONTENT", "INCONSISTENT_TABLE", "UNSUPPORTED_LAYOUT"]);
    const extractionWarnings = (val.issues || []).filter(i => extractionWarnCodes.has(i.code));
    const blockingPageIssues = new Set(
      (val.issues || [])
        .filter(i => i.severity === "ERROR" && (i.code === "OCR_UNAVAILABLE" || i.code === "SCANNED_PAGE_REQUIRES_OCR" || i.code === "UNREADABLE_CONTENT" || i.code === "UNSUPPORTED_LAYOUT"))
        .map(i => i.sheetName || "")
    );
    const incompletePages = (roster.sourcePages || []).filter(p =>
      (p.requiresOcr && !p.ocrExecuted) || p.extractedRowCount === 0 || blockingPageIssues.has(p.sourceLabel || `Page ${p.pageNumber}`)
    );

    return `
      <div class="card hi-card">
        <div class="hi-section-header">
          <div>
            <h2>Batch <code>${esc(b.batchCode)}</code> &bull; ${batchStatusBadge(b.status)} ${srcMeta && srcMeta.overallConfidence ? confidenceBadge(srcMeta.overallConfidence, srcMeta.confidenceScore) : ""}</h2>
            <p class="hi-subtext">
              Source: <strong>${esc(b.sourceFilename)}</strong> (${esc(b.sourceFormat)}, ${formatBytes(b.fileSizeBytes)})
              &bull; Extractor: <code>${esc(b.extractionMethod)}</code>
              ${srcMeta && srcMeta.totalPages ? `&bull; Pages: <strong>${srcMeta.totalPages}</strong> (${srcMeta.digitalPages ?? 0} digital, ${srcMeta.scannedPages ?? 0} scanned)` : ""}
              ${srcMeta && srcMeta.imageWidth ? `&bull; Image: <strong>${srcMeta.imageWidth}&times;${srcMeta.imageHeight}px</strong>` : ""}
              &bull; Draft Version: <code>v${b.version ?? 0}</code>
            </p>
          </div>
        </div>

        ${incompletePages.length > 0 ? `
          <div class="hi-alert hi-alert-error" role="alert" style="margin-bottom:12px;">
            <strong>Incomplete Source Extraction (${incompletePages.length} page(s) omitted or unparsed):</strong>
            Confirmation is blocked to prevent saving partial historical rosters.
            <ul class="hi-setup-list">${incompletePages.map(p => `<li><strong>${esc(p.sourceLabel || `Page ${p.pageNumber}`)}:</strong> ${esc(p.requiresOcr && !p.ocrExecuted ? "OCR did not execute" : "0 roster rows extracted")}${p.warningMessage ? ` — ${esc(p.warningMessage)}` : ""}</li>`).join("")}</ul>
          </div>
        ` : ""}

        ${extractionWarnings.length > 0 ? `
          <div class="hi-alert hi-alert-warn" role="status" style="margin-bottom:12px;">
            <strong>Source Extraction Warnings (${extractionWarnings.length}):</strong>
            <ul class="hi-setup-list">${extractionWarnings.slice(0, 8).map(w => `<li>[${esc(w.code)}] ${w.sheetName ? esc(w.sheetName) + ": " : ""}${esc(w.message)}</li>`).join("")}</ul>
          </div>
        ` : ""}

        <div class="hi-meta-grid">
          <div><span class="hi-meta-k">Uploaded By</span><strong>${esc(b.uploadedBy)}</strong></div>
          <div><span class="hi-meta-k">Uploaded At</span><strong>${esc(formatTimestamp(b.uploadedAt))}</strong></div>
          <div><span class="hi-meta-k">Date Span</span><strong>${esc(dateRange)}</strong></div>
          <div><span class="hi-meta-k">SHA-256 Checksum</span><code title="${esc(b.sourceSha256)}">${esc((b.sourceSha256 || "").substring(0, 16))}...</code></div>
          <div><span class="hi-meta-k">Confirmed By / At</span><strong>${b.confirmedBy ? `${esc(b.confirmedBy)} (${esc(formatTimestamp(b.confirmedAt))})` : "Not Confirmed"}</strong></div>
          <div><span class="hi-meta-k">Imported Counts</span><strong>${b.importedCyclesCount ?? 0} cycle(s), ${b.importedAssignmentsCount ?? 0} assignment(s)</strong></div>
          ${b.status === "ROLLED_BACK" ? `
            <div><span class="hi-meta-k">Rolled Back By / At</span><strong>${esc(b.rolledBackBy)} (${esc(formatTimestamp(b.rolledBackAt))})</strong></div>
            <div><span class="hi-meta-k">Rollback Reason</span><strong>${esc(b.rollbackReason || "-")}</strong></div>
          ` : ""}
          ${b.notes ? `<div><span class="hi-meta-k">Notes</span><strong>${esc(b.notes)}</strong></div>` : ""}
        </div>

        <div class="hi-stat-strip">
          <div class="hi-stat-chip"><span>Extracted Rows</span><strong>${totalRows}</strong></div>
          <div class="hi-stat-chip hi-stat-green"><span>Valid Cells</span><strong>${validCells} / ${totalCells}</strong></div>
          <div class="hi-stat-chip hi-stat-yellow"><span>Review / Unknown Shifts</span><strong>${invalidCells}</strong></div>
          <div class="hi-stat-chip"><span>Warnings</span><strong>${val.warningCount ?? 0}</strong></div>
          <div class="hi-stat-chip ${((val.unmatchedEmployees ?? 0) > 0) ? "hi-stat-red" : ""}"><span>Unmatched Employees</span><strong>${val.unmatchedEmployees ?? 0}</strong></div>
          <div class="hi-stat-chip ${((val.ambiguousEmployees ?? 0) > 0) ? "hi-stat-red" : ""}"><span>Ambiguous Employees</span><strong>${val.ambiguousEmployees ?? 0}</strong></div>
          <div class="hi-stat-chip"><span>Unknown Shifts</span><strong>${val.unknownShiftCells ?? 0}</strong></div>
          <div class="hi-stat-chip ${unresolvedCount > 0 ? "hi-stat-yellow" : ""}"><span>Unresolved Items</span><strong>${unresolvedCount}</strong></div>
          <div class="hi-stat-chip"><span>Duplicate Records</span><strong>${val.duplicateRowCount ?? 0}</strong></div>
        </div>
      </div>
    `;
  }

  function renderSourceInspectionCard(b, roster) {
    const pages = (roster && Array.isArray(roster.sourcePages)) ? roster.sourcePages : [];
    const sessionPreview = hiState.sessionPreviewUrls[b.id] || null;
    const isPdfOrImage = b.sourceFormat === "PDF" || b.sourceFormat === "PNG" || b.sourceFormat === "JPG" || b.sourceFormat === "JPEG";
    if (!isPdfOrImage && pages.length === 0 && !sessionPreview) {
      return "";
    }

    return `
      <div class="card hi-card">
        <div class="hi-section-header">
          <div>
            <h2>Source Provenance &amp; Raw Extraction Inspection</h2>
            <p class="hi-subtext">Compare original document source pages/preview with raw extracted lines and confidence levels before confirming.</p>
          </div>
        </div>

        <div class="hi-source-split ${sessionPreview ? "" : "hi-source-single"}">
          ${sessionPreview ? `
            <div class="hi-source-pane">
              <h4>Uploaded Source Preview (${esc(sessionPreview.filename)})</h4>
              ${sessionPreview.isImage
                ? `<div class="hi-image-preview-wrap"><img src="${esc(sessionPreview.url)}" alt="Uploaded source roster screenshot" class="hi-image-preview"></div>`
                : `<div class="hi-pdf-preview-wrap"><iframe src="${esc(sessionPreview.url)}" title="Uploaded PDF Source Preview" class="hi-pdf-preview"></iframe></div>`
              }
            </div>
          ` : ""}
          <div class="hi-source-pane">
            <h4>Extracted Page / Source Diagnostics (${pages.length || 1})</h4>
            ${pages.length === 0 ? `
              <div class="hi-info-box">No multi-page text metadata recorded for this batch.</div>
            ` : `
              <div class="hi-pages-list">
                ${pages.map(p => `
                  <div class="hi-page-item">
                    <div class="hi-page-item-hdr">
                      <strong>${esc(p.sourceLabel || `Page ${p.pageNumber}`)}</strong>
                      <div class="hi-cap-pills">
                        <span class="hi-format-tag">${esc(p.extractionMethod)}</span>
                        ${p.requiresOcr ? `<span class="hi-status-pill hi-pill-grey">${p.ocrExecuted ? "OCR Executed" : "OCR Pending/Unavailable"}</span>` : ""}
                        ${confidenceBadge(p.confidenceLevel, p.confidenceScore)}
                        <span class="hi-subtext">${p.extractedRowCount ?? 0} row(s)</span>
                      </div>
                    </div>
                    ${p.warningMessage ? `<div class="hi-alert hi-alert-warn" style="margin:6px 0;">${esc(p.warningMessage)}</div>` : ""}
                    ${p.rawTextPreview ? `<pre class="hi-raw-preview">${esc(p.rawTextPreview)}</pre>` : `<p class="hi-subtext">No raw text captured on this page.</p>`}
                  </div>
                `).join("")}
              </div>
            `}
          </div>
        </div>
      </div>
    `;
  }

  function renderValidationAndConflictPanel(b, report, validationFresh) {
    if (b.status !== "PENDING_REVIEW") {
      return "";
    }

    const staleNotice = report && !validationFresh;
    const blockingList = [];
    const warningList = [];
    const infoList = [];

    if (report) {
      (report.cycleConflicts || []).forEach(c => {
        (c.severity === "ERROR" ? blockingList : warningList).push(`[Cycle Conflict] ${c.message}`);
      });
      (report.assignmentConflicts || []).forEach(a => {
        (a.severity === "ERROR" ? blockingList : warningList).push(`[Existing Assignment] ${a.message}`);
      });
      (report.leaveConflicts || []).forEach(l => {
        (l.severity === "ERROR" ? blockingList : warningList).push(`[Approved Leave] ${l.message}`);
      });
      (report.holidayConflicts || []).forEach(h => {
        (h.severity === "ERROR" ? blockingList : warningList).push(`[Holiday Overlap] ${h.message}`);
      });
      (report.draftIssues || []).forEach(i => {
        const line = `[${i.code}]${i.rowNumber ? ` Row ${i.rowNumber}:` : ""} ${i.message}`;
        if (i.severity === "ERROR") blockingList.push(line);
        else if (i.severity === "WARNING") warningList.push(line);
        else infoList.push(line);
      });
    }

    return `
      <div class="card hi-card">
        <div class="hi-section-header">
          <div>
            <h2>Validation &amp; Conflict Review</h2>
            <p class="hi-subtext">
              ${validationFresh
                ? `Validated against live WRMS data at ${esc(formatTimestamp(hiState.conflictValidatedAt))} (Draft v${hiState.conflictValidatedVersion}).`
                : staleNotice
                  ? "Draft was modified after last validation. Click Validate Import again before confirming."
                  : "Click Validate Import to inspect cycles, assignments, holidays, and approved leaves before confirming."}
            </p>
          </div>
        </div>

        ${hiState.validateError ? `
          <div class="hi-alert hi-alert-error" role="alert"><strong>Validation Failed:</strong> ${esc(hiState.validateError)}</div>
        ` : ""}

        ${!report ? `
          <div class="hi-info-box">Confirmation remains disabled until current validation runs without blocking errors.</div>
        ` : `
          <div class="hi-conflict-summary-banner ${report.canConfirm ? "hi-banner-ok" : "hi-banner-blocked"}" role="status">
            <strong>${report.canConfirm ? "Ready to Confirm" : "Confirmation Blocked"}</strong>
            <span>Planned: ${report.plannedCyclesCount} cycle(s), ${report.plannedAssignmentsCount} assignment(s) &bull; Errors: ${report.errorCount} &bull; Warnings: ${report.warningCount}</span>
          </div>

          ${(report.proposedCycles && report.proposedCycles.length > 0) ? `
            <div class="hi-proposed-cycles">
              <strong>Target Locked Historical Cycles:</strong>
              ${report.proposedCycles.map(pc => `<span class="hi-cycle-chip">${esc(pc.startDate)} to ${esc(pc.endDate)} (${pc.employeeCount} emp, ${pc.assignmentCount} cells)</span>`).join(" ")}
            </div>
          ` : ""}

          ${blockingList.length > 0 ? `
            <div class="hi-finding-group hi-finding-red">
              <h3>Blocking Errors (${blockingList.length})</h3>
              <ul>${blockingList.map(m => `<li>${esc(m)}</li>`).join("")}</ul>
            </div>
          ` : ""}
          ${warningList.length > 0 ? `
            <div class="hi-finding-group hi-finding-yellow">
              <h3>Warnings Requiring Review (${warningList.length})</h3>
              <ul>${warningList.map(m => `<li>${esc(m)}</li>`).join("")}</ul>
            </div>
          ` : ""}
          ${infoList.length > 0 ? `
            <div class="hi-finding-group hi-finding-grey">
              <h3>Informational Messages (${infoList.length})</h3>
              <ul>${infoList.slice(0, 20).map(m => `<li>${esc(m)}</li>`).join("")}</ul>
            </div>
          ` : ""}
        `}
      </div>
    `;
  }

  function renderCorrectionPanel(b) {
    const t = hiState.editTarget;
    const rows = (b.extractedRoster && b.extractedRoster.rows) || [];
    const targetRow = rows.find(r => (r.sheetName || "") === (t.sheetName || "") && r.rowNumber === t.rowNumber);
    if (!targetRow) return "";

    const targetCell = (targetRow.cells || []).find(c =>
      (t.columnIndex && c.columnIndex === t.columnIndex) || (t.targetDate && c.parsedDate === t.targetDate)
    ) || null;

    const currentMatchId = targetRow.employeeMatch && targetRow.employeeMatch.matchedEmployeeId;
    const fuzzyCandidates = (targetRow.employeeMatch && targetRow.employeeMatch.candidates) || [];

    return `
      <div class="card hi-card hi-edit-panel" role="region" aria-label="Manual Draft Correction">
        <div class="hi-section-header">
          <div>
            <h3>Correct Draft Row #${targetRow.rowNumber} (${esc(targetRow.sheetName)})</h3>
            <p class="hi-subtext">
              Original Source Name: <strong>${esc(targetRow.originalEmployeeLabel || targetRow.rawEmployeeName || "(blank)")}</strong>
              &bull; Source Code: <code>${esc(targetRow.rawEmployeeCode || "-")}</code>
              ${targetCell ? `&bull; Original Cell Value: <code>${esc(targetCell.originalRawValue || targetCell.rawValue || "(blank)")}</code>` : ""}
            </p>
          </div>
          <button type="button" id="hiCancelEditBtn" class="btn btn-outline btn-xs">Close Editor</button>
        </div>

        ${fuzzyCandidates.length > 0 && !currentMatchId ? `
          <div class="hi-info-box">
            <strong>Advisory Candidates (never auto-selected):</strong>
            ${fuzzyCandidates.map(c => `${esc(c.employeeCode)} — ${esc(c.fullName)} (${Math.round((c.similarityScore || 0) * 100)}%)`).join(" | ")}
          </div>
        ` : ""}

        <div class="hi-edit-grid">
          <div>
            <label for="hiEditEmpSelect" class="hi-label">Verified WRMS Employee</label>
            <select id="hiEditEmpSelect" class="hi-select hi-select-full">
              <option value="">-- Select verified WRMS employee --</option>
              ${hiState.verifiedEmployees.map(e => `
                <option value="${e.id}" ${Number(currentMatchId) === Number(e.id) ? "selected" : ""}>
                  ${esc(e.employeeCode)} — ${esc(e.firstName)} ${esc(e.lastName)} (${esc(e.email)})
                </option>
              `).join("")}
            </select>
          </div>
          ${targetCell ? `
            <div>
              <label for="hiEditCellDate" class="hi-label">Roster Date</label>
              <input type="date" id="hiEditCellDate" class="hi-input" value="${esc(targetCell.parsedDate || "")}">
            </div>
            <div>
              <label for="hiEditCellShift" class="hi-label">Shift Assignment</label>
              <select id="hiEditCellShift" class="hi-select hi-select-full">
                <option value="" ${!targetCell.normalizedShift ? "selected" : ""}>-- Keep Unresolved / Blank --</option>
                <option value="MORNING" ${targetCell.normalizedShift === "MORNING" ? "selected" : ""}>MORNING</option>
                <option value="GENERAL" ${targetCell.normalizedShift === "GENERAL" ? "selected" : ""}>GENERAL</option>
                <option value="EVENING" ${targetCell.normalizedShift === "EVENING" ? "selected" : ""}>EVENING</option>
                <option value="NIGHT" ${targetCell.normalizedShift === "NIGHT" ? "selected" : ""}>NIGHT</option>
                <option value="OFF" ${targetCell.normalizedShift === "OFF" ? "selected" : ""}>OFF (Weekly Off)</option>
              </select>
            </div>
            <div class="hi-checkbox-wrap">
              <label class="hi-checkbox-label">
                <input type="checkbox" id="hiEditWeeklyOff" ${targetCell.normalizedShift === "OFF" ? "checked" : ""}>
                <span>Mark Weekly Off</span>
              </label>
            </div>
          ` : ""}
        </div>

        ${hiState.draftError ? `
          <div class="hi-alert hi-alert-error" role="alert">${esc(hiState.draftError)}</div>
        ` : ""}

        <div class="hi-edit-actions">
          <button type="button" id="hiSaveCorrectionBtn" class="btn btn-primary btn-sm" ${hiState.submittingDraft ? "disabled" : ""}>
            ${hiState.submittingDraft ? "Saving Draft..." : `Save Correction (v${b.version ?? 0})`}
          </button>
        </div>
      </div>
    `;
  }

  function renderPreviewGridCard(b, roster) {
    const sheets = roster.sheetNames || [];
    const rows = roster.rows || [];
    const isPending = b.status === "PENDING_REVIEW";
    const filteredRows = hiState.activeSheetFilter === "ALL"
      ? rows
      : rows.filter(r => r.sheetName === hiState.activeSheetFilter);

    // Flatten cells for bounded paginated detailed view
    const flatEntries = [];
    filteredRows.forEach(row => {
      (row.cells || []).forEach(cell => {
        flatEntries.push({ row, cell });
      });
    });

    const totalCellEntries = flatEntries.length;
    const totalCellPages = Math.max(1, Math.ceil(totalCellEntries / ROWS_PER_PAGE));
    if (hiState.previewCellPage >= totalCellPages) hiState.previewCellPage = Math.max(0, totalCellPages - 1);
    const cellSlice = flatEntries.slice(
      hiState.previewCellPage * ROWS_PER_PAGE,
      (hiState.previewCellPage + 1) * ROWS_PER_PAGE
    );

    const detectedDates = roster.detectedDates || [];
    const totalMatrixPages = Math.max(1, Math.ceil(filteredRows.length / MATRIX_EMPLOYEES_PER_PAGE));
    if (hiState.matrixRowPage >= totalMatrixPages) hiState.matrixRowPage = Math.max(0, totalMatrixPages - 1);
    const matrixRowsSlice = filteredRows.slice(
      hiState.matrixRowPage * MATRIX_EMPLOYEES_PER_PAGE,
      (hiState.matrixRowPage + 1) * MATRIX_EMPLOYEES_PER_PAGE
    );

    return `
      <div class="card hi-card">
        <div class="hi-section-header">
          <div>
            <h2>Extracted Historical Roster Preview</h2>
            <p class="hi-subtext">Showing extracted cells with original values preserved. ${isPending ? "Click Edit on any row/cell to resolve errors." : "Read-only historical record."}</p>
          </div>
          <div class="hi-toolbar">
            ${sheets.length > 1 ? `
              <select id="hiSheetFilterSelect" class="hi-select" aria-label="Filter by worksheet">
                <option value="ALL" ${hiState.activeSheetFilter === "ALL" ? "selected" : ""}>All Sheets (${sheets.length})</option>
                ${sheets.map(s => `<option value="${esc(s)}" ${hiState.activeSheetFilter === s ? "selected" : ""}>${esc(s)}</option>`).join("")}
              </select>
            ` : ""}
            <button type="button" class="btn btn-xs ${hiState.previewLayout === "table" ? "btn-primary" : "btn-outline"} hi-layout-toggle-btn" data-layout="table">Detailed Table</button>
            <button type="button" class="btn btn-xs ${hiState.previewLayout === "matrix" ? "btn-primary" : "btn-outline"} hi-layout-toggle-btn" data-layout="matrix">Matrix Grid</button>
          </div>
        </div>

        ${rows.length === 0 ? `
          <div class="empty-state-box"><p>No extracted rows present in this batch.</p></div>
        ` : hiState.previewLayout === "matrix" ? `
          <div class="table-responsive">
            <table class="data-table hi-matrix-table">
              <thead>
                <tr>
                  <th>Employee</th>
                  <th>Match</th>
                  ${detectedDates.map(d => `<th>${esc(d)}<br><small>${esc(formatDayName(d))}</small></th>`).join("")}
                  ${isPending ? "<th>Row</th>" : ""}
                </tr>
              </thead>
              <tbody>
                ${matrixRowsSlice.map(row => {
                  const byDate = new Map();
                  (row.cells || []).forEach(c => { if (c.parsedDate) byDate.set(c.parsedDate, c); });
                  const empDisplay = (row.employeeMatch && row.employeeMatch.matchedEmployeeName) || row.rawEmployeeName || "(blank)";
                  return `
                    <tr>
                      <td>
                        <strong>${esc(empDisplay)}</strong>
                        ${row.manuallyMapped ? `<span class="hi-corrected-tag">Corrected</span>` : ""}
                        <br><small class="hi-subtext">${esc(row.employeeMatch && row.employeeMatch.matchedEmployeeCode ? row.employeeMatch.matchedEmployeeCode : (row.rawEmployeeCode || "-"))}</small>
                      </td>
                      <td>${employeeMatchBadge(row.employeeMatch)}</td>
                      ${detectedDates.map(d => {
                        const cell = byDate.get(d);
                        if (!cell) return `<td class="hi-matrix-empty">—</td>`;
                        const label = cell.normalizedShift || cell.rawValue || "Blank";
                        const cls = cell.validationStatus === "VALID" ? "hi-cell-ok"
                          : (cell.validationStatus === "UNKNOWN" ? "hi-cell-err"
                            : (cell.validationStatus === "BLANK" ? "hi-cell-grey" : "hi-cell-warn"));
                        return `
                          <td class="${cls}">
                            <span class="hi-matrix-val">${esc(label)}</span>
                            ${cell.manuallyEdited ? `<span class="hi-corrected-dot" title="Edited (Orig: ${esc(cell.originalRawValue)})">*</span>` : ""}
                            ${isPending ? `<button type="button" class="btn-link-xs hi-edit-cell-btn" data-sheet="${esc(row.sheetName)}" data-row="${row.rowNumber}" data-col="${cell.columnIndex}" data-date="${esc(cell.parsedDate || "")}" aria-label="Edit cell">Edit</button>` : ""}
                          </td>
                        `;
                      }).join("")}
                      ${isPending ? `<td><button type="button" class="btn btn-outline btn-xs hi-edit-row-btn" data-sheet="${esc(row.sheetName)}" data-row="${row.rowNumber}">Map</button></td>` : ""}
                    </tr>
                  `;
                }).join("")}
              </tbody>
            </table>
          </div>
          <div class="hi-pagination-bar">
            <span class="hi-subtext">Employees Page ${hiState.matrixRowPage + 1} of ${totalMatrixPages} (${filteredRows.length} rows)</span>
            <div class="hi-pagination-controls">
              <button type="button" id="hiMatrixPrevBtn" class="btn btn-secondary btn-xs" ${hiState.matrixRowPage === 0 ? "disabled" : ""}>Prev</button>
              <button type="button" id="hiMatrixNextBtn" class="btn btn-secondary btn-xs" ${hiState.matrixRowPage >= totalMatrixPages - 1 ? "disabled" : ""}>Next</button>
            </div>
          </div>
        ` : `
          <div class="table-responsive">
            <table class="data-table hi-table">
              <thead>
                <tr>
                  <th>Employee Name</th>
                  <th>Employee Code</th>
                  <th>Date</th>
                  <th>Day</th>
                  <th>Shift</th>
                  <th>Weekly Off</th>
                  <th>Employee Match</th>
                  <th>Validation Status</th>
                  <th>Source Location</th>
                  <th>Action</th>
                </tr>
              </thead>
              <tbody>
                ${cellSlice.map(({ row, cell }) => {
                  const matchedName = row.employeeMatch && row.employeeMatch.matchedEmployeeName;
                  const matchedCode = row.employeeMatch && row.employeeMatch.matchedEmployeeCode;
                  const empDisplay = matchedName || row.rawEmployeeName || "(blank)";
                  const codeDisplay = matchedCode || row.rawEmployeeCode || "-";
                  const shiftDisplay = cell.normalizedShift || cell.normalizedCategory || cell.rawValue || "BLANK";
                  const origDiffers = cell.manuallyEdited && cell.originalRawValue !== cell.rawValue;
                  return `
                    <tr>
                      <td>
                        <strong>${esc(empDisplay)}</strong>
                        ${row.manuallyMapped ? `<span class="hi-corrected-tag">Mapped</span>` : ""}
                        ${row.manuallyMapped && row.originalEmployeeLabel ? `<br><small class="hi-subtext">Orig: ${esc(row.originalEmployeeLabel)}</small>` : ""}
                      </td>
                      <td><code>${esc(codeDisplay)}</code></td>
                      <td>${esc(cell.parsedDate || cell.dateHeaderRaw || "-")}</td>
                      <td>${esc(formatDayName(cell.parsedDate))}</td>
                      <td>
                        <strong>${esc(shiftDisplay)}</strong>
                        ${origDiffers ? `<br><small class="hi-subtext">Orig: ${esc(cell.originalRawValue || "(blank)")}</small>` : (!cell.manuallyEdited && cell.rawValue && cell.rawValue !== shiftDisplay ? `<br><small class="hi-subtext">Raw: ${esc(cell.rawValue)}</small>` : "")}
                      </td>
                      <td>${cell.normalizedShift === "OFF" ? "Yes" : "No"}</td>
                      <td>${employeeMatchBadge(row.employeeMatch)}</td>
                      <td>
                        ${cellStatusBadge(cell.validationStatus)}
                        ${cell.confidenceLevel ? `<br>${confidenceBadge(cell.confidenceLevel, cell.confidenceScore)}` : ""}
                        ${cell.warningMessage ? `<br><small class="hi-subtext">${esc(cell.warningMessage)}</small>` : ""}
                      </td>
                      <td><small>${cell.sourcePageNumber ? `Page ${cell.sourcePageNumber} &bull; ` : ""}${esc(row.sheetName)} &bull; Row ${row.rowNumber} &bull; Col ${cell.columnIndex}</small></td>
                      <td>
                        ${isPending ? `
                          <button type="button" class="btn btn-outline btn-xs hi-edit-cell-btn" data-sheet="${esc(row.sheetName)}" data-row="${row.rowNumber}" data-col="${cell.columnIndex}" data-date="${esc(cell.parsedDate || "")}">Edit</button>
                        ` : `<span class="hi-subtext">Locked</span>`}
                      </td>
                    </tr>
                  `;
                }).join("")}
              </tbody>
            </table>
          </div>
          <div class="hi-pagination-bar">
            <span class="hi-subtext">Cell Page ${hiState.previewCellPage + 1} of ${totalCellPages} (${totalCellEntries} extracted cell(s))</span>
            <div class="hi-pagination-controls">
              <button type="button" id="hiCellPrevBtn" class="btn btn-secondary btn-xs" ${hiState.previewCellPage === 0 ? "disabled" : ""}>Prev</button>
              <button type="button" id="hiCellNextBtn" class="btn btn-secondary btn-xs" ${hiState.previewCellPage >= totalCellPages - 1 ? "disabled" : ""}>Next</button>
            </div>
          </div>
        `}
      </div>
    `;
  }

  function renderConfirmModal(b, report) {
    const cycles = report ? report.plannedCyclesCount : 0;
    const assignments = report ? report.plannedAssignmentsCount : 0;
    const span = (report && report.proposedCycles && report.proposedCycles.length > 0)
      ? `${report.proposedCycles[0].startDate} to ${report.proposedCycles[report.proposedCycles.length - 1].endDate}`
      : "-";
    const hasWarnings = report && report.warningCount > 0;

    return `
      <div class="modal-backdrop hi-modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="hiConfirmModalTitle">
        <div class="modal-card hi-modal-card">
          <div class="modal-header">
            <h3 id="hiConfirmModalTitle">Confirm Historical Import</h3>
            <button type="button" id="hiCloseConfirmModalBtn" class="btn-icon" aria-label="Close confirmation dialog">&times;</button>
          </div>
          <div class="modal-body">
            <div class="hi-alert hi-alert-warn">
              <strong>Important:</strong> Confirmed historical assignments will be saved into WRMS as <code>LOCKED</code> historical roster cycles with shift timing snapshots (zero emails or notifications sent).
            </div>
            <ul class="hi-modal-facts">
              <li><strong>Batch Code:</strong> <code>${esc(b.batchCode)}</code> (v${b.version ?? 0})</li>
              <li><strong>Target Cycles:</strong> ${cycles}</li>
              <li><strong>Target Assignments:</strong> ${assignments}</li>
              <li><strong>Date Range:</strong> ${esc(span)}</li>
            </ul>
            ${hasWarnings ? `
              <label class="hi-checkbox-label" style="margin-bottom:10px;">
                <input type="checkbox" id="hiConfirmAckWarnings" checked>
                <span>I reviewed the ${report.warningCount} advisory warning(s) and approve saving historical assignments.</span>
              </label>
            ` : ""}
            <label for="hiConfirmNotesInput" class="hi-label">Confirmation Notes (Optional)</label>
            <input type="text" id="hiConfirmNotesInput" class="hi-input" maxlength="500" placeholder="Verified against signed historical roster sheet">
            ${hiState.confirmError ? `<div class="hi-alert hi-alert-error" style="margin-top:10px;" role="alert">${esc(hiState.confirmError)}</div>` : ""}
          </div>
          <div class="modal-footer">
            <button type="button" id="hiCancelConfirmBtn" class="btn btn-secondary btn-sm" ${hiState.submittingConfirm ? "disabled" : ""}>Cancel</button>
            <button type="button" id="hiExecuteConfirmBtn" class="btn btn-success btn-sm" ${hiState.submittingConfirm ? "disabled" : ""}>
              ${hiState.submittingConfirm ? "Confirming Import..." : "Confirm Historical Import"}
            </button>
          </div>
        </div>
      </div>
    `;
  }

  function renderRollbackModal(b) {
    return `
      <div class="modal-backdrop hi-modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="hiRollbackModalTitle">
        <div class="modal-card hi-modal-card">
          <div class="modal-header">
            <h3 id="hiRollbackModalTitle">Rollback Historical Import Batch</h3>
            <button type="button" id="hiCloseRollbackModalBtn" class="btn-icon" aria-label="Close rollback dialog">&times;</button>
          </div>
          <div class="modal-body">
            <div class="hi-alert hi-alert-warn">
              <strong>Strict Batch-Scoped Rollback:</strong> Removes only verified records belonging to batch <code>${esc(b.batchCode)}</code>. Rollback is automatically blocked by WRMS if any imported assignment or cycle was modified, unlocked, or reused after confirmation.
            </div>
            <ul class="hi-modal-facts">
              <li><strong>Batch Code:</strong> <code>${esc(b.batchCode)}</code></li>
              <li><strong>Imported Cycles:</strong> ${b.importedCyclesCount ?? 0}</li>
              <li><strong>Imported Assignments:</strong> ${b.importedAssignmentsCount ?? 0}</li>
            </ul>
            <label for="hiRollbackReasonInput" class="hi-label">Rollback Reason <span class="req">*</span></label>
            <input type="text" id="hiRollbackReasonInput" class="hi-input" maxlength="500" placeholder="Enter mandatory reason for rolling back this import batch" required>
            ${hiState.rollbackError ? `<div class="hi-alert hi-alert-error" style="margin-top:10px;" role="alert">${esc(hiState.rollbackError)}</div>` : ""}
          </div>
          <div class="modal-footer">
            <button type="button" id="hiCancelRollbackBtn" class="btn btn-secondary btn-sm" ${hiState.submittingRollback ? "disabled" : ""}>Cancel</button>
            <button type="button" id="hiExecuteRollbackBtn" class="btn btn-danger btn-sm" ${hiState.submittingRollback ? "disabled" : ""}>
              ${hiState.submittingRollback ? "Rolling Back..." : "Confirm Batch Rollback"}
            </button>
          </div>
        </div>
      </div>
    `;
  }

  function bindWorkspaceEvents() {
    const statusSel = document.getElementById("hiStatusFilterSelect");
    if (statusSel) {
      statusSel.addEventListener("change", () => {
        hiState.statusFilter = statusSel.value;
        hiState.page = 0;
        loadDashboardData();
      });
    }

    const refreshBtn = document.getElementById("hiRefreshListBtn");
    if (refreshBtn) refreshBtn.addEventListener("click", () => loadDashboardData());

    const prevBtn = document.getElementById("hiPrevPageBtn");
    if (prevBtn) prevBtn.addEventListener("click", () => {
      if (hiState.page > 0) {
        hiState.page--;
        loadDashboardData();
      }
    });
    const nextBtn = document.getElementById("hiNextPageBtn");
    if (nextBtn) nextBtn.addEventListener("click", () => {
      hiState.page++;
      loadDashboardData();
    });

    document.querySelectorAll(".hi-open-batch-btn").forEach(btn => {
      btn.addEventListener("click", () => openBatchDetail(Number(btn.getAttribute("data-batch-id"))));
    });
    document.querySelectorAll(".hi-quick-rollback-btn").forEach(btn => {
      btn.addEventListener("click", async () => {
        await openBatchDetail(Number(btn.getAttribute("data-batch-id")));
        if (hiState.currentBatch && hiState.currentBatch.status === "IMPORTED") {
          hiState.rollbackModalOpen = true;
          renderWorkspace();
        }
      });
    });

    // Dropzone & file selection
    const dropzone = document.getElementById("hiDropzone");
    const fileInput = document.getElementById("hiFileInput");
    if (dropzone && fileInput) {
      dropzone.addEventListener("click", e => {
        if (e.target && e.target.id === "hiClearFileBtn") return;
        fileInput.click();
      });
      dropzone.addEventListener("keydown", e => {
        if (e.key === "Enter" || e.key === " ") {
          e.preventDefault();
          fileInput.click();
        }
      });
      dropzone.addEventListener("dragover", e => {
        e.preventDefault();
        dropzone.classList.add("hi-drag-active");
      });
      dropzone.addEventListener("dragleave", () => dropzone.classList.remove("hi-drag-active"));
      dropzone.addEventListener("drop", e => {
        e.preventDefault();
        dropzone.classList.remove("hi-drag-active");
        const dropped = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
        handleSelectedFile(dropped);
      });
      fileInput.addEventListener("change", () => {
        const picked = fileInput.files && fileInput.files[0];
        handleSelectedFile(picked);
      });
    }

    const clearBtn = document.getElementById("hiClearFileBtn");
    if (clearBtn) {
      clearBtn.addEventListener("click", e => {
        e.stopPropagation();
        revokeSelectedPreview();
        hiState.selectedFile = null;
        hiState.uploadError = null;
        renderWorkspace();
      });
    }

    const notesInput = document.getElementById("hiUploadNotes");
    if (notesInput) {
      notesInput.addEventListener("input", () => { hiState.uploadNotes = notesInput.value; });
    }

    const uploadBtn = document.getElementById("hiUploadSubmitBtn");
    if (uploadBtn) uploadBtn.addEventListener("click", handleUploadSubmit);

    // Detail navigation & workflow actions
    const backBtn = document.getElementById("hiBackToListBtn");
    if (backBtn) {
      backBtn.addEventListener("click", () => {
        hiState.mode = "list";
        hiState.currentBatch = null;
        hiState.operationBanner = null;
        loadDashboardData();
      });
    }
    const reloadBtn = document.getElementById("hiReloadBatchBtn");
    if (reloadBtn && hiState.currentBatch) {
      reloadBtn.addEventListener("click", () => openBatchDetail(hiState.currentBatch.id));
    }
    const validateBtn = document.getElementById("hiValidateBtn");
    if (validateBtn) validateBtn.addEventListener("click", handleValidateBatch);

    const openConfirmBtn = document.getElementById("hiOpenConfirmModalBtn");
    if (openConfirmBtn) {
      openConfirmBtn.addEventListener("click", () => {
        hiState.confirmError = null;
        hiState.confirmModalOpen = true;
        renderWorkspace();
      });
    }
    const openRollbackBtn = document.getElementById("hiOpenRollbackModalBtn");
    if (openRollbackBtn) {
      openRollbackBtn.addEventListener("click", () => {
        hiState.rollbackError = null;
        hiState.rollbackModalOpen = true;
        renderWorkspace();
      });
    }

    // Preview table/matrix controls
    const sheetSel = document.getElementById("hiSheetFilterSelect");
    if (sheetSel) {
      sheetSel.addEventListener("change", () => {
        hiState.activeSheetFilter = sheetSel.value;
        hiState.previewCellPage = 0;
        hiState.matrixRowPage = 0;
        renderWorkspace();
      });
    }
    document.querySelectorAll(".hi-layout-toggle-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        hiState.previewLayout = btn.getAttribute("data-layout") || "table";
        renderWorkspace();
      });
    });
    const cellPrev = document.getElementById("hiCellPrevBtn");
    if (cellPrev) cellPrev.addEventListener("click", () => { hiState.previewCellPage--; renderWorkspace(); });
    const cellNext = document.getElementById("hiCellNextBtn");
    if (cellNext) cellNext.addEventListener("click", () => { hiState.previewCellPage++; renderWorkspace(); });
    const matPrev = document.getElementById("hiMatrixPrevBtn");
    if (matPrev) matPrev.addEventListener("click", () => { hiState.matrixRowPage--; renderWorkspace(); });
    const matNext = document.getElementById("hiMatrixNextBtn");
    if (matNext) matNext.addEventListener("click", () => { hiState.matrixRowPage++; renderWorkspace(); });

    document.querySelectorAll(".hi-edit-cell-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        hiState.draftError = null;
        hiState.editTarget = {
          sheetName: btn.getAttribute("data-sheet") || "",
          rowNumber: Number(btn.getAttribute("data-row")),
          columnIndex: Number(btn.getAttribute("data-col")) || null,
          targetDate: btn.getAttribute("data-date") || null,
          mode: "cell"
        };
        renderWorkspace();
      });
    });
    document.querySelectorAll(".hi-edit-row-btn").forEach(btn => {
      btn.addEventListener("click", () => {
        hiState.draftError = null;
        hiState.editTarget = {
          sheetName: btn.getAttribute("data-sheet") || "",
          rowNumber: Number(btn.getAttribute("data-row")),
          columnIndex: null,
          targetDate: null,
          mode: "row"
        };
        renderWorkspace();
      });
    });

    const cancelEditBtn = document.getElementById("hiCancelEditBtn");
    if (cancelEditBtn) {
      cancelEditBtn.addEventListener("click", () => {
        hiState.editTarget = null;
        hiState.draftError = null;
        renderWorkspace();
      });
    }
    const saveEditBtn = document.getElementById("hiSaveCorrectionBtn");
    if (saveEditBtn) saveEditBtn.addEventListener("click", handleSaveDraftCorrection);

    // Modals
    const closeConfirm = document.getElementById("hiCloseConfirmModalBtn");
    const cancelConfirm = document.getElementById("hiCancelConfirmBtn");
    if (closeConfirm) closeConfirm.addEventListener("click", () => { hiState.confirmModalOpen = false; renderWorkspace(); });
    if (cancelConfirm) cancelConfirm.addEventListener("click", () => { hiState.confirmModalOpen = false; renderWorkspace(); });
    const execConfirm = document.getElementById("hiExecuteConfirmBtn");
    if (execConfirm) execConfirm.addEventListener("click", handleConfirmImport);

    const closeRollback = document.getElementById("hiCloseRollbackModalBtn");
    const cancelRollback = document.getElementById("hiCancelRollbackBtn");
    if (closeRollback) closeRollback.addEventListener("click", () => { hiState.rollbackModalOpen = false; renderWorkspace(); });
    if (cancelRollback) cancelRollback.addEventListener("click", () => { hiState.rollbackModalOpen = false; renderWorkspace(); });
    const execRollback = document.getElementById("hiExecuteRollbackBtn");
    if (execRollback) execRollback.addEventListener("click", handleRollbackImport);
  }

  function handleSelectedFile(file) {
    if (!file) return;
    revokeSelectedPreview();
    const errMsg = validateFileSelectionClient(file);
    if (errMsg) {
      hiState.selectedFile = null;
      hiState.uploadError = errMsg;
      renderWorkspace();
      return;
    }
    hiState.selectedFile = file;
    hiState.selectedPreviewUrl = createObjectUrlSafe(file);
    hiState.uploadError = null;
    renderWorkspace();
  }

  async function handleUploadSubmit() {
    if (hiState.submittingUpload) return;
    const errMsg = validateFileSelectionClient(hiState.selectedFile);
    if (errMsg) {
      hiState.uploadError = errMsg;
      renderWorkspace();
      return;
    }

    const uploadedFile = hiState.selectedFile;
    hiState.submittingUpload = true;
    hiState.uploadError = null;
    renderWorkspace();

    try {
      const formData = new FormData();
      formData.append("file", uploadedFile);
      if (hiState.uploadNotes && hiState.uploadNotes.trim()) {
        formData.append("notes", hiState.uploadNotes.trim());
      }
      const created = await hiRequest(`${API_BASE}/upload`, {
        method: "POST",
        body: formData,
        timeout: 60000
      });
      const ext = extractFileExtension(uploadedFile.name);
      if ((IMAGE_EXTENSIONS.has(ext) || ext === "pdf") && hiState.selectedPreviewUrl && created && created.id) {
        hiState.sessionPreviewUrls[created.id] = {
          url: hiState.selectedPreviewUrl,
          isImage: IMAGE_EXTENSIONS.has(ext),
          filename: uploadedFile.name
        };
        hiState.selectedPreviewUrl = null;
      } else {
        revokeSelectedPreview();
      }
      hiState.selectedFile = null;
      hiState.uploadNotes = "";
      hiState.operationBanner = {
        type: "ok",
        message: `Batch ${created.batchCode} staged in ${created.status}. Review and validate before confirming.`
      };
      showToast(`Staged batch ${created.batchCode} (${created.status})`, "success");
      await openBatchDetail(created.id);
    } catch (err) {
      hiState.uploadError = err.message || "File upload failed.";
      showToast(hiState.uploadError, "error");
    } finally {
      hiState.submittingUpload = false;
      renderWorkspace();
    }
  }

  async function handleSaveDraftCorrection() {
    if (hiState.submittingDraft || !hiState.currentBatch || !hiState.editTarget) return;
    const b = hiState.currentBatch;
    if (b.status !== "PENDING_REVIEW") {
      hiState.draftError = `Cannot edit batch in status ${b.status}.`;
      renderWorkspace();
      return;
    }

    const empSelect = document.getElementById("hiEditEmpSelect");
    const dateInput = document.getElementById("hiEditCellDate");
    const shiftSelect = document.getElementById("hiEditCellShift");
    const offCheck = document.getElementById("hiEditWeeklyOff");

    const resolvedEmployeeId = empSelect && empSelect.value ? Number(empSelect.value) : null;
    const cells = [];
    if (hiState.editTarget.mode === "cell") {
      const weeklyOff = Boolean(offCheck && offCheck.checked);
      const correctedShiftValue = weeklyOff ? "OFF" : (shiftSelect ? shiftSelect.value : null);
      cells.push({
        targetDate: hiState.editTarget.targetDate || null,
        columnIndex: hiState.editTarget.columnIndex || null,
        correctedDate: dateInput && dateInput.value ? dateInput.value : null,
        correctedShiftValue: correctedShiftValue !== null ? correctedShiftValue : "",
        weeklyOff
      });
    }

    const payload = {
      expectedVersion: b.version,
      notes: b.notes || null,
      rows: [
        {
          sheetName: hiState.editTarget.sheetName,
          rowNumber: hiState.editTarget.rowNumber,
          resolvedEmployeeId,
          correctedEmployeeCode: null,
          correctedEmployeeName: null,
          cells
        }
      ]
    };

    hiState.submittingDraft = true;
    hiState.draftError = null;
    hiState.versionConflictBanner = null;
    renderWorkspace();

    try {
      const updated = await hiRequest(`${API_BASE}/${b.id}/draft`, {
        method: "PUT",
        body: payload
      });
      hiState.currentBatch = updated;
      hiState.editTarget = null;
      hiState.conflictReport = null;
      hiState.conflictValidatedVersion = null;
      hiState.conflictValidatedAt = null;
      hiState.operationBanner = {
        type: "warn",
        message: `Draft updated cleanly (now v${updated.version}). Run Validate Import before confirming.`
      };
      showToast(`Draft saved (v${updated.version})`, "success");
    } catch (err) {
      if (isVersionConflictError(err)) {
        hiState.versionConflictBanner = `${err.message} Latest batch reloaded for review.`;
        hiState.editTarget = null;
        await openBatchDetail(b.id);
        return;
      }
      hiState.draftError = err.message || "Failed to save draft corrections.";
    } finally {
      hiState.submittingDraft = false;
      renderWorkspace();
    }
  }

  async function handleValidateBatch() {
    if (hiState.validating || !hiState.currentBatch) return;
    const b = hiState.currentBatch;
    hiState.validating = true;
    hiState.validateError = null;
    renderWorkspace();

    try {
      const report = await hiRequest(`${API_BASE}/${b.id}/validate`, { method: "POST" });
      hiState.conflictReport = report;
      hiState.conflictValidatedVersion = report.version !== undefined && report.version !== null ? report.version : b.version;
      hiState.conflictValidatedAt = new Date().toISOString();
      if (report.canConfirm) {
        showToast("Validation passed cleanly — ready for confirmation.", "success");
      } else {
        showToast(`Validation found ${report.errorCount} blocking error(s).`, "error");
      }
    } catch (err) {
      hiState.validateError = err.message || "Validation check failed.";
      showToast(hiState.validateError, "error");
    } finally {
      hiState.validating = false;
      renderWorkspace();
    }
  }

  async function handleConfirmImport() {
    if (hiState.submittingConfirm || !hiState.currentBatch) return;
    const b = hiState.currentBatch;
    const report = hiState.conflictReport;
    if (!report || hiState.conflictValidatedVersion !== b.version || !report.canConfirm) {
      hiState.confirmError = "Current draft validation with zero blocking errors is required before confirmation.";
      renderWorkspace();
      return;
    }

    const ackBox = document.getElementById("hiConfirmAckWarnings");
    const ackWarnings = ackBox ? Boolean(ackBox.checked) : true;
    const notesEl = document.getElementById("hiConfirmNotesInput");
    const confirmationNotes = notesEl && notesEl.value ? notesEl.value.trim() : null;

    hiState.submittingConfirm = true;
    hiState.confirmError = null;
    renderWorkspace();

    try {
      const imported = await hiRequest(`${API_BASE}/${b.id}/confirm`, {
        method: "POST",
        body: {
          expectedVersion: b.version,
          confirmationNotes,
          acknowledgeWarnings: ackWarnings
        },
        timeout: 45000
      });
      hiState.currentBatch = imported;
      hiState.confirmModalOpen = false;
      hiState.operationBanner = {
        type: "ok",
        message: `Batch ${imported.batchCode} confirmed cleanly (${imported.importedCyclesCount} cycle(s), ${imported.importedAssignmentsCount} assignment(s) imported as LOCKED history).`
      };
      showToast(`Imported batch ${imported.batchCode}`, "success");
    } catch (err) {
      if (isVersionConflictError(err)) {
        hiState.confirmModalOpen = false;
        hiState.versionConflictBanner = `${err.message} Batch reloaded — revalidate before confirming.`;
        await openBatchDetail(b.id);
        return;
      }
      hiState.confirmError = err.message || "Confirmation failed.";
      showToast(hiState.confirmError, "error");
    } finally {
      hiState.submittingConfirm = false;
      renderWorkspace();
    }
  }

  async function handleRollbackImport() {
    if (hiState.submittingRollback || !hiState.currentBatch) return;
    const b = hiState.currentBatch;
    const reasonEl = document.getElementById("hiRollbackReasonInput");
    const reason = reasonEl && reasonEl.value ? reasonEl.value.trim() : "";
    if (!reason) {
      hiState.rollbackError = "A rollback reason is required.";
      renderWorkspace();
      return;
    }

    hiState.submittingRollback = true;
    hiState.rollbackError = null;
    renderWorkspace();

    try {
      const rolledBack = await hiRequest(`${API_BASE}/${b.id}/rollback`, {
        method: "POST",
        body: {
          expectedVersion: b.version,
          reason
        },
        timeout: 45000
      });
      hiState.currentBatch = rolledBack;
      hiState.rollbackModalOpen = false;
      hiState.operationBanner = {
        type: "ok",
        message: `Batch ${rolledBack.batchCode} safely rolled back. Imported assignments & exclusive cycles removed.`
      };
      showToast(`Rolled back batch ${rolledBack.batchCode}`, "success");
    } catch (err) {
      hiState.rollbackError = err.message || "Rollback blocked.";
      showToast(hiState.rollbackError, "error");
    } finally {
      hiState.submittingRollback = false;
      renderWorkspace();
    }
  }

  global.renderHistoricalImportView = renderHistoricalImportView;
  global.__wrmsHistoricalImport = {
    hiState,
    ALLOWED_EXTENSIONS,
    validateFileSelectionClient,
    isVersionConflictError,
    confidenceBadge,
    renderSourceInspectionCard,
    renderDashboardShell,
    renderDetailShell
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = global.__wrmsHistoricalImport;
  }
})(typeof window !== "undefined" ? window : globalThis);
