"use strict";
const el=id=>document.getElementById(id);
let selected=null;
function td(row,text){const c=document.createElement("td");c.textContent=text??"—";row.append(c);return c;}
let identityCache = null, identityCacheTime = 0;
function approvalIdentities() {
 if (!identityCache || Date.now() - identityCacheTime > 15000) {
  identityCacheTime = Date.now();
  identityCache = fetch("/api/delivery/common/approval-identities",{cache:"no-store"})
   .then(response => { if (!response.ok) throw Error("审批身份读取失败"); return response.json(); })
   .catch(() => { identityCache=null; return {}; });
 }
 return identityCache;
}
async function approvalIdentity(instanceId) {
 if (!instanceId) return {applicantName:"—",departmentName:"—",serialNo:""};
 const identities = await approvalIdentities();
 return identities[instanceId] || {applicantName:"待核实",departmentName:"待核实",serialNo:""};
}
function appendApprovalIdentity(row,instanceId) {
 const applicant = td(row,instanceId?"读取中…":"—");
 const department = td(row,instanceId?"读取中…":"—");
 approvalIdentity(instanceId).then(identity => {
  applicant.textContent=identity.applicantName;
  department.textContent=identity.departmentName;
 });
}
function renderMapping(record){
  selected=record;el("verify").disabled=false;el("verify-result").textContent="已登记测试结果，可重新查询两端";
  let mapping;
  try { mapping = JSON.parse(record.mapping); } catch { mapping = null; }
  if (!mapping || typeof mapping !== "object" || Array.isArray(mapping)) {
    el("mapping").className="empty";
    el("mapping").textContent="该记录没有可显示的字段映射，可重新查询两端单据。";
    return;
  }
  const table=document.createElement("table");table.className="mapping-table";
  const body=document.createElement("tbody");
  for(const [label,value] of Object.entries(mapping)){const row=document.createElement("tr");td(row,label);td(row,String(value));body.append(row);}
  table.append(body);el("mapping").className="";el("mapping").replaceChildren(table);
}
async function load(){
 try{const r=await fetch("/api/delivery/purchases",{cache:"no-store"});if(!r.ok)throw Error("HTTP "+r.status);const records=await r.json();el("connection").textContent="在线";el("count").textContent=records.length;el("verified").textContent=records.filter(x=>x.status==="VERIFIED").length;el("records").replaceChildren();
 for(const x of records){const row=document.createElement("tr");const first=td(row,"");const button=document.createElement("button");button.className="record-link";button.textContent=x.serialNo||"未取得编号";button.onclick=()=>{openApproval({instance_id:x.instanceId,serial_no:x.serialNo,approval_code:"D5E955E3-2E7A-4202-8963-C352F45AE7F5"});renderMapping(x);el("mapping").closest("details").open=true;el("mapping").scrollIntoView({block:"nearest"});};first.append(button);appendApprovalIdentity(row,x.instanceId);td(row,x.documentNo);td(row,x.status==="VERIFIED"?"建单回查成功":x.status);td(row,x.organization);td(row,x.updatedAt);el("records").append(row);}
 if(records.length)renderMapping(records[0]);
 else {const row=document.createElement("tr");const cell=td(row,"暂无真实联调任务");cell.colSpan=7;el("records").append(row);}
 }catch(e){el("connection").textContent="异常";el("records").textContent="无法读取真实联调记录";}
}
el("reload").onclick=load;
el("verify").onclick=async()=>{if(!selected)return;el("verify").disabled=true;el("verify-result").textContent="正在读取真实接口…";try{const r=await fetch("/api/delivery/verify/"+encodeURIComponent(selected.instanceId),{cache:"no-store"});const d=await r.json();el("verify-result").textContent=d.verified?"飞书审批 "+d.feishuStatus+"；金蝶单号 "+d.documentNo+"；状态 "+billStatus(d.kingdeeStatus)+"；明细 "+d.lineCount+" 行。":(d.message||"查询失败");}catch{el("verify-result").textContent="接口连接异常";}finally{el("verify").disabled=false;}};
load();
const billStatus = code => ({A:"暂存",B:"已提交",C:"已审核",D:"重新审核",Z:"暂存"}[code] ?? code ?? "—");
let catalogRecords=[];
function renderCatalog(){
 const search=el("catalog-search").value.trim().toLowerCase(), filter=el("catalog-filter").value;
 const rows=catalogRecords.filter(x=>(!search||JSON.stringify(x).toLowerCase().includes(search))&&
  (!filter||(filter==="linked"?x.instanceId:!x.instanceId)));
 const container=el("catalog-records");container.replaceChildren();
 for(const x of rows){
  const row=document.createElement("tr"), first=td(row,""), button=document.createElement("button");
  button.className="record-link";button.textContent=x.documentNo;button.onclick=()=>{
   const detail=x.lines.map(y=>[y.material_number,y.material_name,y.applyqty,y.unit_name||y.unit_number,y.reqdate].join(" / ")).join("；");
   el("catalog-detail").textContent=x.documentNo+" ｜ "+billStatus(x.status)+" ｜ "+detail+" ｜ 金额 "+(x.amount??"—");
  };first.append(button);td(row,billStatus(x.status));td(row,x.date);
  td(row,x.lines.map(y=>(y.material_name||y.material_number||"未填物料")+" × "+(y.applyqty??"—")).join("；")||"无明细");
  td(row,x.instanceId?(x.serialNo||"未取得编号"):"未关联");appendApprovalIdentity(row,x.instanceId);td(row,x.syncedAt);container.append(row);
 }
 if(!rows.length){const row=document.createElement("tr");td(row,"没有符合条件的单据").colSpan=8;container.append(row);}
 el("catalog-status").textContent="显示 "+rows.length+" / "+catalogRecords.length+" 张";
}
async function loadCatalog(){
 try{
  const [r,l]=await Promise.all([fetch("/api/delivery/catalog",{cache:"no-store"}),fetch("/api/delivery/catalog/logs",{cache:"no-store"})]);
  if(!r.ok||!l.ok)throw Error("请求失败");catalogRecords=await r.json();renderCatalog();
  const logs=await l.json();el("catalog-logs").replaceChildren();
  for(const x of logs){const row=document.createElement("tr");td(row,x.operation);td(row,x.outcome);td(row,x.duration_ms);td(row,x.error_message);td(row.created_at);el("catalog-logs").append(row);}
 }catch{el("catalog-status").textContent="目录读取失败";}
}
el("catalog-search").oninput=renderCatalog;el("catalog-filter").onchange=renderCatalog;
el("catalog-refresh").onclick=async()=>{
 const b=el("catalog-refresh");b.disabled=true;el("catalog-status").textContent="正在同步金蝶…";
 try{const r=await fetch("/api/delivery/catalog/refresh",{method:"POST"});if(!r.ok)throw Error("同步失败");await loadCatalog();await load();}
 catch{el("catalog-status").textContent="同步失败，请查看日志";}finally{b.disabled=false;}
};
el("reload").onclick=()=>{load();loadCatalog();};
loadCatalog();setInterval(loadCatalog,60000);

let purchaseApprovals=[];
async function loadApprovals(){
 try{
  const r=await fetch("/api/delivery/catalog/approvals",{cache:"no-store"});if(!r.ok)throw Error("请求失败");
  purchaseApprovals=await r.json();renderPurchaseApprovals();
 }catch{el("approval-result").textContent="无法读取审批记录";}
}
function renderPurchaseApprovals(){
 const search=el("approval-search").value.trim();
 const rows=purchaseApprovals.filter(x=>!search||String(x.serial_no||"").includes(search));el("approval-records").replaceChildren();
  const labels={VERIFIED:"已建单",WAITING_APPROVAL:"等待审批",NEEDS_MAPPING:"待配置映射",FAILED:"失败"};
  for(const x of rows){const row=document.createElement("tr");const first=td(row,"");const detail=document.createElement("button");detail.className="record-link";detail.textContent=x.serial_no||"未取得编号";detail.onclick=()=>openApproval({...x,approval_code:"D5E955E3-2E7A-4202-8963-C352F45AE7F5"});first.append(detail);appendApprovalIdentity(row,x.instance_id);td(row,approvalState(x.approval_status));
    td(row,x.document_no?"已关联":labels[x.status]||x.status);
    const docCell=td(row,x.document_no);
    if(x.purchase_order_no){docCell.append(document.createElement("br"),document.createTextNode("采购订单 "+x.purchase_order_no));}
    if(x.purchase_receipt_no){docCell.append(document.createElement("br"),document.createTextNode("采购入库 "+x.purchase_receipt_no+(x.purchase_receipt_status==="B"?"（待审核）":x.purchase_receipt_status==="C"?"（已审核）":"")));}
    if(x.outbound_no){docCell.append(document.createElement("br"),document.createTextNode("领料出库 "+x.outbound_no));}
    td(row,[x.last_error,x.outbound_error,x.inbound_error].filter(Boolean).join("；"));
   const action=td(row,"");
   if(!x.document_no&&(x.status==="NEEDS_MAPPING"||x.status==="FAILED")){
    const b=document.createElement("button");b.className="record-link";b.textContent="配置测试映射";
    b.onclick=()=>configureMapping(x.instance_id,x.serial_no);action.append(b);
   }
   if(x.document_no&&x.involves_warehouse&&!x.outbound_no&&x.outbound_status!=="PENDING"&&x.outbound_status!=="RUNNING"){
    const b=document.createElement("button");b.className="record-link";
    b.textContent=(x.outbound_status==="FAILED"||x.outbound_status==="NEEDS_MAPPING")?"重试领料出库":"生成领料出库单";
    b.onclick=async()=>{
     b.disabled=true;el("approval-result").textContent="正在生成并审核领料出库单…";
     try{
      const response=await fetch("/api/delivery/catalog/approvals/"+encodeURIComponent(x.instance_id)+"/outbound",{method:"POST"});
      const result=await response.json();
      el("approval-result").textContent=result.success
        ? "领料出库单已生成并审核："+((result.document&&result.document.billno)||"")
        : "领料出库未完成："+(result.error||result.stage||"请查看任务记录");
      await loadApprovals();await load();await loadCatalog();
     }catch{el("approval-result").textContent="领料出库请求失败";}
     finally{b.disabled=false;}
    };
    action.append(b);
    }
    if(x.document_no&&!x.involves_warehouse&&(!x.purchase_receipt_no||x.purchase_receipt_status==="A")&&x.inbound_status!=="PENDING"&&x.inbound_status!=="RUNNING"){
     const b=document.createElement("button");b.className="record-link";
     b.textContent=(x.inbound_status==="FAILED"||x.inbound_status==="NEEDS_MAPPING")?"重试采购入库流程":"生成采购订单及入库单";
     b.onclick=async()=>{
      b.disabled=true;el("approval-result").textContent="正在生成采购订单、采购入库单…";
      try{
       const response=await fetch("/api/delivery/catalog/approvals/"+encodeURIComponent(x.instance_id)+"/inbound",{method:"POST"});
       const result=await response.json();
       el("approval-result").textContent=result.success
         ? "采购入库单已提交，等待人工审核："+((result.purchaseReceipt&&result.purchaseReceipt.billno)||"")
         : "采购入库流程未完成："+(result.error||result.stage||"请查看任务记录");
       await loadApprovals();await load();await loadCatalog();
      }catch{el("approval-result").textContent="采购入库流程请求失败";}
      finally{b.disabled=false;}
     };
     action.append(b);
    }
   el("approval-records").append(row);}
  if(!rows.length){const row=document.createElement("tr");td(row,"没有符合条件的审批").colSpan=8;el("approval-records").append(row);}
}
el("approval-search").oninput=renderPurchaseApprovals;
el("approval-refresh").onclick=async()=>{
 const b=el("approval-refresh"); b.disabled=true;el("approval-result").textContent="正在获取审批及处理已配置映射…";
 try{const r=await fetch("/api/delivery/catalog/approvals/refresh",{method:"POST"});if(!r.ok)throw Error("同步失败");const d=await r.json();
  el("approval-result").textContent="已检查 "+d.count+" 份审批";await loadApprovals();await load();await loadCatalog();}
 catch{el("approval-result").textContent="审批同步失败";}finally{b.disabled=false;}
};
loadApprovals();setInterval(loadApprovals,60000);

async function configureMapping(id,serialNo){
 const panel=el("approval-mapping");panel.replaceChildren();el("approval-result").textContent="正在加载可用测试编码…";
 try{
  const r=await fetch("/api/delivery/catalog/approvals/"+encodeURIComponent(id)+"/mapping");if(!r.ok)throw Error("查询失败");
  const d=await r.json(), title=document.createElement("strong");title.textContent="审批 "+(serialNo||"未取得编号");panel.append(title);
  const choices=[];
  for(const code of d.sourceCodes){
   const label=document.createElement("label");label.textContent="原始编码 "+(code||"空")+" → ";
   const select=document.createElement("select");const prompt=document.createElement("option");prompt.value="";prompt.textContent="选择测试物料";select.append(prompt);
   d.options.forEach((o,i)=>{const opt=document.createElement("option");opt.value=String(i);opt.textContent=o.organization+" / "+o.code+" / "+o.unit+" / "+o.name;select.append(opt);});
   label.append(select);panel.append(label);choices.push({code,select});
  }
  const button=document.createElement("button");button.className="primary";button.textContent="保存测试映射";panel.append(button);
  button.onclick=async()=>{
   const materials=Object.create(null);let organization=null;
   for(const x of choices){if(x.select.value===""){el("approval-result").textContent="请选择每项物料";return;}const o=d.options[Number(x.select.value)];
    if(organization&&organization!==o.organization){el("approval-result").textContent="本次申请需要统一组织";return;}organization=o.organization;materials[x.code]={code:o.code,unit:o.unit};}
   button.disabled=true;try{const r=await fetch("/api/delivery/catalog/approvals/"+encodeURIComponent(id)+"/mapping",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({organization,materials})});
    if(!r.ok)throw Error("保存失败");panel.replaceChildren();el("approval-result").textContent="测试映射已保存，下次审批同步将尝试建单。";}
   catch{el("approval-result").textContent="映射保存失败";}finally{button.disabled=false;}
  };
  el("approval-result").textContent="请选择测试账套已有单据中的物料及单位。";
 }catch{el("approval-result").textContent="无法加载审批或可用物料";}
}
const modules = {
 PROCUREMENT: ["采购申请", "查看采购申请、金蝶单据与办理进度"],
 EXPENSE: ["费用报销", "查看综合、会议培训及差旅报销"],
 PAYMENT: ["支付申请", "查看支付审批及办理进度"],
 ASSET: ["固定资产", "资产卡片、审批字段校验与可见范围"],
 INVENTORY: ["物料与库存", "查看金蝶物料目录及库存业务"],
 BUDGET: ["预算管理", "预算余额查询、校验与飞书同步"],
 FOUNDATION: ["基础数据管理", "统一维护组织、部门和人员编码映射"]
};
const templateNames = {
 "D5E955E3-2E7A-4202-8963-C352F45AE7F5": "采购申请",
 "FAE9A4CA-15C3-4F93-8A7B-237BDFECE694": "综合费用报销",
 "A03BA632-F22F-4788-A211-C75BCF8133CB": "会议 / 培训报销",
 "908D8523-32F6-46CC-B43F-186E7733FFE6": "差旅报销",
 "FE4B99C5-D682-4197-B689-3B3089E81F91": "支付申请",
 "E111E742-A4C4-43AB-907D-75857CE6A925": "固定资产申请"
};
const approvalState = code => ({APPROVED:"已通过",PENDING:"审批中",REJECTED:"已驳回",CANCELED:"已撤销",DELETED:"已删除"}[code] || code || "未知");
let activeModule = "PROCUREMENT", commonApprovals = [], moduleStatuses = [];
const financeChecks = new Map();
const financeCheckLabels = {
 PENDING: "待配置金蝶查询",
 KINGDEE_TEST_ACCOUNT_REQUIRED: "待配置金蝶测试账套地址",
 MAPPING_PENDING: "待配置飞书字段映射",
 INVALID_FIELDS: "飞书字段缺失或格式不符",
 PAYMENT_FIELDS_MAPPED: "飞书字段已核验 · 待配置金蝶付款接口",
 MATCHED: "金蝶金额已核对",
 PUSHED_CREATED: "建单回查成功",
 PUSHED_ALREADY: "已推送金蝶 · 复用单据",
 INVOICE_DUPLICATE: "发票重复，未推送",
 INVOICE_UNREADABLE: "发票号无法识别，未推送",
 AMOUNT_MISMATCH: "金额与金蝶单据不一致",
 PUSH_FAILED: "推送失败，待重试",
 NO_DOCUMENT: "未推送",
 BUDGET_INSUFFICIENT: "预算不足，未推送",
 ERROR: "暂时无法核对"
};
function switchModule(module) {
 activeModule = module;
 document.querySelectorAll("[data-module]").forEach(button => {
  const active = button.dataset.module === module;
  button.classList.toggle("active", active);
  button.setAttribute("aria-pressed", active);
 });
 document.querySelectorAll("[data-view]").forEach(section => section.hidden = section.dataset.view !== module);
 el("module-title").textContent = modules[module][0];
 el("module-note").textContent = modules[module][1];
 el("common-panel").hidden = module === "PROCUREMENT" || module === "FOUNDATION";
 document.querySelector(".module-status").hidden = module === "FOUNDATION";
 if (module === "FOUNDATION") loadFoundation();
 loadFoundationTests(module);
 el("common-result").textContent = "";
 renderCommonApprovals();
 renderModuleStatus();
 loadDModule();
}
document.querySelectorAll("[data-module]").forEach(button => button.onclick = () => switchModule(button.dataset.module));
function renderCommonApprovals() {
 const rows = commonApprovals.filter(x => x.business_type === activeModule && templateNames[x.approval_code]);
 const body = el("common-records"); body.replaceChildren();
 for (const x of rows) {
  const row = document.createElement("tr"), cell = td(row, ""), button = document.createElement("button");
  button.className = "record-link"; button.textContent = x.serial_no || "未取得编号";
  button.onclick = () => openApproval(x);
  cell.append(button);
  td(row, templateNames[x.approval_code]);
  td(row, x.application_type || "—");
  appendApprovalIdentity(row,x.instance_id);
  td(row, approvalState(x.approval_status));
  const sync = td(row, ({AWAITING_ERP:"待金蝶接口",NEEDS_MAPPING:"待字段映射",WAITING_APPROVAL:"等待审批",FAILED:"验证异常",VERIFIED:"已核对"})[x.sync_status] || "待处理");
  const finance = ["EXPENSE", "PAYMENT"].includes(activeModule);
  const approved = x.approval_status === "APPROVED";
  if (finance && (approved || x.finance_state)) {
   const local = financeChecks.get(x.instance_id);
   const status = local?.pending || !x.finance_state || (activeModule === "PAYMENT" && local) ? local :
    {state:x.finance_state, documentNo:x.finance_document_no, invoiceStatus:x.finance_invoice_status, errorType:x.finance_error_type};
   const label = document.createElement("span");
   const documentNo = status?.documentNo;
   label.textContent = status?.pending ? "正在处理…" : financeCheckLabels[status?.state] || "未处理";
   if (activeModule === "PAYMENT" && status?.state === "NO_DOCUMENT") label.textContent = "金蝶未查到对应单据";
   if (documentNo && status.state === "PUSHED_CREATED") label.textContent += " · 单号 " + documentNo;
   if (documentNo && status.state === "PUSHED_ALREADY") label.textContent += " " + documentNo;
   if (status?.invoiceStatus === "INVOICE_SKIPPED") label.textContent += " · 无发票号，已跳过查重";
   if (status?.state === "PUSH_FAILED" && status?.errorType) {
    label.title = status.errorType;
    const detail = String(status.errorType);
    label.textContent += " · " + (detail.length > 40 ? detail.slice(0, 40) + "…" : detail);
   }
   sync.replaceChildren(label);
   if (approved) {
    const actions = activeModule === "PAYMENT"
     ? [["核验字段", false], ["检查并推送", true]]
     : [["检查并推送", true]];
    for (const [text, push] of actions) {
     const check = document.createElement("button");
     check.className = "record-link";
     check.textContent = text;
     check.disabled = status?.pending === true;
     check.onclick = () => checkFinanceAmount(x.instance_id, push);
     sync.append(" ", check);
    }
   }
  }
  td(row, x.updated_at ? new Date(x.updated_at).toLocaleString("zh-CN") : "—");
  body.append(row);
 }
  if (!rows.length) {
   const row = document.createElement("tr");
   td(row, "暂无真实审批记录").colSpan = 8; body.append(row);
 }
}
async function checkFinanceAmount(instanceId, push) {
 if (financeChecks.get(instanceId)?.pending) return;
 financeChecks.set(instanceId, {pending:true});
 renderCommonApprovals();
 let result = {state:"ERROR"};
 try {
  const response = await fetch("/api/delivery/common/approvals/" + encodeURIComponent(instanceId) + "/finance-check",
   {method:push ? "POST" : "GET", cache:"no-store"});
  if (response.ok) {
   const data = await response.json();
   if (Object.hasOwn(financeCheckLabels, data.state)) result = data;
   if (push) await commonLoad();
  }
 } catch {
  result = {state:"ERROR"};
 } finally {
  financeChecks.set(instanceId, result);
  renderCommonApprovals();
 }
}
function detailFields(fields, container) {
 for (const field of fields) {
  const item = document.createElement("div"); item.className = "detail-field";
  const label = document.createElement("strong"); label.textContent = field.name; item.append(label);
  if (field.rows) {
   field.rows.forEach((row, index) => {
    const card = document.createElement("div"); card.className = "detail-line";
    const heading = document.createElement("h3"); heading.textContent = "明细 " + (index + 1);
    card.append(heading); detailFields(row, card); item.append(card);
   });
  } else {
   const value = document.createElement("span"); value.textContent = field.value ?? "—"; item.append(value);
  }
  container.append(item);
 }
}
let detailRequest = 0;
async function openApproval(record) {
 const request = ++detailRequest;
 el("dialog-title").textContent = templateNames[record.approval_code];
 el("dialog-status").textContent = approvalState(record.approval_status) + (record.serial_no ? " · 编号 " + record.serial_no : "");
 el("dialog-fields").textContent = "正在读取审批明细…";
 el("approval-dialog").showModal();
 try {
  const response = await fetch("/api/delivery/common/approvals/" + encodeURIComponent(record.instance_id), {cache:"no-store"});
  if (!response.ok) throw Error();
  const detail = await response.json();
  if (request === detailRequest) el("dialog-status").textContent = approvalState(detail.status) + (record.serial_no ? " · 编号 " + record.serial_no : "");
  if (request !== detailRequest) return;
  el("dialog-fields").replaceChildren();
  const identity = await approvalIdentity(record.instance_id);
  if (request !== detailRequest) return;
  detailFields([{name:"申请人",value:identity.applicantName},{name:"所属部门",value:identity.departmentName},...detail.fields], el("dialog-fields"));
  try {
   const mappingResponse = await fetch("/api/delivery/common/approvals/" + encodeURIComponent(record.instance_id) + "/foundation", {cache:"no-store"});
   if (mappingResponse.ok && request === detailRequest) {
    const mapping = await mappingResponse.json();
    if (request !== detailRequest) return;
    const labels = {ORGANIZATION:"组织",PERSON:"人员",DEPARTMENT:"部门"};
    const note = document.createElement("p");
    note.className = "note";
    note.textContent = mapping.missing.length ? "基础数据待映射：" + mapping.missing.map(x => labels[x] || x).join("、") : "基础数据编码已匹配";
    el("dialog-fields").prepend(note);
   }
  } catch {}
 } catch {
  if (request === detailRequest) el("dialog-fields").textContent = "暂时无法读取明细，请稍后重试。";
 }
}
el("close-dialog").onclick = () => { ++detailRequest; el("approval-dialog").close(); };
function renderModuleStatus() {
 const linkedLabel = el("module-linked-label");
 if (linkedLabel) linkedLabel.textContent = activeModule === "EXPENSE" ? "已推金蝶" : "金蝶已核对";
 const status = moduleStatuses.find(x => x.business === activeModule);
 if(!status) return;
 el("module-approvals").textContent = status.approvals;
 el("module-linked").textContent = status.linked;
 el("module-waiting").textContent = status.waiting;
 el("module-failed").textContent = status.failed;
 const tasks = [...status.captureTasks, ...(status.materialTask || [])];
 const failed = tasks.some(x=>x.status==="FAILED");
 const running = tasks.some(x=>x.status==="RUNNING");
 el("module-health").textContent = failed ? "存在接口异常" : running ? "正在读取数据" :
   tasks.length ? "最近一次数据读取正常" : status.templateCount ? "等待首次同步" : "暂无真实业务模板";
 if(activeModule==="INVENTORY") el("module-health").textContent += " · 已同步物料 "+(status.materialCount||0)+" 条";
 const time=tasks.map(x=>x.updated_at).filter(Boolean).sort().at(-1);
 el("module-last-update").textContent=time?"最近任务更新 "+new Date(time).toLocaleString("zh-CN"):"尚无运行记录";
}
async function commonLoad() {
 try {
  const [m,a,s] = await Promise.all([fetch("/api/delivery/common/materials"),fetch("/api/delivery/common/approvals"),fetch("/api/delivery/common/module-status")]);
  if (!m.ok || !a.ok || !s.ok) throw Error("查询失败");
  const materials = await m.json(); commonApprovals = await a.json(); moduleStatuses = await s.json(); renderModuleStatus();
  el("material-records").replaceChildren();
  for(const x of materials){const row=document.createElement("tr");td(row,x.organization_code);td(row,x.material_code);td(row,x.material_name);td(row,x.specification??"—");td(row,x.unit_code);td(row,x.available_quantity??"—");td(row,({OK:"正常",NO_RECORD:"未查到",ERROR:"查询失败",DISABLED:"停用"})[x.query_state]||"未同步");td(row,x.queried_at??"—");td(row,x.active?"有效":"停用");el("material-records").append(row);}
  renderCommonApprovals();
  el("material-result").textContent = "已读取 " + materials.length + " 条真实物料";
 } catch {
  el("material-result").textContent = "公共资料读取失败";
  el("common-result").textContent = "审批记录读取失败"; el("module-health").textContent="运行状态读取失败";
 }
}
el("material-refresh").onclick=async()=>{el("material-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/materials/refresh",{method:"POST"});if(!r.ok)throw Error();await commonLoad();}catch{el("material-result").textContent="物料同步失败";}finally{el("material-refresh").disabled=false;}};
el("common-refresh").onclick=async()=>{el("common-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/approvals/refresh",{method:"POST"});if(!r.ok)throw Error();const results=await r.json();const selected=results.filter(x=>x.business===activeModule);el("common-result").textContent=selected.length?selected.map(x=>(templateNames[x.template]||modules[activeModule][0])+"："+(x.success?x.count+" 条":"同步失败")).join("；"):"当前模块暂无真实审批模板";await commonLoad();}catch{el("common-result").textContent="审批同步失败";}finally{el("common-refresh").disabled=false;}};
function dFormatAmount(value){
 if(value===null||value===undefined||value==="")return "—";
 const n=Number(value);
 return Number.isFinite(n)?n.toLocaleString("zh-CN",{minimumFractionDigits:2,maximumFractionDigits:2}):String(value);
}
async function dError(response){
 try{const d=await response.json();return d.message||d.error||("HTTP "+response.status);}catch{return "HTTP "+response.status;}
}
function loadDModule(){
 if(activeModule==="ASSET"){
  loadDAssetCards();
  loadDAssetVisible();
 } else if(activeModule==="BUDGET"){
  loadDBudgets();
 }
}
let dAssetCardsRequest=0;
async function loadDAssetCards(){
 const button=el("d-asset-cards-refresh"),status=el("d-asset-cards-status"),body=el("d-asset-cards-body"),result=el("d-asset-cards-result");
 if(!button||!body)return;
 const request=++dAssetCardsRequest;
 button.disabled=true;status.textContent="正在读取真实资产卡片…";result.textContent="";
 try{
  const keyword=el("d-asset-cards-keyword").value.trim();
  const response=await fetch("/api/delivery/d/assets/cards?keyword="+encodeURIComponent(keyword),{cache:"no-store"});
  const data=await response.json().catch(()=>({}));
  if(request!==dAssetCardsRequest)return;
  if(!response.ok)throw Error(data.message||("HTTP "+response.status));
  const cards=Array.isArray(data.cards)?data.cards:[];
  body.replaceChildren();
  for(const card of cards){
   const row=document.createElement("tr");
   td(row,card.billno||card.number||"—");
   td(row,card.number||"—");
   td(row,card.assetname||"—");
   td(row,dFormatAmount(card.assetamount));
   td(row,card.org_name||"—");
   td(row,billStatus(card.billstatus));
   body.append(row);
  }
  if(!cards.length){
   const row=document.createElement("tr");
   td(row,keyword?"没有匹配的资产卡片":"金蝶测试组织暂无资产卡片").colSpan=6;body.append(row);
  }
  status.textContent="共 "+(data.totalCount??cards.length)+" 张，返回 "+(data.returnedCount??cards.length)+" 张";
  result.textContent="数据来源：真实金蝶资产卡片接口（组织 "+(data.organizationCode||"ryhk.test")+"）"+(data.fetchedAt?" · "+new Date(data.fetchedAt).toLocaleString("zh-CN"):"");
 }catch(error){
  if(request!==dAssetCardsRequest)return;
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"资产卡片读取失败").colSpan=6;body.append(row);
  status.textContent="查询失败";result.textContent=error.message||"金蝶资产卡片查询失败";
 }finally{
  if(request===dAssetCardsRequest)button.disabled=false;
 }
}
let dAssetVisibleRequest=0;
async function loadDAssetVisible(){
 const button=el("d-asset-visible-load"),status=el("d-asset-visible-status"),body=el("d-asset-visible-body"),result=el("d-asset-visible-result");
 if(!body)return;
 const request=++dAssetVisibleRequest;
 const dept=el("d-asset-visible-dept").value.trim();
 if(!dept){status.textContent="请填写调用人部门编码";return;}
 button.disabled=true;status.textContent="正在查询…";
 try{
  const response=await fetch("/api/delivery/d/assets/visible",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({requesterDepartmentCode:dept,keyword:el("d-asset-visible-keyword").value.trim()||null})});
  if(!response.ok)throw Error(await dError(response));
  const d=await response.json();
  if(request!==dAssetVisibleRequest)return;
  body.replaceChildren();
  for(const card of d.cards||[]){
   const row=document.createElement("tr");
   td(row,card.assetCode||"—");td(row,card.assetName||"—");td(row,card.model||"—");
   td(row,card.useDepartmentCode||"—");td(row,card.responsiblePersonId||"—");td(row,card.inStock?"是":"否");
   body.append(row);
  }
  if(!(d.cards||[]).length){
   const row=document.createElement("tr");td(row,"没有可见资产").colSpan=6;body.append(row);
  }
  status.textContent="可见 "+(d.cards||[]).length+" 张";
  result.textContent=d.mock?"当前使用 D 模块内置演示资产，不代表金蝶真实资产卡片。":"数据来源：当前资产卡片读取适配器。";
 }catch(error){
  if(request!==dAssetVisibleRequest)return;
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"查询失败").colSpan=6;body.append(row);
  status.textContent="查询失败";result.textContent=error.message||"资产可见范围查询失败";
 }finally{if(request===dAssetVisibleRequest)button.disabled=false;}
}
function dBudgetDimensions(){
 const value=id=>el(id).value.trim()||null;
 return {organizationCode:value("d-budget-org"),departmentCode:value("d-budget-department"),budgetYear:value("d-budget-year"),period:value("d-budget-period"),expenseItemCode:value("d-budget-expense"),projectCode:value("d-budget-project")};
}
function dBudgetBalanceText(d){
 return "预算数 "+dFormatAmount(d.budgetAmount)+"，已占用 "+dFormatAmount(d.occupiedAmount)+"，已发生 "+dFormatAmount(d.actualAmount)+"，可用余额 "+dFormatAmount(d.availableAmount)+" "+(d.currency||"");
}
async function loadDBudgets(){
 const body=el("d-budget-balances"),result=el("d-budget-balances-result"),mode=el("d-budget-mode");
 if(!body)return;
 result.textContent="正在读取预算余额…";
 try{
  const response=await fetch("/api/delivery/d/budget/balances",{cache:"no-store"});
  if(!response.ok)throw Error(await dError(response));
  const data=await response.json();
  body.replaceChildren();
  for(const d of data.entries||[]){
   const row=document.createElement("tr");
   td(row,d.organizationCode||"—");td(row,d.departmentCode||"—");td(row,d.budgetYear||"—");td(row,d.period||"—");
   td(row,d.expenseItemCode||"—");td(row,d.projectCode||"—");td(row,dFormatAmount(d.budgetAmount));
   td(row,dFormatAmount(d.occupiedAmount));td(row,dFormatAmount(d.actualAmount));
   td(row,dFormatAmount(d.availableAmount));td(row,d.currency||"—");
   body.append(row);
  }
  if(!(data.entries||[]).length){
   const row=document.createElement("tr");td(row,"暂无预算余额记录").colSpan=11;body.append(row);
  }
  mode.textContent=data.mock?"当前为 Mock 模拟预算（真实金蝶预算未接入）":"数据源："+(data.mode||"已接入");
  mode.classList.toggle("real",!data.mock);
  result.textContent="共 "+(data.entries||[]).length+" 条预算余额。可用余额 = 预算数 - 已占用 - 已发生。";
 }catch(error){
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"预算余额读取失败").colSpan=11;body.append(row);
  result.textContent=error.message||"预算余额读取失败";
 }
}
function dSetBudgetResult(text,kind){
 const result=el("d-budget-result");result.textContent=text;result.className="result-message"+(kind?" "+kind:"");
}
el("d-asset-cards-refresh").onclick=loadDAssetCards;
el("d-asset-cards-keyword").onkeydown=event=>{if(event.key==="Enter")loadDAssetCards();};
el("d-asset-visible-load").onclick=loadDAssetVisible;
el("d-asset-visible-keyword").onkeydown=event=>{if(event.key==="Enter")loadDAssetVisible();};
el("d-budget-refresh").onclick=loadDBudgets;
el("d-budget-query").onclick=async()=>{
 dSetBudgetResult("正在查询预算余额…","");
 try{
  const response=await fetch("/api/delivery/d/budget/query",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(dBudgetDimensions())});
  if(!response.ok)throw Error(await dError(response));
  const d=await response.json();
  if(!d.found)dSetBudgetResult("未找到对应预算，请联系财务确认预算方案。","d-warn");
  else dSetBudgetResult("找到预算余额："+dBudgetBalanceText(d),"d-ok");
 }catch(error){dSetBudgetResult(error.message||"预算查询失败","d-fail");}
};
el("d-budget-check").onclick=async()=>{
 dSetBudgetResult("正在校验预算…","");
 try{
  const body={...dBudgetDimensions(),requestedAmount:el("d-budget-amount").value.trim(),currency:el("d-budget-currency").value.trim()||null};
  const response=await fetch("/api/delivery/d/budget/check",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(body)});
  if(!response.ok)throw Error(await dError(response));
  const d=await response.json();
  const text=d.message+"：申请 "+dFormatAmount(d.requestedAmount)+(d.availableAmount!==null&&d.availableAmount!==undefined?"，可用余额 "+dFormatAmount(d.availableAmount):"")+(d.shortfall!==null&&d.shortfall!==undefined&&Number(d.shortfall)>0?"，缺口 "+dFormatAmount(d.shortfall):"");
  dSetBudgetResult(text,d.allowed?"d-ok":"d-fail");
 }catch(error){dSetBudgetResult(error.message||"预算校验失败","d-fail");}
};
el("d-budget-sync").onclick=async()=>{
 const button=el("d-budget-sync");button.disabled=true;dSetBudgetResult("正在同步预算余额…","");
 try{
  const response=await fetch("/api/delivery/d/budget/sync",{method:"POST"});
  if(!response.ok)throw Error(await dError(response));
  const d=await response.json();
  dSetBudgetResult("已同步 "+d.syncedCount+" 条预算余额到 "+(d.target||"飞书")+(d.syncedAt?"（"+new Date(d.syncedAt).toLocaleString("zh-CN")+"）":""),"d-ok");
 }catch(error){dSetBudgetResult(error.message||"预算同步失败","d-fail");}
 finally{button.disabled=false;}
};
el("reload").onclick = () => { load(); loadCatalog(); loadApprovals(); commonLoad(); if(activeModule==="ASSET")loadDModule(); if(activeModule==="BUDGET")loadDModule(); };
switchModule("PROCUREMENT");
commonLoad();setInterval(commonLoad,60000);
