"use strict";
const $ = id => document.getElementById(id);
const scenarios = [
  {id:"expense", label:"B · 差旅报销", owner:"B · 财务", type:"EXPENSE", note:"提交报销记录，检查金额、费用类型及模拟金蝶单据。", fields:{amount:1200,currency:"CNY",expenseType:"TRAVEL",details:[{transportAmount:800,lodgingAmount:400}]}},
  {id:"payment", label:"B · 支付申请", owner:"B · 财务", type:"PAYMENT", note:"验证支付申请、收款方及明细。invoiceNumbers 可加入测试发票号码。", fields:{amount:800,currency:"CNY",supplierCode:"SUP001",invoiceNumbers:[],details:[{expenseItem:"DEMO_SERVICE",paymentReason:"演示付款",amount:800}]}},
  {id:"invoice", label:"B · 发票查重", owner:"B · 财务", type:"INVOICE", note:"查询模拟票号是否已被其他审批登记。可先在支付申请使用同一票号，再用新编号检查。",fields:{invoiceNumbers:["01234567890123456789"]}},
  {id:"procurement", label:"C · 采购申请", owner:"C · 采购与库存", type:"PROCUREMENT", note:"验证两行采购、单价计算和重复推送。MAT001、MAT002 为模拟物料。", fields:{expectedDeliveryDate:"2026-12-20",items:[{materialCode:"MAT001",quantity:3},{materialCode:"MAT002",quantity:2}]}},
  {id:"inventory-in", label:"C · 入库", owner:"C · 采购与库存", type:"INVENTORY", note:"模拟入库增加可用库存。",fields:{organizationCode:"TEST_ORG",warehouseCode:"MAIN",direction:"IN",items:[{materialCode:"MAT001",quantity:3}]}},
  {id:"inventory-out", label:"C · 出库", owner:"C · 采购与库存", type:"INVENTORY", note:"模拟出库扣减可用库存，库存不足整单回滚。",fields:{organizationCode:"TEST_ORG",warehouseCode:"MAIN",direction:"OUT",items:[{materialCode:"MAT001",quantity:3}]}},
  {id:"asset", label:"D · 固定资产领用", owner:"D · 资产与预算", type:"ASSET", note:"检查资产领用、明细映射及模拟固定资产单据。",fields:{actionType:"REQUISITION",assetName:"Laptop",quantity:1,organizationCode:"ORG001"}},
  {id:"asset-change", label:"D · 固定资产转移", owner:"D · 资产与预算", type:"ASSET", note:"检查转入部门、新责任人和存放地点等条件字段。",fields:{actionType:"CHANGE",assetCode:"ASSET001",changeReason:"部门调整",transferInDepartment:"DEPT002",newResponsiblePerson:"USER002",storageLocation:"仓库A"}},
  {id:"asset-disposal", label:"D · 固定资产处置", owner:"D · 资产与预算", type:"ASSET", note:"校验处置字段并生成模拟单据。",fields:{actionType:"DISPOSAL",assetCode:"ASSET001",storageLocation:"仓库A"}},
  {id:"budget-pass", label:"D · 预算校验（通过）", owner:"D · 资产与预算", type:"BUDGET", note:"PRJ001 模拟可用预算 8000 元。预算校验属于提交前查询。",fields:{projectCode:"PRJ001",requestedAmount:5000,currency:"CNY"}},
  {id:"budget-fail", label:"D · 预算校验（不足）", owner:"D · 资产与预算", type:"BUDGET", note:"PRJ002 模拟可用预算 1000 元，验证余额不足时的校验结果。",fields:{projectCode:"PRJ002",requestedAmount:1500,currency:"CNY"}}
];
const statusLabels = {APPROVED:"审批通过",REJECTED:"已拒绝",CANCELED:"已撤销",SAVED:"同步成功",UNKNOWN:"结果未知",REVIEW_REQUIRED:"待核实",AWAITING_MODULE:"等待模块",SKIPPED:"已跳过",FAILED:"失败",PROCESSING:"处理中",PENDING:"待处理",SUCCESS:"成功",FOUND:"已找到",NOT_FOUND:"未找到",ALLOWED:"校验通过",BLOCKED:"校验不通过",AVAILABLE:"票号可用"};
const businessLabels = {EXPENSE:"费用报销",PAYMENT:"支付申请",PROCUREMENT:"采购申请",INVENTORY:"出入库",ASSET:"固定资产",BUDGET:"预算"};
const operationLabels = {FETCH_APPROVAL:"获取审批详情",FIND_DOCUMENT:"查找金蝶单据",MAP_DOCUMENT:"映射业务字段",SAVE_DOCUMENT:"保存金蝶单据",APPROVAL_SYNC:"审批同步结果"};
let lastRequest = null;
let taskList = [];
let busy = false;

function statusText(value){ return statusLabels[value] || value || "—"; }
function tone(value){
  if (["SAVED","SUCCESS","FOUND","ALLOWED","AVAILABLE"].includes(value)) return "success";
  if (["UNKNOWN","REVIEW_REQUIRED","AWAITING_MODULE","BLOCKED"].includes(value)) return "warning";
  if (value === "FAILED") return "error";
  if (["PROCESSING","PENDING"].includes(value)) return "info";
  return "neutral";
}
function setBadge(node,value){node.className="badge "+tone(value);node.textContent=statusText(value);}
function json(value){return JSON.stringify(value,null,2);}
function currentScenario(){return scenarios.find(s=>s.id===$("scenario").value);}
function makeId(){return "WEB-"+Date.now()+"-"+Math.random().toString(36).slice(2,7).toUpperCase();}
function sampleFields(){ $("payload").value=json(currentScenario().fields); }
function loadScenario(){
  const scene=currentScenario();
  $("owner").textContent=scene.owner;
  $("scenario-note").textContent=scene.note;
  $("instance").value=makeId();
  $("approval-status").value="APPROVED";
  const precheck=["INVOICE","BUDGET"].includes(scene.type);
  $("approval-fields").hidden=scene.type==="INVOICE";
  $("approval-status").disabled=precheck;
  $("lost-option").hidden=precheck;
  $("lost").checked=false;
  $("submit").textContent=precheck?"运行校验":"运行同步测试";
  lastRequest=null;
  $("replay").disabled=true;
  sampleFields();
}
async function request(path, options){
  const response=await fetch(path,{cache:"no-store",...options});
  let body;
  try{body=await response.json();}catch{body={message:"服务器返回非 JSON 响应"};}
  if(!response.ok){const error=new Error(body.message||("HTTP "+response.status));error.body=body;error.status=response.status;throw error;}
  return body;
}
function buildRequest(){
  const scene=currentScenario();
  const fields=JSON.parse($("payload").value);
  if(!fields||typeof fields!=="object"||Array.isArray(fields))throw new Error("业务字段必须为 JSON 对象。");
  const input={instanceId:$("instance").value.trim(),businessType:scene.type,status:$("approval-status").value,applicantId:$("applicant").value.trim(),fields};
  if(!input.instanceId||!input.applicantId)throw new Error("请输入审批实例编号和申请人。");
  if(scene.type==="INVOICE")return {path:"/mock/finance/invoices/check",body:{instanceId:input.instanceId,invoiceNumbers:fields.invoiceNumbers},id:input.instanceId,kind:"invoice"};
  if(scene.type==="BUDGET")return {path:"/mock/dashboard/budget/check",body:input,id:input.instanceId,kind:"budget"};
  return {path:"/mock/sync/events?simulateLostResponse="+$("lost").checked,body:input,id:input.instanceId,kind:"approval"};
}
function resetOutput(){
  $("result-summary").hidden=true;
  $("response").textContent="暂无响应";
  $("document").textContent="暂无关联单据";
  $("logs").replaceChildren();
  const p=document.createElement("p");p.className="empty";p.textContent="暂无任务日志";$("logs").append(p);
}
function showResult(value,message){
  const status=value.syncStatus || (value.allowed!==undefined?(value.allowed?"ALLOWED":"BLOCKED"):value.available?"AVAILABLE":"SUCCESS");
  setBadge($("result-badge"),status);
  $("result-message").textContent=message || value.message || statusText(status);
  $("response").textContent=json(value);
  $("result-summary").hidden=false;
  $("result-status").textContent=statusText(status);
  $("result-doc").textContent=value.documentNo||"—";
}
function selectTab(id){
  document.querySelectorAll(".tab").forEach(tab=>{const selected=tab.dataset.target===id;tab.classList.toggle("active",selected);tab.setAttribute("aria-selected",selected);});
  document.querySelectorAll(".tab-pane").forEach(p=>p.hidden=p.id!==id);
}
function renderLogs(logs){
  if(!logs.length)return;
  $("logs").replaceChildren();
  for(const log of logs){
    const item=document.createElement("div");item.className="log-entry";
    const text=document.createElement("div");
    const title=document.createElement("strong");title.textContent="第 "+log.attemptNo+" 次 · "+(operationLabels[log.operation]||log.operation);
    const meta=document.createElement("small");meta.textContent=(log.createdAt||"").replace("T"," ").slice(0,19)+"  ·  "+(log.durationMs??"—")+" ms"+(log.errorMessage?" · "+log.errorMessage:"");
    text.append(title,meta);
    const badge=document.createElement("span");setBadge(badge,log.outcome);
    item.append(text,badge);$("logs").append(item);
  }
}
async function loadDetails(id, updateResponse){
  try{
    const detail=await request("/mock/dashboard/tasks/"+encodeURIComponent(id));
    if(updateResponse){
      showResult({...detail.task,syncStatus:detail.task.status},"数据库记录 · "+id);
      if(detail.task.lastError)$("result-message").textContent+=" · "+detail.task.lastError;
    }
    renderLogs(detail.logs);
    if(detail.documents.length){
      const docNo=detail.documents[0].documentNo;
      try{$("document").textContent=json(await request("/mock/documents/"+encodeURIComponent(docNo)));}
      catch{$("document").textContent=json(detail.documents);}
      $("result-doc").textContent=detail.task.documentNo||docNo;
    }
  }catch(error){
    if(updateResponse){setBadge($("result-badge"),"FAILED");$("result-message").textContent="读取任务详情失败："+error.message;}
  }
}
async function execute(input){
  if(busy)return;
  busy=true;$("submit").disabled=true;$("replay").disabled=true;
  resetOutput();selectTab("response-pane");setBadge($("result-badge"),"PROCESSING");$("result-message").textContent="正在调用模拟服务…";
  lastRequest=input;
  try{
    const result=await request(input.path,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(input.body)});
    showResult(result);
    if(input.kind==="approval")await loadDetails(input.id,false);
  }catch(error){
    setBadge($("result-badge"),"FAILED");$("result-message").textContent=(error.status?"HTTP "+error.status+" · ":"")+error.message;
    $("response").textContent=json(error.body||{message:error.message});
    if(input.kind==="approval")await loadDetails(input.id,false);
  }finally{
    await refresh();
    busy=false;$("submit").disabled=false;$("replay").disabled=!lastRequest;
  }
}
function cell(row,text){
  const node=document.createElement("td");node.textContent=text??"—";node.title=node.textContent;row.append(node);return node;
}
function showTasks(){
  const filter=$("filter-status").value;
  const tasks=taskList.filter(task=>!filter||filter===task.status);
  $("task-list").replaceChildren();
  if(!tasks.length){const row=document.createElement("tr"),td=cell(row,"暂无符合条件的任务");td.colSpan=7;td.className="empty";$("task-list").append(row);return;}
  for(const task of tasks){
    const row=document.createElement("tr");
    const idCell=cell(row,"");const link=document.createElement("button");link.className="record-link";link.type="button";link.textContent=task.instanceId;link.title=task.instanceId;
    link.addEventListener("click",async()=>{resetOutput();selectTab("response-pane");await loadDetails(task.instanceId,true);$("result-badge").scrollIntoView({behavior:"smooth",block:"center"});});
    idCell.append(link);
    cell(row,businessLabels[task.businessType]||task.businessType);
    cell(row,statusText(task.approvalStatus));
    const statusCell=cell(row,""),badge=document.createElement("span");setBadge(badge,task.status);statusCell.append(badge);
    cell(row,task.retryCount);cell(row,task.documentNo||"—");
    cell(row,(task.updatedAt||"").replace("T"," ").slice(0,19));
    $("task-list").append(row);
  }
}
async function refresh(){
  $("refresh").disabled=true;
  try{
    const overview=await request("/mock/dashboard/tasks");
    const counts=Object.fromEntries(overview.counts.map(x=>[x.status,x.count]));
    $("total").textContent=Object.values(counts).reduce((a,b)=>a+b,0);
    $("saved").textContent=counts.SAVED||0;
    $("pending").textContent=(counts.PENDING||0)+(counts.PROCESSING||0)+(counts.AWAITING_MODULE||0);
    $("attention").textContent=(counts.UNKNOWN||0)+(counts.REVIEW_REQUIRED||0)+(counts.FAILED||0);
    taskList=overview.tasks;showTasks();
    $("connection").textContent="● 服务在线";
  }catch(error){
    $("connection").textContent="连接异常";
    if(!taskList.length){const row=document.createElement("tr"),td=cell(row,"读取失败："+error.message);td.colSpan=7;td.className="empty";$("task-list").replaceChildren(row);}
  }finally{$("refresh").disabled=false;}
}
for(const scene of scenarios){const option=document.createElement("option");option.value=scene.id;option.textContent=scene.label;$("scenario").append(option);}
$("scenario").addEventListener("change",loadScenario);
$("new-id").addEventListener("click",()=>{$("instance").value=makeId();});
$("reset-fields").addEventListener("click",sampleFields);
$("filter-status").addEventListener("change",showTasks);
$("refresh").addEventListener("click",refresh);
$("replay").addEventListener("click",()=>{if(lastRequest)execute(lastRequest);});
document.querySelectorAll(".tab").forEach(tab=>tab.addEventListener("click",()=>selectTab(tab.dataset.target)));
$("test-form").addEventListener("submit",event=>{event.preventDefault();try{execute(buildRequest());}catch(error){resetOutput();selectTab("response-pane");setBadge($("result-badge"),"FAILED");$("result-message").textContent=error.message;}});
loadScenario();refresh();
$("mock-assets").onclick=async()=>{
 try{const data=await request("/mock/dashboard/assets/query",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({requesterDepartmentCode:$("mock-department").value,keyword:""})});$("mock-assets-result").textContent=JSON.stringify(data,null,2);}
 catch(e){$("mock-assets-result").textContent=e.message;}
};
$("mock-budget-sync").onclick=async()=>{
 try{const data=await request("/mock/dashboard/budget/sync",{method:"POST"});$("mock-assets-result").textContent=JSON.stringify(data,null,2);}
 catch(e){$("mock-assets-result").textContent=e.message;}
};
