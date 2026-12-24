"use strict";
const el=id=>document.getElementById(id);
let selected=null;
function td(row,text){const c=document.createElement("td");c.textContent=text??"—";row.append(c);return c;}
function renderMapping(record){
  selected=record;el("verify").disabled=false;el("verify-result").textContent="已登记测试结果，可重新查询两端";
  const m=JSON.parse(record.mapping), table=document.createElement("table");table.className="mapping-table";
  const body=document.createElement("tbody");
  for(const [label,value] of Object.entries(m)){const row=document.createElement("tr");td(row,label);td(row,String(value));body.append(row);}
  table.append(body);el("mapping").className="";el("mapping").replaceChildren(table);
}
async function load(){
 try{const r=await fetch("/api/delivery/purchases",{cache:"no-store"});if(!r.ok)throw Error("HTTP "+r.status);const records=await r.json();el("connection").textContent="在线";el("count").textContent=records.length;el("verified").textContent=records.filter(x=>x.status==="VERIFIED").length;el("records").replaceChildren();
 for(const x of records){const row=document.createElement("tr");const first=td(row,"");const button=document.createElement("button");button.className="record-link";button.textContent=x.instanceId;button.onclick=()=>{renderMapping(x);el("mapping").closest("details").open=true;el("mapping").scrollIntoView({block:"nearest"});};first.append(button);td(row,x.documentNo);td(row,x.status==="VERIFIED"?"建单回查成功":x.status);td(row,x.organization);td(row,x.updatedAt);el("records").append(row);}
 if(records.length)renderMapping(records[0]);
 else {const row=document.createElement("tr");const cell=td(row,"暂无真实联调任务");cell.colSpan=5;el("records").append(row);}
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
  td(row,x.instanceId||"未关联");td(row,x.syncedAt);container.append(row);
 }
 if(!rows.length){const row=document.createElement("tr");td(row,"没有符合条件的单据").colSpan=6;container.append(row);}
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

async function loadApprovals(){
 try{
  const r=await fetch("/api/delivery/catalog/approvals",{cache:"no-store"});if(!r.ok)throw Error("请求失败");
  const rows=await r.json();el("approval-records").replaceChildren();
  const labels={VERIFIED:"已建单",WAITING_APPROVAL:"等待审批",NEEDS_MAPPING:"待配置映射",FAILED:"失败"};
  for(const x of rows){const row=document.createElement("tr");const first=td(row,"");const detail=document.createElement("button");detail.className="record-link";detail.textContent=x.instance_id;detail.onclick=()=>openApproval({...x,approval_code:"D5E955E3-2E7A-4202-8963-C352F45AE7F5"});first.append(detail);td(row,approvalState(x.approval_status));
   td(row,x.document_no?"已关联":labels[x.status]||x.status);td(row,x.document_no);td(row,x.last_error);const action=td(row,"");if(!x.document_no&&(x.status==="NEEDS_MAPPING"||x.status==="FAILED")){const b=document.createElement("button");b.className="record-link";b.textContent="配置测试映射";b.onclick=()=>configureMapping(x.instance_id);action.append(b);}el("approval-records").append(row);}
  if(!rows.length){const row=document.createElement("tr");td(row,"暂无审批").colSpan=6;el("approval-records").append(row);}
 }catch{el("approval-result").textContent="无法读取审批记录";}
}
el("approval-refresh").onclick=async()=>{
 const b=el("approval-refresh"); b.disabled=true;el("approval-result").textContent="正在获取审批及处理已配置映射…";
 try{const r=await fetch("/api/delivery/catalog/approvals/refresh",{method:"POST"});if(!r.ok)throw Error("同步失败");const d=await r.json();
  el("approval-result").textContent="已检查 "+d.count+" 份审批";await loadApprovals();await load();await loadCatalog();}
 catch{el("approval-result").textContent="审批同步失败";}finally{b.disabled=false;}
};
loadApprovals();setInterval(loadApprovals,60000);

async function configureMapping(id){
 const panel=el("approval-mapping");panel.replaceChildren();el("approval-result").textContent="正在加载可用测试编码…";
 try{
  const r=await fetch("/api/delivery/catalog/approvals/"+encodeURIComponent(id)+"/mapping");if(!r.ok)throw Error("查询失败");
  const d=await r.json(), title=document.createElement("strong");title.textContent="审批 "+id;panel.append(title);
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
 ASSET: ["固定资产", "查看领用、转移及处置审批"],
 INVENTORY: ["物料与库存", "查看金蝶物料目录及库存业务"],
 BUDGET: ["预算管理", "查看预算业务审批"]
};
const templateNames = {
 "D5E955E3-2E7A-4202-8963-C352F45AE7F5": "采购申请",
 "FAE9A4CA-15C3-4F93-8A7B-237BDFECE694": "综合费用报销",
 "A03BA632-F22F-4788-A211-C75BCF8133CB": "会议 / 培训报销",
 "908D8523-32F6-46CC-B43F-186E7733FFE6": "差旅报销",
 "FE4B99C5-D682-4197-B689-3B3089E81F91": "支付申请",
 "D4746BE8-AB88-48E2-8F8D-220E9748510F": "新版采购申请",
 "E111E742-A4C4-43AB-907D-75857CE6A925": "固定资产申请"
};
const approvalState = code => ({APPROVED:"已通过",PENDING:"审批中",REJECTED:"已驳回",CANCELED:"已撤销",DELETED:"已删除"}[code] || code || "未知");
let activeModule = "PROCUREMENT", commonApprovals = [];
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
 el("common-title").textContent = module === "PROCUREMENT" ? "新版采购审批" : "审批记录";
 el("common-result").textContent = "";
 renderCommonApprovals();
 renderDemo();
}
document.querySelectorAll("[data-module]").forEach(button => button.onclick = () => switchModule(button.dataset.module));
function renderCommonApprovals() {
 const rows = commonApprovals.filter(x => x.business_type === activeModule && templateNames[x.approval_code]);
 const body = el("common-records"); body.replaceChildren();
 for (const x of rows) {
  const row = document.createElement("tr"), cell = td(row, ""), button = document.createElement("button");
  button.className = "record-link"; button.textContent = templateNames[x.approval_code];
  button.onclick = () => openApproval(x);
  cell.append(button);
  td(row, "真实飞书");
  td(row, approvalState(x.approval_status));
  const sync = td(row, "未处理");
  const finance = ["EXPENSE", "PAYMENT"].includes(activeModule);
  const approved = x.approval_status === "APPROVED";
  if (finance && (approved || x.finance_state)) {
   const local = financeChecks.get(x.instance_id);
   const status = local?.pending || !x.finance_state || (activeModule === "PAYMENT" && local) ? local :
    {state:x.finance_state, documentNo:x.finance_document_no, invoiceStatus:x.finance_invoice_status};
   const label = document.createElement("span");
   const documentNo = status?.documentNo;
   label.textContent = status?.pending ? "正在处理…" : financeCheckLabels[status?.state] || "未处理";
   if (activeModule === "PAYMENT" && status?.state === "NO_DOCUMENT") label.textContent = "金蝶未查到对应单据";
   if (documentNo && status.state === "PUSHED_CREATED") label.textContent += " · 单号 " + documentNo;
   if (documentNo && status.state === "PUSHED_ALREADY") label.textContent += " " + documentNo;
   if (status?.invoiceStatus === "INVOICE_SKIPPED") label.textContent += " · 无发票号，已跳过查重";
   if (status?.state === "PUSH_FAILED" && status.errorType) {
    const detail = document.createElement("small");
    detail.style.color = "var(--muted)";
    detail.textContent = "・失败：" + status.errorType;
    label.append(detail);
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
  td(row, "暂无真实审批记录").colSpan = 5; body.append(row);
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
const simulatedApprovals = {
 PROCUREMENT: ["purchase-second", "新版采购申请"],
 EXPENSE: ["expense-travel", "差旅报销"],
 PAYMENT: ["payment", "支付申请"]
};
function renderDemo() {
 const sample = simulatedApprovals[activeModule];
 el("demo-panel").hidden = !sample;
 el("demo-records").replaceChildren();
 if (!sample) return;
 const button = document.createElement("button");
 button.className = "secondary";
 button.textContent = sample[1] + " · 查看模拟明细";
 button.onclick = () => openDemo(sample);
 el("demo-records").append(button);
}
function demoFields(form) {
 return form.map(field => {
  if (field.type === "fieldList") return {name:field.name, rows:field.value.map(demoFields)};
  return {name:field.name, value:Array.isArray(field.value) ? field.value.join("、") : String(field.value ?? "—")};
 });
}
async function openDemo(sample) {
 const request = ++detailRequest;
 el("dialog-title").textContent = sample[1] + "（模拟）";
 el("dialog-status").textContent = "模拟演示数据";
 el("dialog-fields").textContent = "正在读取模拟表单…";
 el("approval-dialog").showModal();
 try {
  const response = await fetch("/simulated-approval-samples/" + sample[0] + ".json");
  if (!response.ok) throw Error();
  const fixture = await response.json();
  if (request !== detailRequest) return;
  el("dialog-fields").replaceChildren();
  detailFields(demoFields(fixture.details.form), el("dialog-fields"));
 } catch {
  if (request === detailRequest) el("dialog-fields").textContent = "模拟样例读取失败";
 }
}
let detailRequest = 0;
async function openApproval(record) {
 const request = ++detailRequest;
 el("dialog-title").textContent = templateNames[record.approval_code];
 el("dialog-status").textContent = approvalState(record.approval_status) + " · 真实飞书";
 el("dialog-fields").textContent = "正在读取审批明细…";
 el("approval-dialog").showModal();
 try {
  const response = await fetch("/api/delivery/common/approvals/" + encodeURIComponent(record.instance_id), {cache:"no-store"});
  if (!response.ok) throw Error();
  const detail = await response.json();
  if (request !== detailRequest) return;
  el("dialog-fields").replaceChildren();
  detailFields(detail.fields, el("dialog-fields"));
 } catch {
  if (request === detailRequest) el("dialog-fields").textContent = "暂时无法读取明细，请稍后重试。";
 }
}
el("close-dialog").onclick = () => { ++detailRequest; el("approval-dialog").close(); };
async function commonLoad() {
 try {
  const [m,a] = await Promise.all([fetch("/api/delivery/common/materials"),fetch("/api/delivery/common/approvals")]);
  if (!m.ok || !a.ok) throw Error("查询失败");
  const materials = await m.json(); commonApprovals = await a.json();
  el("material-records").replaceChildren();
  for(const x of materials){const row=document.createElement("tr");td(row,x.organization_code);td(row,x.material_code);td(row,x.material_name);td(row,x.unit_code);td(row,x.active?"有效":"停用");el("material-records").append(row);}
  renderCommonApprovals();
  el("material-result").textContent = "已读取 " + materials.length + " 条真实物料";
 } catch {
  el("material-result").textContent = "公共资料读取失败";
  el("common-result").textContent = "审批记录读取失败";
 }
}
el("material-refresh").onclick=async()=>{el("material-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/materials/refresh",{method:"POST"});if(!r.ok)throw Error();await commonLoad();}catch{el("material-result").textContent="物料同步失败";}finally{el("material-refresh").disabled=false;}};
el("common-refresh").onclick=async()=>{el("common-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/approvals/refresh",{method:"POST"});if(!r.ok)throw Error();const results=await r.json();const selected=results.filter(x=>x.business===activeModule);el("common-result").textContent=selected.length?selected.map(x=>(templateNames[x.template]||modules[activeModule][0])+"："+(x.success?x.count+" 条":"同步失败")).join("；"):"当前模块暂无真实审批模板";await commonLoad();}catch{el("common-result").textContent="审批同步失败";}finally{el("common-refresh").disabled=false;}};
el("reload").onclick = () => { load(); loadCatalog(); loadApprovals(); commonLoad(); };
switchModule("PROCUREMENT");
commonLoad();setInterval(commonLoad,60000);
