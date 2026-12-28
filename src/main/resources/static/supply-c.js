"use strict";
(() => {
  const byId = id => document.getElementById(id);
  const stageName = {
    PENDING: "待处理", RUNNING: "处理中", WAITING_APPROVAL: "等待审批",
    NEEDS_MAPPING: "待确认字段与接口", FAILED: "处理失败", UNKNOWN: "结果待确认",
    REVIEW_REQUIRED: "需人工核对", SKIPPED: "未建单",
    SAVED_AWAITING_STOCK: "已建单，等待库存生效", SAVED_STOCK_READBACK: "已建单并查回可用量"
  };
  const billStatusName = { A: "暂存", B: "已提交", C: "已审核" };
  async function request(path, options = {}) {
    const response = await fetch(path, {cache: "no-store", ...options});
    const body = await response.json();
    if (!response.ok) throw new Error(body.message || "请求失败，请检查服务与接口配置");
    return body;
  }
  const cell = (row, value) => {
    const td = document.createElement("td"); td.textContent = value ?? "—"; row.append(td); return td;
  };
  byId("c-stock-form").onsubmit = async event => {
    event.preventDefault();
    const form = event.currentTarget, button = form.querySelector("button");
    button.disabled = true; byId("c-stock-result").textContent = "正在查询金蝶…";
    try {
      const query = Object.fromEntries(new FormData(form));
      Object.keys(query).forEach(key => query[key] = query[key].trim());
      const result = await request("/api/delivery/c/available", {
        method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(query)
      });
      byId("c-stock-result").textContent = "可用量：" + result.availableQuantity + "（单位编码 " + result.context.unit +
        "）；组织 " + result.context.organization + "；仓库 " + result.context.warehouse +
        "；物料 " + result.context.material + "；查询时间 " + result.queriedAt;
    } catch (error) { byId("c-stock-result").textContent = error.message; }
    finally { button.disabled = false; }
  };
  function inventoryApproval(row, instanceId, identities) {
    const identity=identities[instanceId];
    const number=cell(row,instanceId?"":"未关联");
    if(instanceId) purchaseLink(number,identity?.serialNo || "未取得编号",()=>openApproval({
      instance_id:instanceId,serial_no:identity?.serialNo,title:"出入库审批"
    }));
    cell(row,identity?.applicantName || (instanceId?"待核实":"—"));
    cell(row,identity?.departmentName || (instanceId?"待核实":"—"));
  }
  async function load() {
    try {
      const records = await request("/api/delivery/c/inventory"), target = byId("c-inventory-records");
      const identities=await approvalIdentities();
      target.replaceChildren();
      for (const record of records) {
        const r = Object.fromEntries(Object.entries(record).map(([k,v]) => [k.toLowerCase(),v]));
        const row = document.createElement("tr");
        inventoryApproval(row,r.instance_id,identities);
        cell(row,stageName[r.status] || r.status); cell(row,creationTime(r.created_at)); cell(row,r.retry_count); cell(row,r.last_error);
        const actions = cell(row, "");
        const detail = document.createElement("button"); detail.type = "button"; detail.textContent = "查看详情";
        detail.onclick = () => {
          rowDialog(row,"出入库任务详情",1);
          if (!r.request_payload) return;
          const more=document.createElement("details"),summary=document.createElement("summary"),pre=document.createElement("pre");
          summary.textContent="查看任务参数";
          pre.style.cssText="white-space:pre-wrap;overflow-wrap:anywhere";
          try { pre.textContent=JSON.stringify(JSON.parse(r.request_payload),null,2); }
          catch { pre.textContent="任务参数暂时无法解析"; }
          more.append(summary,pre);
          el("dialog-fields").append(more);
        };
        actions.append(detail);
        if (r.instance_id) {
          const retry = document.createElement("button"); retry.type = "button"; retry.textContent = "重新核对";
          retry.onclick = async () => {
            retry.disabled = true;
            try {
              const result = await request("/api/delivery/c/inventory/" + encodeURIComponent(r.instance_id) + "/retry", {method:"POST"});
              byId("c-inventory-result").textContent = stageName[result.stage] || result.stage;
              await load();
            } catch (error) { byId("c-inventory-result").textContent = error.message; }
            finally { retry.disabled = false; }
          };
          actions.append(retry);
        }
        target.append(row);
      }
      if (!records.length) { const row=document.createElement("tr");cell(row,"暂无飞书触发的出入库任务").colSpan=8;target.append(row); }
      finishList(target);
    } catch (error) { byId("c-inventory-result").textContent=error.message; }
  }
  async function loadCatalog() {
    const target = byId("c-inventory-catalog-records"), result = byId("c-inventory-catalog-result");
    try {
      const records = await request("/api/delivery/c/inventory/catalog");
      const identities=await approvalIdentities();
      target.replaceChildren();
      for (const r of records) {
        const row = document.createElement("tr");
        cell(row, r.documentNo);
        cell(row, r.direction === "IN" ? "其他入库" : "其他出库");
        cell(row, billStatusName[r.status] || r.status || "—");
        cell(row, r.date || "—");
        cell(row, r.organization || "—");
        cell(row, r.warehouse || "—");
        cell(row, r.lineSummary || "列表未返回明细");
        inventoryApproval(row,r.instanceId,identities);
        cell(row,creationTime(r.createdAt));
        target.append(row);
        linkRow(row,0,"金蝶出入库单据");
      }
      if (!records.length) {
        const row = document.createElement("tr");
        const empty = cell(row, "暂无金蝶出入库单据，可点击“同步金蝶出入库单据”");
        empty.colSpan = 11;
        target.append(row);
      }
      finishList(target);result.textContent="";
    } catch (error) { result.textContent = error.message; }
  }
  byId("c-inventory-refresh").onclick = load;
  byId("c-inventory-catalog-refresh").onclick = async () => {
    const button = byId("c-inventory-catalog-refresh");
    button.disabled = true; byId("c-inventory-catalog-result").textContent = "正在同步金蝶出入库单据…";
    try {
      const result = await request("/api/delivery/c/inventory/catalog/refresh", { method: "POST" });
      await loadCatalog();
      byId("c-inventory-catalog-result").textContent = result.success
        ? "同步完成，共同步 " + result.count + " 张金蝶出入库单据"
        : "部分同步未成功：" + (result.errors || []).join("；") + "；已同步 " + result.count + " 张";
    } catch (error) { byId("c-inventory-catalog-result").textContent = error.message; }
    finally { button.disabled = false; }
  };
  load();
  loadCatalog();
})();
