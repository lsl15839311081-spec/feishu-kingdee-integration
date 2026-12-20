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
 for(const x of records){const row=document.createElement("tr");const first=td(row,"");const button=document.createElement("button");button.className="record-link";button.textContent=x.instanceId;button.onclick=()=>renderMapping(x);first.append(button);td(row,x.documentNo);td(row,x.status==="VERIFIED"?"建单回查成功":x.status);td(row,x.organization);td(row,x.updatedAt);el("records").append(row);}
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
  for(const x of rows){const row=document.createElement("tr");td(row,x.instance_id);td(row,x.approval_status);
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
async function commonLoad(){
 try{
  const [m,a]=await Promise.all([fetch("/api/delivery/common/materials"),fetch("/api/delivery/common/approvals")]);
  if(!m.ok||!a.ok)throw Error("查询失败");
  const materials=await m.json(),approvals=await a.json();
  el("material-records").replaceChildren();el("common-records").replaceChildren();
  for(const x of materials){const row=document.createElement("tr");td(row,x.organization_code);td(row,x.material_code);td(row,x.material_name);td(row,x.unit_code);td(row,x.active?"有效":"停用");el("material-records").append(row);}
  for(const x of approvals){const row=document.createElement("tr");td(row,x.instance_id);td(row,({ASSET:"固定资产",EXPENSE:"报销",PAYMENT:"支付",INVENTORY:"出入库",BUDGET:"预算"})[x.business_type]||x.business_type);td(row,x.approval_status);td(row,x.approval_code);td(row,x.updated_at);el("common-records").append(row);}
  if(!approvals.length){const row=document.createElement("tr");td(row,"暂无已获取的真实审批实例").colSpan=5;el("common-records").append(row);}
  el("material-result").textContent="已读取 "+materials.length+" 条真实物料";
 }catch{el("material-result").textContent="公共资料读取失败";}
}
el("material-refresh").onclick=async()=>{el("material-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/materials/refresh",{method:"POST"});if(!r.ok)throw Error();await commonLoad();}catch{el("material-result").textContent="物料同步失败";}finally{el("material-refresh").disabled=false;}};
el("common-refresh").onclick=async()=>{el("common-refresh").disabled=true;try{const r=await fetch("/api/delivery/common/approvals/refresh",{method:"POST"});if(!r.ok)throw Error();const out=await r.json();el("common-result").textContent=out.map(x=>x.business+"："+(x.success?x.count+" 条":"失败")).join("；");await commonLoad();}catch{el("common-result").textContent="审批同步失败";}finally{el("common-refresh").disabled=false;}};
commonLoad();setInterval(commonLoad,60000);
