package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery")
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class DeliveryApi {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FeishuProcurementAdapter adapter;
    private final Path credentials;
    private final String appId, clientId, username, accountId, kingdee;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    DeliveryApi(JdbcTemplate db, ObjectMapper json, FeishuProcurementAdapter adapter,
                @Value("${integration.real-test.credentials}") String credentials,
                @Value("${integration.real-test.feishu-app-id}") String appId,
                @Value("${integration.real-test.client-id}") String clientId,
                @Value("${integration.real-test.username}") String username,
                @Value("${integration.real-test.account-id}") String accountId,
                @Value("${integration.real-test.kingdee}") String kingdee) {
        this.db=db; this.json=json; this.adapter=adapter; this.credentials=Path.of(credentials);
        this.appId=appId; this.clientId=clientId; this.username=username; this.accountId=accountId; this.kingdee=kingdee;
    }

    record Purchase(String instanceId,String documentNo,String status,String organization,String documentId,
                    String mapping,String updatedAt) {}
    @GetMapping("/purchases")
    List<Purchase> purchases() {
        return db.query("""
            SELECT t.instance_id,r.document_no,t.status,r.kingdee_organization_code,r.kingdee_document_id,
                   t.request_payload,t.updated_at FROM sync_task t
            JOIN document_relation r ON t.instance_id=r.instance_id
            WHERE t.task_type IN ('REAL_PURCHASE_TEST','REAL_PURCHASE_APPROVAL') AND r.kingdee_form_id='pm_purapplybill'
            ORDER BY t.id DESC LIMIT 100
            """,(rs,n)->new Purchase(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getTimestamp(7).toString()));
    }

    @GetMapping("/verify/{instanceId}")
    Map<String,Object> verify(@PathVariable String instanceId) {
        Purchase purchase=purchases().stream().filter(p->p.instanceId().equals(instanceId)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("未找到已登记的真实联调记录"));
        try {
            JsonNode auth=post("https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal",
                    Map.of("app_id",appId,"app_secret",secret("feishu-app-secret")),Map.of());
            if(auth.path("code").asInt(-1)!=0) throw new IllegalStateException("飞书认证失败");
            String token=auth.path("tenant_access_token").asText();
            JsonNode approval=get("https://open.feishu.cn/open-apis/approval/v4/instances/"+instanceId,
                    Map.of("Authorization","Bearer "+token));
            if(approval.path("code").asInt(-1)!=0) throw new IllegalStateException("飞书读取审批失败");
            var normalized=adapter.normalize(approval.path("data"),null);
            JsonNode response=kingdeeList(kingdeeHeaders(),1,1,Map.of("billno",List.of(purchase.documentNo())));
            if(!response.path("status").asBoolean()) throw new IllegalStateException("金蝶单据查询失败");
            JsonNode found=null;
            for(JsonNode row:response.path("data").path("rows")) {
                if(purchase.documentNo().equals(row.path("billno").asText())) {found=row;break;}
            }
            if(found==null || !purchase.documentId().equals(found.path("id").asText()))
                throw new IllegalStateException("金蝶未返回对应单据");
            db.update("""
                UPDATE document_relation SET document_status=?,updated_at=CURRENT_TIMESTAMP
                WHERE instance_id=? AND kingdee_document_id=? AND kingdee_form_id='pm_purapplybill'
                """,found.path("billstatus").asText(),instanceId,purchase.documentId());
            db.update("UPDATE approval_record SET approval_status=?,updated_at=CURRENT_TIMESTAMP WHERE instance_id=?",
                normalized.status().name(),instanceId);
            return Map.of("feishuStatus",normalized.status().name(),"documentNo",purchase.documentNo(),
                    "kingdeeStatus",found.path("billstatus").asText(),"lineCount",found.path("billentry").size(),
                    "verified",true);
        } catch(Exception e) {
            // Do not include upstream response bodies or request credentials in browser errors.
            return Map.of("verified",false,"message","真实接口查询未成功，请检查服务日志与接口配置");
        }
    }
    Map<String,String> kingdeeHeaders() throws Exception {
        var params=Map.of("client_id",clientId,"client_secret",secret("kingdee-test-secret"),"username",username,
                "accountId",accountId,"nonce",UUID.randomUUID().toString(),"language","zh_CN",
                "timestamp",LocalDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        JsonNode kd=post(kingdee+"/kapi/oauth2/getToken",params,Map.of());
        if(!kd.path("status").asBoolean()) throw new IllegalStateException("金蝶认证失败");
        String token=kd.path("data").path("access_token").asText(kd.path("data").path("accessToken").asText());
        if(token.isBlank()) throw new IllegalStateException("金蝶认证未返回令牌");
        return Map.of("accesstoken",token,"x-acgw-identity",secret("kingdee-test-identity"));
    }

    JsonNode kingdeeList(Map<String,String> headers,int page,int size,Map<String,?> filter) throws Exception {
        JsonNode response=post(kingdee+"/kapi/v2/pm/pm_purapplybill/getList",
                Map.of("pageNo",page,"pageSize",size,"data",filter),headers);
        if(!response.path("status").asBoolean()) throw new IllegalStateException("金蝶单据查询失败");
        return response;
    }

    Map<String,JsonNode> allKingdeePurchases() throws Exception {
        var headers=kingdeeHeaders();
        Map<String,JsonNode> rows=new LinkedHashMap<>();
        for(int page=1;page<=1000;page++) {
            JsonNode data=kingdeeList(headers,page,100,Map.of()).path("data");
            JsonNode batch=data.path("rows");
            if(!batch.isArray()) throw new IllegalStateException("金蝶查询缺少单据列表");
            int before=rows.size();
            for(JsonNode row:batch) {
                String id=row.path("id").asText();
                if(id.isBlank() || row.path("billno").asText().isBlank())
                    throw new IllegalStateException("金蝶单据缺少标识");
                rows.put(id,row);
            }
            if(data.path("lastPage").asBoolean() || batch.isEmpty() || rows.size()>=data.path("totalCount").asInt(Integer.MAX_VALUE))
                return rows;
            if(rows.size()==before) throw new IllegalStateException("金蝶分页未推进");
        }
        throw new IllegalStateException("金蝶目录分页超限");
    }
    String feishuToken() throws Exception {
        JsonNode auth=post("https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal",
                Map.of("app_id",appId,"app_secret",secret("feishu-app-secret")),Map.of());
        String token=auth.path("tenant_access_token").asText();
        if(auth.path("code").asInt(-1)!=0 || token.isBlank()) throw new IllegalStateException("飞书认证失败");
        return token;
    }

    JsonNode feishuApproval(String token,String instanceId) throws Exception {
        return feishuCall("GET","/approval/v4/instances/"+instanceId,null,token);
    }

    JsonNode feishuCall(String method,String path,Object body,String token) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("https://open.feishu.cn/open-apis"+path))
                .timeout(Duration.ofSeconds(25)).header("Content-Type","application/json")
                .header("Authorization","Bearer "+token);
        var response=client.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200) throw new IllegalStateException("飞书接口请求失败");
        JsonNode result=json.readTree(response.body());
        if(result.path("code").asInt(-1)!=0) throw new IllegalStateException("飞书业务接口失败: "+result.path("code").asText());
        return result.path("data");
    }

    JsonNode bitableTarget() throws Exception {
        Path path=credentials.resolve("purchase-bitable.json");
        return Files.exists(path)?json.readTree(Files.readString(path)):null;
    }

    Map<String,Object> publishBitable(List<Map<String,Object>> purchases) throws Exception {
        JsonNode target=bitableTarget();
        if(target==null) return Map.of("enabled",false,"count",0);
        String token=feishuToken();
        String base="/bitable/v1/apps/"+target.path("app_token").asText()+"/tables/"+target.path("table_id").asText()+"/records";
        Map<String,JsonNode> existing=new HashMap<>();
        String page="";
        do {
            JsonNode data=feishuCall("GET",base+"?page_size=100"+(page.isEmpty()?"":"&page_token="+
                    java.net.URLEncoder.encode(page,java.nio.charset.StandardCharsets.UTF_8)),null,token);
            for(JsonNode item:data.path("items")) {
                JsonNode value=item.path("fields").path("金蝶单据ID");
                String id=bitableText(value);
                if(!id.isBlank() && existing.putIfAbsent(id,item)!=null)
                    throw new IllegalStateException("飞书表格存在重复单据标识");
            }
            page=data.path("has_more").asBoolean()?data.path("page_token").asText():"";
        }while(!page.isBlank());
        int changed=0;
        for(var row:purchases) {
            String id=String.valueOf(row.get("documentId"));
            Map<String,String> fields=new LinkedHashMap<>();
            fields.put("金蝶单据ID",id);
            fields.put("单据编号",Objects.toString(row.get("documentNo"),""));
            String state=Objects.toString(row.get("status"),"");
            fields.put("单据状态",switch(state){case "A"->"暂存";case "B"->"已提交";case "C"->"已审核";default->state;});
            fields.put("组织编码",Objects.toString(row.get("organization"),""));
            fields.put("业务日期",Objects.toString(row.get("date"),""));
            fields.put("飞书审批编号",Objects.toString(row.get("instanceId"),""));
            List<String> items=new ArrayList<>();
            for(JsonNode line:(JsonNode)row.get("lines"))
                items.add(line.path("material_number").asText()+" / "+line.path("applyqty").asText()+" "+line.path("unit_number").asText());
            fields.put("物料明细",String.join("；",items));
            JsonNode old=existing.get(id);
            if(old!=null && fields.entrySet().stream().allMatch(e->e.getValue().equals(bitableText(old.path("fields").path(e.getKey()))))) continue;
            if(old==null) {
                UUID hash=UUID.nameUUIDFromBytes(("purchase:"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String clientToken=new UUID((hash.getMostSignificantBits() & 0xffffffffffff0fffL)|0x4000L,hash.getLeastSignificantBits()).toString();
                feishuCall("POST",base+"?client_token="+clientToken,Map.of("fields",fields),token);
            } else feishuCall("PUT",base+"/"+old.path("record_id").asText(),Map.of("fields",fields),token);
            changed++;
        }
        return Map.of("enabled",true,"count",changed,"total",purchases.size());
    }

    private String bitableText(JsonNode value) {
        if(value.isArray()){
            StringBuilder text=new StringBuilder();
            value.forEach(part->text.append(part.path("text").asText()));
            return text.toString();
        }
        return value.asText("");
    }
    List<String> recentApprovalIds(String token,String approvalCode,long start,long end) throws Exception {
        List<String> ids=new ArrayList<>();
        String page="";
        do {
            String url="/approval/v4/instances?approval_code="+approvalCode+"&start_time="+start+"&end_time="+end+"&page_size=100";
            if(!page.isBlank()) url+="&page_token="+java.net.URLEncoder.encode(page,java.nio.charset.StandardCharsets.UTF_8);
            JsonNode data=feishuCall("GET",url,null,token);
            data.path("instance_code_list").forEach(id->ids.add(id.asText()));
            page=data.path("has_more").asBoolean()?data.path("page_token").asText():"";
        }while(!page.isBlank());
        return ids;
    }

    JsonNode purchaseRules() throws Exception {
        Path path=credentials.resolve("purchase-rules.json");
        return Files.exists(path)?json.readTree(Files.readString(path)):json.createObjectNode();
    }

    JsonNode createPurchase(Map<String,String> headers,String key,Map<String,Object> request) throws Exception {
        Map<String,String> withKey=new HashMap<>(headers);
        withKey.put("Idempotency-Key",key);
        return post(kingdee+"/kapi/v2/pm/pm_purapplybill/add",Map.of("data",List.of(request)),withKey);
    }
    private String secret(String name) throws Exception {return Files.readString(credentials.resolve(name)).strip();}
    private JsonNode post(String url,Object body,Map<String,String> headers) throws Exception {
        return request(url,HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)),headers);
    }
    private JsonNode get(String url,Map<String,String> headers) throws Exception {return request(url,null,headers);}
    private JsonNode request(String url,HttpRequest.BodyPublisher body,Map<String,String> headers) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(25)).header("Content-Type","application/json");
        headers.forEach(builder::header);
        var response=client.send(body==null?builder.GET().build():builder.POST(body).build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=200) throw new IllegalStateException("Upstream HTTP failure");
        return json.readTree(response.body());
    }
}
