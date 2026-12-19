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
el("verify").onclick=async()=>{if(!selected)return;el("verify").disabled=true;el("verify-result").textContent="正在读取真实接口…";try{const r=await fetch("/api/delivery/verify/"+encodeURIComponent(selected.instanceId),{cache:"no-store"});const d=await r.json();el("verify-result").textContent=d.verified?"飞书审批 "+d.feishuStatus+"；金蝶单号 "+d.documentNo+"；状态 "+d.kingdeeStatus+"；明细 "+d.lineCount+" 行。":(d.message||"查询失败");}catch{el("verify-result").textContent="接口连接异常";}finally{el("verify").disabled=false;}};
load();
