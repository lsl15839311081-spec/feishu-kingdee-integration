"use strict";
const el=id=>document.getElementById(id);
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
const billStatus = code => ({A:"暂存",B:"已提交",C:"已审核",D:"重新审核",Z:"暂存"}[code] ?? code ?? "—");
const purchaseSyncStatus = code => ({
 VERIFIED:"建单回查成功", REVIEW_REQUIRED:"需人工核对", WAITING_APPROVAL:"等待审批",
 NEEDS_MAPPING:"待配置映射", FAILED:"失败", PENDING:"待处理", RUNNING:"处理中"
}[code] || code || "—");
// Feishu uses Unix milliseconds. Kingdee returns Chinese local wall time without an offset.
const chinaTime = new Intl.DateTimeFormat("sv-SE", {
 timeZone:"Asia/Shanghai", year:"numeric", month:"2-digit", day:"2-digit",
 hour:"2-digit", minute:"2-digit", second:"2-digit", hourCycle:"h23"
});
function creationTime(value) {
 const text = String(value ?? "").trim();
 const local = text.match(/^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}:\d{2})(?:\.\d+)?$/);
 if (local) return local[1]+" "+local[2];
 let date;
 if (/^[1-9]\d{12}$/.test(text)) date = new Date(Number(text));
 else if (/^[1-9]\d{9}$/.test(text)) date = new Date(Number(text)*1000);
 else if (/^\d{4}-\d{2}-\d{2}T.*(?:Z|[+-]\d{2}:?\d{2})$/.test(text)) date = new Date(text);
 return date && Number.isFinite(date.getTime()) ? chinaTime.format(date) : "—";
}
const purchasePageSize = 5;
const purchaseTemplate = "D5E955E3-2E7A-4202-8963-C352F45AE7F5";

function renderPurchasePages(nav, page, total, goTo) {
 nav.replaceChildren();
 nav.hidden = total < 2;
 if (nav.hidden) return;
 function add(label, number, arrow) {
  const button = document.createElement("button");
  button.type = "button";
  button.textContent = label;
  button.setAttribute("aria-label", arrow || "第 " + number + " 页");
  if (arrow) button.className = "page-arrow";
  if (number === page) button.setAttribute("aria-current", "page");
  button.disabled = number < 1 || number > total;
  button.onclick = () => goTo(number);
  nav.append(button);
 }
 add("‹", page - 1, "上一页");
 const start = total <= 7 ? 1 : Math.max(2, Math.min(page - 1, total - 3));
 const end = total <= 7 ? total : start + 2;
 if (start > 1) add("1", 1);
 if (start > 2) nav.append(Object.assign(document.createElement("span"), {textContent:"…"}));
 for (let i = start; i <= end; i++) add(String(i), i);
 if (end < total - 1) nav.append(Object.assign(document.createElement("span"), {textContent:"…"}));
 if (end < total) add(String(total), total);
 add("›", page + 1, "下一页");
}

function purchaseList(key, bodyId, drawRow) {
 const body = el(bodyId), search = el(key+"-search"), nav = el(key+"-pages"), count = el(key+"-count");
 const filter = el(key+"-filter");
 let page = 1, items = [];
 function render() {
  const query = search.value.trim().toLowerCase();
  const rows = items.filter(x => (!query || x.searchText.includes(query)) &&
   (!filter?.value || (filter.value === "linked") === Boolean(x.instanceId)));
  const total = Math.ceil(rows.length / purchasePageSize);
  page = Math.min(page, total || 1);
  const start = (page - 1) * purchasePageSize;
  count.textContent = rows.length ? (start+1) + "–" + Math.min(start+purchasePageSize, rows.length) + " 条，共 " + rows.length + " 条" : "共 0 条";
  body.replaceChildren();
  for (const x of rows.slice(start, start + purchasePageSize)) drawRow(body.insertRow(), x);
  if (!rows.length) {
   const empty = td(body.insertRow(), query || filter?.value ? "没有符合条件的单据" : "暂无单据");
   empty.colSpan = body.closest("table").tHead.rows[0].cells.length;
   empty.className = "empty";
  }
  renderPurchasePages(nav, page, total, number => {
   page = number;
   render();
   nav.querySelector('[aria-current="page"]').focus({preventScroll:true});
  });
 }
 function reset() {
  page = 1;
  render();
 }
 search.oninput = reset;
 if (filter) filter.onchange = reset;
 return records => {
  items = records || [];
  render();
  if (!records) {
   count.textContent = "";
   body.rows[0].cells[0].textContent = "读取失败，请刷新记录重试";
  }
 };
}

function purchaseLink(cell, text, onClick) {
 const button = document.createElement("button");
 button.type = "button";
 button.className = "record-link";
 button.textContent = text;
 button.onclick = onClick;
 cell.append(button);
}
function approvalNumber(row, x) {
 const cell = td(row, "");
 if (!x.instanceId) { cell.textContent = "未关联"; return; }
 purchaseLink(cell, x.serialNo || "未取得编号", () => openApproval({
  instance_id:x.instanceId, serial_no:x.serialNo, approval_status:x.approval_status, approval_code:purchaseTemplate
 }));
}
function documentNumber(row, x) {
 const cell = td(row, x.documentNo ? "" : "—");
 if (x.documentNo) purchaseLink(cell, x.documentNo, () => openPurchaseDocument(x));
 return cell;
}
function purchaseIdentity(row, x) {
 td(row, x.applicantName);
 td(row, x.departmentName);
}
// Kingdee sends both plain names and multilingual objects in purchase lines.
function purchaseLine(line) {
 const name = value => typeof value === "string" ? value : value?.zh_CN || value?.zh_TW || value?.GLang || "";
 return {
  ...line,
  material_name: name(line.material_name) || line.material_number,
  unit_name: name(line.unit_name) || line.unit_number,
  entryreqorg_name: name(line.entryreqorg_name) || line.entryreqorg_number
 };
}
function openPurchaseDocument(x) {
 const doc = x.snapshot;
 const fields = [
  {name:"飞书审批编号",value:x.instanceId ? x.serialNo || "未取得编号" : "未关联"},
  {name:"申请人",value:x.applicantName}, {name:"所属部门",value:x.departmentName},
  {name:"组织编码",value:doc?.organization || x.organization}
 ];
 if (doc) {
  fields.push({name:"业务日期",value:doc.date}, {name:"总金额",value:doc.amount},
   {name:"金蝶建单时间",value:creationTime(doc.createdAt)});
  const lines = doc.lines || [];
  fields.push(lines.length ? {name:"物料明细",rows:lines.map(line => [
   {name:"物料名称",value:line.material_name}, {name:"物料编码",value:line.material_number},
   {name:"申请数量",value:line.applyqty}, {name:"采购单位",value:line.unit_name},
   {name:"需求组织",value:line.entryreqorg_name}, {name:"需求日期",value:line.reqdate},
   {name:"含税单价",value:line.priceandtax}, {name:"价税合计",value:line.amountandtax}
  ])} : {name:"物料明细",value:"暂无物料明细"});
 } else {
  fields.push({name:"物料明细",value:"金蝶目录中暂未查到这张申请单，请同步金蝶目录后重试。"});
 }
 showRecordDialog("金蝶采购申请单", (doc ? billStatus(doc.status) : "待同步") + " · 单号 " + x.documentNo);
 detailFields(fields, el("dialog-fields"));
}
function drawLinkedPurchase(row, x) {
 approvalNumber(row, x);
 purchaseIdentity(row, x);
 documentNumber(row, x);
 td(row, purchaseSyncStatus(x.status));
 td(row, x.organization);
 td(row, creationTime(x.snapshot?.createdAt));
}
function drawCatalogPurchase(row, x) {
 documentNumber(row, x);
 td(row, billStatus(x.status));
 td(row, x.date);
 const lines = x.lines || [];
 const summary = lines.map(y => (y.material_name || "未填物料")+" × "+(y.applyqty ?? "—")).join("；");
 td(row, summary || "无明细").title = summary;
 approvalNumber(row, x);
 purchaseIdentity(row, x);
 td(row, creationTime(x.createdAt));
}
function drawPurchaseApproval(row, x) {
 approvalNumber(row, x);
 purchaseIdentity(row, x);
 td(row, approvalState(x.approval_status));
 td(row, x.documentNo ? "已关联" : purchaseSyncStatus(x.status));
 const docCell = documentNumber(row, x);
 for (const [label, number, state] of [
  ["采购订单", x.purchase_order_no], ["采购入库", x.purchase_receipt_no, x.purchase_receipt_status],
  ["领料出库", x.outbound_no]
 ]) {
  if (!number) continue;
  docCell.append(document.createElement("br"));
  purchaseLink(docCell, label + " " + number + (state ? "（"+(state === "B" ? "待审核" : billStatus(state))+"）" : ""), () => {
   showRecordDialog("金蝶" + label + "单", "单号 " + number);
   detailFields([
    {name:"飞书审批编号", value:x.serialNo}, {name:"金蝶采购申请单号", value:x.documentNo},
    {name:"申请人", value:x.applicantName}, {name:"所属部门", value:x.departmentName},
    ...(state ? [{name:"单据状态",value:billStatus(state)}] : [])
   ], el("dialog-fields"));
  });
 }
 td(row, creationTime(x.startTime));
 td(row, [x.last_error, x.outbound_error, x.inbound_error].filter(Boolean).join("；") || "—").className = "purchase-note";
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
      await loadPurchaseLists();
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
       await loadPurchaseLists();
      }catch{el("approval-result").textContent="采购入库流程请求失败";}
      finally{b.disabled=false;}
     };
     action.append(b);
    }
}

const showLinked = purchaseList("linked", "records", drawLinkedPurchase);
const showApprovals = purchaseList("approval", "approval-records", drawPurchaseApproval);
const showCatalog = purchaseList("catalog", "catalog-records", drawCatalogPurchase);
let purchaseRequest = 0;
async function loadPurchaseLists() {
 const request = ++purchaseRequest;
 async function read(path) {
  try {
   const response = await fetch("/api/delivery/" + path, {cache:"no-store"});
   if (!response.ok) return null;
   const data = await response.json();
   return Array.isArray(data) ? data : null;
  } catch { return null; }
 }
 const [linked, approvals, catalog, identities] = await Promise.all([
  read("purchases?summary=true"), read("catalog/approvals"), read("catalog"), approvalIdentities()
 ]);
 if (request !== purchaseRequest) return;
 const byId = new Map(), byNumber = new Map();
 for (const doc of catalog || []) {
  doc.lines = Array.isArray(doc.lines) ? doc.lines.map(purchaseLine) : [];
  byId.set(doc.documentId, doc);
  // A number alone must identify exactly one document before we use its details.
  byNumber.set(doc.documentNo, byNumber.has(doc.documentNo) ? null : doc);
 }
 function prepare(record) {
  const instanceId = record.instanceId || record.instance_id;
  const identity = identities[instanceId];
  const applicantName = identity?.applicantName || (instanceId ? "待核实" : "—");
  const departmentName = identity?.departmentName || (instanceId ? "待核实" : "—");
  const serialNo = record.serialNo || record.serial_no || identity?.serialNo;
  const documentNo = record.documentNo || record.document_no;
  const match = record.documentId ? byId.get(record.documentId) : byNumber.get(documentNo);
  const snapshot = match && match.documentNo === documentNo && (!instanceId || !match.instanceId || match.instanceId === instanceId) ? match : null;
  const searchText = [
   serialNo, documentNo, applicantName, departmentName, record.organization, snapshot?.organization,
   record.purchase_order_no, record.purchase_receipt_no, record.outbound_no,
   ...(snapshot?.lines || []).flatMap(line => [line.material_name, line.material_number, line.unit_name, line.entryreqorg_name])
  ].filter(Boolean).join(" ").toLowerCase();
  return {...record, instanceId, serialNo, documentNo, applicantName, departmentName, snapshot, searchText, startTime:identity?.startTime};
 }
 el("connection").textContent = linked && approvals && catalog ? "在线" : "异常";
 el("count").textContent = linked?.length ?? "—";
 el("verified").textContent = linked?.filter(x => x.status === "VERIFIED").length ?? "—";
 showLinked(linked?.map(prepare));
 showApprovals(approvals?.map(prepare));
 showCatalog(catalog?.map(prepare));
}
el("catalog-refresh").onclick = async () => {
 const button = el("catalog-refresh"), status = el("catalog-status");
 button.disabled = true;
 status.textContent = "正在同步金蝶…";
 try {
  const response = await fetch("/api/delivery/catalog/refresh", {method:"POST"});
  if (!response.ok) throw Error();
  const result = await response.json();
  status.textContent = "已同步 " + result.count + " 张申请单";
  await loadPurchaseLists();
 } catch { status.textContent = "金蝶同步失败，请稍后重试"; }
 finally { button.disabled = false; }
};
el("approval-refresh").onclick=async()=>{
 const b=el("approval-refresh"); b.disabled=true;el("approval-result").textContent="正在获取审批及处理已配置映射…";
 try{const r=await fetch("/api/delivery/catalog/approvals/refresh",{method:"POST"});if(!r.ok)throw Error("同步失败");const d=await r.json();
  el("approval-result").textContent="已检查 "+d.count+" 份审批";await loadPurchaseLists();}
 catch{el("approval-result").textContent="审批同步失败";}finally{b.disabled=false;}
};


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
 [purchaseTemplate]: "采购申请",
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
// Keep a separate page and query for every table, including the shared approval panel.
const listViews = new Map();
function registerList(id, title, hint, inputId) {
 const body = el(id), scroll = body.closest(".table-scroll");
 const panel = scroll.closest("section");
 panel.classList.add("purchase-list","business-list");
 let input = inputId && el(inputId), toolbar;
 if (!input) {
  toolbar = document.createElement("div");
  toolbar.className = "catalog-toolbar";
  const label = document.createElement("label");
  label.textContent = "单据搜索 ";
  input = document.createElement("input");
  input.type = "search";
  input.id = id + "-search";
  input.placeholder = hint;
  label.append(input);
  toolbar.append(label);
  scroll.before(toolbar);
 } else toolbar = input.closest(".catalog-toolbar");
 const count = document.createElement("span");
 count.setAttribute("role","status");
 toolbar.append(count);
 const nav = document.createElement("nav");
 nav.id = id + "-pages";
 nav.className = "purchase-pages";
 nav.setAttribute("aria-label",title+"分页");
 nav.hidden = true;
 scroll.after(nav);
 const states = new Map();
 let state, rows = [], placeholder;
 function render() {
  const query = state.query.trim().toLowerCase();
  const filtered = query ? rows.filter(row => Array.from(row.cells).some(cell => cell.textContent.toLowerCase().includes(query))) : rows;
  const total = Math.ceil(filtered.length / purchasePageSize);
  state.page = Math.min(state.page,total || 1);
  const start = (state.page-1)*purchasePageSize;
  body.replaceChildren(...filtered.slice(start,start+purchasePageSize));
  count.textContent = filtered.length ? (start+1)+"–"+Math.min(start+purchasePageSize,filtered.length)+" 条，共 "+filtered.length+" 条" : "共 0 条";
  if (!filtered.length) {
   if (placeholder) body.append(placeholder);
   else {
    const empty = td(body.insertRow(),query?"没有符合条件的记录":"暂无记录");
    empty.colSpan = body.closest("table").tHead.rows[0].cells.length;
    empty.className = "empty";
   }
  }
  renderPurchasePages(nav,state.page,total,n=>{
   state.page=n;
   render();
   nav.querySelector("[aria-current]").focus({preventScroll:true});
  });
 }
 input.addEventListener("input",()=>{
  state.query=input.value;
  state.page=1;
  render();
 });
 function update() {
  const key = id==="common-records" ? activeModule : id;
  if (!states.has(key)) states.set(key,{query:"",page:1});
  state=states.get(key);
  input.value=state.query;
  rows=Array.from(body.rows);
  placeholder=rows.length===1 && rows[0].cells[0]?.colSpan>1 ? rows.pop() : null;
  render();
 }
 listViews.set(id,{update,render});
 update();
}
function finishList(body) {
 listViews.get(body.id).update();
}
function rowDialog(row, title, omitLast = 0) {
 const headers = row.closest("table").tHead.rows[0].cells;
 showRecordDialog(title,"");
 detailFields(Array.from(row.cells).slice(0,row.cells.length-omitLast).map((cell,i)=>({
  name:headers[i].textContent,value:cell.textContent || "—"
 })),el("dialog-fields"));
}
function linkRow(row,index,title) {
 const cell=row.cells[index], number=cell.textContent;
 if (!number || number==="—") return;
 cell.replaceChildren();
 purchaseLink(cell,number,()=>rowDialog(row,title));
}
registerList("common-records","审批记录","飞书编号、金蝶单号、申请人、部门或类型");
registerList("material-records","物料目录","物料编码、名称、规格或组织");
registerList("d-asset-cards-body","固定资产卡片","","d-asset-cards-keyword");
registerList("d-asset-visible-body","可见资产","","d-asset-visible-keyword");
registerList("d-budget-balances","预算余额","部门、年度、期间、费用项目或项目编码");
registerList("c-inventory-records","出入库任务","审批编号、申请人、部门或处理阶段");
registerList("c-inventory-catalog-records","出入库单据","金蝶单号、飞书编号、物料、仓库或申请人");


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
const approvalHeader = el("common-records").closest("table").tHead.rows[0];
const approvalColumns = Array.from(approvalHeader.cells, cell => cell.textContent);
const defaultApprovalHint = el("common-records-search").placeholder;
function renderCommonApprovals() {
 const rows = commonApprovals.filter(x => x.business_type === activeModule && activeModule !== "PROCUREMENT");
 const body = el("common-records"); body.replaceChildren();
 const payment = activeModule === "PAYMENT";
 const columns = [...approvalColumns];
 if (payment) columns.splice(columns.indexOf("申请类型"), 1, "费用项目", "付款控制");
 approvalHeader.replaceChildren(...columns.map(textContent => Object.assign(document.createElement("th"), {textContent})));
 el("common-records-search").placeholder = payment ? "飞书编号、金蝶单号、费用项目或付款控制" : defaultApprovalHint;
 for (const x of rows) {
  const row = document.createElement("tr"), cell = td(row, ""), button = document.createElement("button");
  button.className = "record-link"; button.textContent = x.serial_no || "未取得编号";
  button.onclick = () => openApproval(x);
  cell.append(button);
  td(row, templateNames[x.approval_code] || modules[activeModule][0]);
  if (payment) {
   td(row, x.expense_items || "—").className = "payment-value";
   td(row, x.payment_control || "—").className = "payment-value";
  } else {
   td(row, x.application_type || "—");
  }
  appendApprovalIdentity(row,x.instance_id);
  td(row, approvalState(x.approval_status));
  const sync = td(row, ({AWAITING_ERP:"待金蝶接口",NEEDS_MAPPING:"待字段映射",WAITING_APPROVAL:"等待审批",FAILED:"验证异常",VERIFIED:"已核对"})[x.sync_status] || "待处理");
  sync.className = "sync-info";
  const finance = ["EXPENSE", "PAYMENT"].includes(activeModule);
  const approved = x.approval_status === "APPROVED";
  if (finance && (approved || x.finance_state)) {
   const local = financeChecks.get(x.instance_id);
   const status = local?.pending || !x.finance_state || (activeModule === "PAYMENT" && local) ? local :
    {state:x.finance_state, documentNo:x.finance_document_no, invoiceStatus:x.finance_invoice_status, errorType:x.finance_error_type};
   const label = document.createElement("span");
   const documentNo = status?.documentNo || x.finance_document_no;
   label.textContent = status?.pending ? "正在处理…" : financeCheckLabels[status?.state] || "未处理";
   if (activeModule === "PAYMENT" && status?.state === "NO_DOCUMENT") label.textContent = "金蝶未查到对应单据";
   if (status?.invoiceStatus === "INVOICE_SKIPPED") label.textContent += " · 无发票号，已跳过查重";
   if (status?.state === "PUSH_FAILED" && status?.errorType) {
    label.title = status.errorType;
    const detail = String(status.errorType);
    label.textContent += " · " + (detail.length > 40 ? detail.slice(0, 40) + "…" : detail);
   }
   sync.replaceChildren(label);
   if (documentNo) {
    sync.append(" ");
    const title=modules[activeModule][0]+" · 金蝶单据";
    purchaseLink(sync,documentNo,()=>{
     showRecordDialog(title,"单号 "+documentNo);
     detailFields(columns.map((name,i)=>({name,value:row.cells[i]===sync?label.textContent:row.cells[i].textContent})),el("dialog-fields"));
    });
   }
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
  td(row, creationTime(x.startTime));
  body.append(row);
 }
  if (!rows.length) {
   const row = document.createElement("tr");
   td(row, "暂无真实审批记录").colSpan = columns.length; body.append(row);
 }
 finishList(body);
 if(rows.length) approvalIdentities().then(()=>listViews.get(body.id).render());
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
function detailFields(fields, container, businessType) {
 for (const field of fields) {
  if (businessType === "EXPENSE" && /^\s*说明\s*[1-4]\s*$/u.test(field.name)) continue;
  const item = document.createElement("div"); item.className = "detail-field";
  const label = document.createElement("strong"); label.textContent = field.name; item.append(label);
  if (field.rows) {
   field.rows.forEach((row, index) => {
    const card = document.createElement("div"); card.className = "detail-line";
    const heading = document.createElement("h3"); heading.textContent = "明细 " + (index + 1);
    card.append(heading); detailFields(row, card, businessType); item.append(card);
   });
  } else {
   const value = document.createElement("span"); value.textContent = field.value ?? "—"; item.append(value);
  }
  container.append(item);
 }
}
let detailRequest = 0;
function showRecordDialog(title, status) {
 const dialog = el("approval-dialog");
 el("dialog-title").textContent = title;
 el("dialog-status").textContent = status;
 el("dialog-fields").replaceChildren();
 dialog.showModal();
 dialog.scrollTop = 0;
 return ++detailRequest;
}
async function openApproval(record) {
 const request = showRecordDialog(templateNames[record.approval_code] || record.title || modules[activeModule][0],
  approvalState(record.approval_status) + (record.serial_no ? " · 编号 " + record.serial_no : ""));
 el("dialog-fields").textContent = "正在读取审批明细…";
 try {
  const response = await fetch("/api/delivery/common/approvals/" + encodeURIComponent(record.instance_id), {cache:"no-store"});
  if (!response.ok) throw Error();
  const detail = await response.json();
  if (request === detailRequest && detail.name) el("dialog-title").textContent = detail.name;
  if (request === detailRequest) el("dialog-status").textContent = approvalState(detail.status) + (record.serial_no ? " · 编号 " + record.serial_no : "");
  if (request !== detailRequest) return;
  el("dialog-fields").replaceChildren();
  const identity = await approvalIdentity(record.instance_id);
  if (request !== detailRequest) return;
  detailFields([{name:"申请人",value:identity.applicantName},{name:"所属部门",value:identity.departmentName},{name:"飞书发起时间",value:creationTime(identity.startTime)},...detail.fields], el("dialog-fields"), record.business_type);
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
el("close-dialog").onclick = () => el("approval-dialog").close();
el("approval-dialog").addEventListener("close", () => { if (!el("approval-dialog").open) ++detailRequest; });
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
  const [m,a,s,identities] = await Promise.all([fetch("/api/delivery/common/materials"),fetch("/api/delivery/common/approvals"),fetch("/api/delivery/common/module-status"),approvalIdentities()]);
  if (!m.ok || !a.ok || !s.ok) throw Error("查询失败");
  const materials = await m.json(); commonApprovals = (await a.json()).map(x=>({...x,startTime:identities[x.instance_id]?.startTime})); moduleStatuses = await s.json(); renderModuleStatus();
  el("material-records").replaceChildren();
  for(const x of materials){const row=document.createElement("tr");td(row,x.organization_code);td(row,x.material_code);td(row,x.material_name);td(row,x.specification??"—");td(row,x.unit_code);td(row,x.available_quantity??"—");td(row,({OK:"正常",NO_RECORD:"未查到",ERROR:"查询失败",DISABLED:"停用"})[x.query_state]||"未同步");td(row,x.queried_at??"—");td(row,x.active?"有效":"停用");el("material-records").append(row);linkRow(row,1,"物料详情");}
  finishList(el("material-records"));
  renderCommonApprovals();
  el("material-result").textContent = "";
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
function assetLabel(value) {
 if (typeof value==="string" && value.startsWith("{")) {
  try { value=JSON.parse(value); } catch { return value; }
 }
 return value && typeof value==="object" ? value.zh_CN || value.zh_TW || value.GLang || "—" : value || "—";
}
let dAssetCardsRequest=0;
async function loadDAssetCards(){
 const button=el("d-asset-cards-refresh"),status=el("d-asset-cards-status"),body=el("d-asset-cards-body"),result=el("d-asset-cards-result");
 if(!button||!body)return;
 const request=++dAssetCardsRequest;
 button.disabled=true;status.textContent="正在读取真实资产卡片…";result.textContent="";
 try{
  const response=await fetch("/api/delivery/d/assets/cards",{cache:"no-store"});
  const data=await response.json().catch(()=>({}));
  if(request!==dAssetCardsRequest)return;
  if(!response.ok)throw Error(data.message||("HTTP "+response.status));
  const cards=Array.isArray(data.cards)?data.cards:[];
  body.replaceChildren();
  for(const card of cards){
   const row=document.createElement("tr");
   td(row,card.billno||card.number||"—");
   td(row,card.number||"—");
   td(row,assetLabel(card.assetname));
   td(row,dFormatAmount(card.assetamount));
   td(row,assetLabel(card.org_name));
   td(row,billStatus(card.billstatus));
   body.append(row);linkRow(row,0,"固定资产卡片");
  }
  if(!cards.length){
   const row=document.createElement("tr");
   td(row,"金蝶测试组织暂无资产卡片").colSpan=6;body.append(row);
  }
  finishList(body);status.textContent=data.totalCount>cards.length?"仅加载前 "+cards.length+" 张卡片":"";
  result.textContent="";
 }catch(error){
  if(request!==dAssetCardsRequest)return;
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"资产卡片读取失败").colSpan=6;body.append(row);
  finishList(body);status.textContent="";result.textContent="";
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
  const response=await fetch("/api/delivery/d/assets/visible",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({requesterDepartmentCode:dept,keyword:null})});
  if(!response.ok)throw Error(await dError(response));
  const d=await response.json();
  if(request!==dAssetVisibleRequest)return;
  body.replaceChildren();
  for(const card of d.cards||[]){
   const row=document.createElement("tr");
   td(row,card.assetCode||"—");td(row,card.assetName||"—");td(row,card.model||"—");
   td(row,card.useDepartmentCode||"—");td(row,card.responsiblePersonId||"—");td(row,card.inStock?"是":"否");
   body.append(row);linkRow(row,0,"资产详情（演示）");
  }
  if(!(d.cards||[]).length){
   const row=document.createElement("tr");td(row,"没有可见资产").colSpan=6;body.append(row);
  }
  finishList(body);status.textContent="";
  result.textContent="";
 }catch(error){
  if(request!==dAssetVisibleRequest)return;
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"查询失败").colSpan=6;body.append(row);
  finishList(body);status.textContent="";result.textContent="";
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
   body.append(row);linkRow(row,4,"预算余额明细");
  }
  if(!(data.entries||[]).length){
   const row=document.createElement("tr");td(row,"暂无预算余额记录").colSpan=11;body.append(row);
  }
  mode.textContent=data.mock?"演示预算（未接入金蝶）":"数据源："+(data.mode||"已接入");
  mode.classList.toggle("real",!data.mock);
  finishList(body);result.textContent="";
 }catch(error){
  body.replaceChildren();const row=document.createElement("tr");td(row,error.message||"预算余额读取失败").colSpan=11;body.append(row);
  finishList(body);result.textContent="";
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
el("reload").onclick = () => { loadPurchaseLists(); commonLoad(); if(activeModule==="ASSET")loadDModule(); if(activeModule==="BUDGET")loadDModule(); };
switchModule("PROCUREMENT");
loadPurchaseLists();setInterval(loadPurchaseLists,60000);
commonLoad();setInterval(commonLoad,60000);
