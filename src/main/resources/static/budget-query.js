const bq = id => document.getElementById(id);
const bqState = {viewerId: "", home: null};

function bqText(value) { return value === null || value === undefined || value === "" ? "—" : String(value); }

function bqAmount(value) {
  if (value === null || value === undefined || value === "") return "—";
  const number = Number(value);
  return Number.isFinite(number) ? number.toLocaleString("zh-CN", {minimumFractionDigits: 2, maximumFractionDigits: 2}) : String(value);
}

async function bqError(response) {
  try { const body = await response.json(); return body.message || body.error || ("请求失败（" + response.status + "）"); }
  catch (_) { return "请求失败（" + response.status + "）"; }
}

function bqShowState(message, kind) {
  const el = bq("bq-message");
  el.textContent = message;
  el.className = "result-message" + (kind ? " " + kind : "");
}

function bqRenderRows(entries) {
  const body = bq("bq-entries");
  body.replaceChildren();
  for (const row of entries || []) {
    const tr = document.createElement("tr");
    [row.organizationCode, row.departmentCode, row.budgetYear, row.period, row.expenseItemCode, row.projectCode,
      bqAmount(row.budgetAmount), bqAmount(row.occupiedAmount), bqAmount(row.actualAmount),
      bqAmount(row.availableAmount), row.currency].forEach(value => {
        const td = document.createElement("td");
        td.textContent = bqText(value);
        tr.appendChild(td);
      });
    body.appendChild(tr);
  }
  if (!(entries || []).length) {
    const tr = document.createElement("tr");
    const td = document.createElement("td");
    td.colSpan = 11;
    td.className = "empty";
    td.textContent = "暂无预算余额记录";
    tr.appendChild(td);
    body.appendChild(tr);
  }
  bq("bq-count").textContent = "共 " + ((entries || []).length) + " 条";
}

function bqFillQueryDefaults(viewer, entries) {
  const admin = !!viewer.allDepartments;
  bq("bq-org").value = admin ? "" : ((entries[0] && entries[0].organizationCode) || "");
  bq("bq-department").value = admin ? "" : viewer.departmentCode;
  bq("bq-org").disabled = !admin;
  bq("bq-department").disabled = !admin;
  bq("bq-project").disabled = !admin;
  bq("bq-project").placeholder = admin ? "项目预算，例如 PRJ001" : "项目预算仅预算管理员可查";
  if (admin) {
    bq("bq-query-hint").textContent = "预算管理员可按全部维度查询；组织、部门、项目编码留空表示不限。";
  } else {
    bq("bq-query-hint").textContent = "已自动锁定您的部门与组织；填写年度、期间、费用项目后查询余额，或输入申请金额校验。";
  }
  if (!admin && (entries || []).length) {
    const first = entries[0];
    bq("bq-year").value = first.budgetYear || "";
    bq("bq-period").value = first.period || "";
    bq("bq-expense").value = first.expenseItemCode || "";
  }
}

function bqRender(home) {
  bqState.home = home;
  bqState.viewerId = home.viewer ? home.viewer.viewerId : "";
  const viewer = home.viewer || {};
  bq("bq-viewer").textContent = viewer.resolved ? viewer.name + " · " + viewer.departmentName : "未识别到预算身份";
  bq("bq-viewer-detail").textContent = viewer.resolved
    ? "基础目录已映射：部门编码 " + viewer.departmentCode + " · 组织编码 " + viewer.organizationCode
    : "";
  bq("bq-role").textContent = viewer.resolved ? (viewer.allDepartments ? "预算管理员 · 全公司" : "普通用户 · 仅本部门") : "—";
  bq("bq-role").className = "badge " + (viewer.allDepartments ? "info" : "neutral");
  bq("bq-mock-note").hidden = !home.mock;
  bq("bq-demo-note").hidden = !home.demo;
  const picker = bq("bq-demo-picker");
  if (home.demo && home.identities && home.identities.length) {
    const select = bq("bq-identity");
    select.replaceChildren();
    for (const identity of home.identities) {
      const option = document.createElement("option");
      option.value = identity.viewerId;
      option.textContent = identity.name + (identity.departmentName ? " · " + identity.departmentName : " · 未配置部门");
      option.selected = identity.viewerId === viewer.viewerId;
      select.appendChild(option);
    }
    picker.hidden = false;
  } else picker.hidden = true;

  const allowed = !!viewer.resolved;
  bq("bq-data-panel").hidden = !allowed;
  bq("bq-query-panel").hidden = !allowed;
  bqShowState(home.message || "已加载预算范围。", allowed ? "" : "d-warn");
  if (!allowed) return;
  bq("bq-data-title").textContent = viewer.allDepartments ? "全公司预算" : "我的部门预算";
  bq("bq-data-subtitle").textContent = viewer.allDepartments
    ? "当前身份具有全公司预算查看权限"
    : "当前身份仅可查看所属部门（" + viewer.departmentName + "）的预算；其他部门不会显示。";
  bqRenderRows(home.entries);
  bqFillQueryDefaults(viewer, home.entries);
  bq("bq-query-result").textContent = "按当前维度查询，或输入申请金额校验。";
  bq("bq-query-result").className = "result-message";
}

async function bqLoad() {
  bqShowState("正在加载预算范围…", "");
  try {
    const params = new URLSearchParams(window.location.search);
    const loginError = params.get("loginError");
    if (loginError) {
      const messages = {
        UNMAPPED: "您的飞书账号尚未在基础目录中匹配到人员，请联系管理员补充人员和部门映射。",
        STATE: "飞书登录请求已失效，请重新从工作台入口打开。",
        NO_CODE: "未收到飞书授权码，请重新从工作台入口打开。",
        FAILED: "飞书身份验证暂时失败，请稍后重试。",
        DISABLED: "飞书登录尚未启用。"
      };
      bq("bq-viewer").textContent = "飞书身份未确认";
      bqShowState(messages[loginError] || "飞书身份验证失败，请重新打开预算查询。", "d-warn");
      return;
    }
    let viewerId = params.get("viewerId") || "";
    if (!viewerId) {
      try { viewerId = localStorage.getItem("bq.viewerId") || ""; } catch (_) {}
    }
    const url = "/api/delivery/d/budget-portal/home" + (viewerId ? "?viewerId=" + encodeURIComponent(viewerId) : "");
    const response = await fetch(url, {cache: "no-store"});
    if (!response.ok) throw Error(await bqError(response));
    const home = await response.json();
    if (!home.demo && !home.viewer.resolved) {
      window.location.assign("/api/delivery/d/budget-portal/oauth/login");
      return;
    }
    if (!viewerId && home.demo && home.identities && home.identities.length) {
      const first = home.identities[0].viewerId;
      try { localStorage.setItem("bq.viewerId", first); } catch (_) {}
      return bqLoad();
    }
    bqRender(home);
    if (viewerId && home.demo) {
      try { history.replaceState(null, "", "?viewerId=" + encodeURIComponent(viewerId)); } catch (_) {}
    }
  } catch (error) {
    bqShowState(error.message || "预算查询加载失败", "d-fail");
  }
}

function bqDimensions() {
  const value = id => bq(id).value.trim();
  return {
    organizationCode: value("bq-org") || null,
    departmentCode: value("bq-department") || null,
    budgetYear: value("bq-year") || null,
    period: value("bq-period") || null,
    expenseItemCode: value("bq-expense") || null,
    projectCode: value("bq-project") || null
  };
}

function bqQueryBody() {
  return Object.assign({viewerId: bqState.viewerId}, bqDimensions());
}

async function bqQuery() {
  const out = bq("bq-query-result");
  out.className = "result-message";
  out.textContent = "正在查询预算余额…";
  try {
    const response = await fetch("/api/delivery/d/budget-portal/query", {
      method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(bqQueryBody())
    });
    if (!response.ok) throw Error(await bqError(response));
    const data = await response.json();
    if (!data.found) out.textContent = "未找到对应预算余额。请检查部门、年度、期间、费用项目是否完整匹配。";
    else out.textContent = "找到预算余额：预算数 " + bqAmount(data.budgetAmount) + "，已占用 " + bqAmount(data.occupiedAmount)
      + "，已发生 " + bqAmount(data.actualAmount) + "，可用余额 " + bqAmount(data.availableAmount) + " " + (data.currency || "");
  } catch (error) { out.textContent = error.message || "预算查询失败"; out.className = "result-message d-fail"; }
}

async function bqCheck() {
  const out = bq("bq-query-result");
  out.className = "result-message";
  out.textContent = "正在校验预算…";
  try {
    const body = Object.assign(bqQueryBody(), {requestedAmount: bq("bq-amount").value.trim(), currency: bq("bq-currency").value.trim() || null});
    const response = await fetch("/api/delivery/d/budget-portal/check", {
      method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)
    });
    if (!response.ok) throw Error(await bqError(response));
    const data = await response.json();
    out.textContent = data.message + "：申请 " + bqAmount(data.requestedAmount)
      + (data.availableAmount !== null && data.availableAmount !== undefined ? "，可用余额 " + bqAmount(data.availableAmount) : "")
      + (data.shortfall !== null && data.shortfall !== undefined && Number(data.shortfall) > 0 ? "，缺口 " + bqAmount(data.shortfall) : "");
    out.className = "result-message " + (data.allowed ? "d-ok" : "d-fail");
  } catch (error) { out.textContent = error.message || "预算校验失败"; out.className = "result-message d-fail"; }
}

bq("bq-refresh").onclick = bqLoad;
bq("bq-identity").onchange = event => {
  const viewerId = event.target.value;
  try { localStorage.setItem("bq.viewerId", viewerId); } catch (_) {}
  try { history.replaceState(null, "", "?viewerId=" + encodeURIComponent(viewerId)); } catch (_) {}
  bqLoad();
};
bq("bq-query").onclick = bqQuery;
bq("bq-check").onclick = bqCheck;
bq("bq-query-form").onsubmit = event => { event.preventDefault(); bqQuery(); };
bqLoad();
