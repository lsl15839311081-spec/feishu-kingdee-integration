package cn.team.integration;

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
import org.springframework.stereotype.Component;

/** Shared authenticated transport for all enterprise integration modules. */
@Component
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
public class EnterpriseApiClient {
    private final ObjectMapper json;
    private final Path credentials;
    private final String appId, clientId, username, accountId, kingdee;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    EnterpriseApiClient(ObjectMapper json,
                @Value("${integration.real-test.credentials}") String credentials,
                @Value("${integration.real-test.feishu-app-id}") String appId,
                @Value("${integration.real-test.client-id}") String clientId,
                @Value("${integration.real-test.username}") String username,
                @Value("${integration.real-test.account-id}") String accountId,
                @Value("${integration.real-test.kingdee}") String kingdee) {
        this.json=json; this.credentials=Path.of(credentials);
        this.appId=appId; this.clientId=clientId; this.username=username; this.accountId=accountId; this.kingdee=kingdee;
    }

    boolean pointsToKingdeeTestAccount() {
        URI endpoint = URI.create(kingdee);
        String host = endpoint.getHost();
        return "https".equalsIgnoreCase(endpoint.getScheme()) && host != null
                && host.toLowerCase(Locale.ROOT).matches("[a-z0-9-]+\\.test\\.kdgalaxy\\.com")
                && endpoint.getUserInfo() == null && endpoint.getQuery() == null
                && endpoint.getFragment() == null
                && (endpoint.getPort() == -1 || endpoint.getPort() == 443)
                && (endpoint.getPath().isEmpty() || "/".equals(endpoint.getPath()));
    }

    public JsonNode readApproval(String instanceId) throws Exception {
        if(!instanceId.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException("Invalid approval instance");
        return feishuApproval(feishuToken(),instanceId);
    }

    public JsonNode queryKingdee(String path,Object request) throws Exception {
        return kingdeeCall(path,kingdeeHeaders(),request);
    }

    JsonNode paymentOpenApi(String operation, Object body) throws Exception {
        if (!Set.of(RealPaymentKingdee.SAVE, RealPaymentKingdee.QUERY_NUMBER, RealPaymentKingdee.QUERY_SOURCE)
                .contains(operation) || !pointsToKingdeeTestAccount()) {
            throw new IllegalArgumentException("Invalid test payment API");
        }
        var builder = HttpRequest.newBuilder(URI.create(kingdee + "/kapi/v2/bo13/ap/ap_payapply/" + operation))
                .timeout(Duration.ofSeconds(25)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        kingdeeHeaders().forEach(builder::header);
        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 && response.statusCode() != 400 && response.statusCode() != 603) {
            throw new IllegalStateException("Kingdee payment HTTP " + response.statusCode());
        }
        try {
            var payload = json.readTree(response.body());
            if (!(payload instanceof com.fasterxml.jackson.databind.node.ObjectNode object)) {
                throw new IllegalStateException("Kingdee payment returned an invalid response");
            }
            if (response.statusCode() != 200) {
                object.put("errorCode", Integer.toString(response.statusCode())).put("status", false);
            }
            return object;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Kingdee payment returned invalid JSON (HTTP " + response.statusCode() + ")");
        }
    }

    public JsonNode saveKingdee(String path,Object request,String idempotencyKey) throws Exception {
        if(idempotencyKey==null||idempotencyKey.isBlank())throw new IllegalArgumentException("Missing idempotency key");
        Map<String,String> headers=new HashMap<>(kingdeeHeaders());
        headers.put("Idempotency-Key",safeIdempotencyKey(idempotencyKey));
        return kingdeeCall(path,headers,request);
    }

    /** Diagnostic call for the temporary read-only D-module contract probe. */
    JsonNode probeKingdee(String path,Object body) throws Exception {
        if(path==null||!path.matches("/kapi/v[23]/(?:fa|kmeta|bo13)/[A-Za-z0-9_/-]+"))
            throw new IllegalArgumentException("Only Kingdee fa/kmeta/bo13 paths can be probed");
        var builder=HttpRequest.newBuilder(URI.create(kingdee+path)).timeout(Duration.ofSeconds(25))
                .header("Content-Type","application/json");
        kingdeeHeaders().forEach(builder::header);
        var response=client.send(builder.POST(HttpRequest.BodyPublishers.ofString(
                json.writeValueAsString(body==null?Map.of():body))).build(),HttpResponse.BodyHandlers.ofString());
        var result=json.createObjectNode();
        result.put("httpStatus",response.statusCode());
        try { result.set("body",json.readTree(response.body())); }
        catch(Exception parse) { result.put("rawBody",response.body()); }
        return result;
    }

    /** Diagnostic GET call for the temporary read-only D-module contract probe. */
    JsonNode probeKingdeeGet(String path) throws Exception {
        if(path==null||!path.matches("/kapi/v[23]/(?:fa|kmeta|bo13)/[A-Za-z0-9_/-]+(?:\\?[A-Za-z0-9_=.&%+\\-]+)?"))
            throw new IllegalArgumentException("Only Kingdee fa/kmeta/bo13 paths can be probed");
        var builder=HttpRequest.newBuilder(URI.create(kingdee+path)).timeout(Duration.ofSeconds(25)).GET();
        kingdeeHeaders().forEach(builder::header);
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        var result=json.createObjectNode();
        result.put("httpStatus",response.statusCode());
        try { result.set("body",json.readTree(response.body())); }
        catch(Exception parse) { result.put("rawBody",response.body()); }
        return result;
    }

    /** Kingdee accepts Idempotency-Key lengths from 1 to 48. Keep long business keys stable. */
    static String safeIdempotencyKey(String idempotencyKey) {
        if(idempotencyKey.length()<=48) return idempotencyKey;
        try {
            byte[] digest=java.security.MessageDigest.getInstance("SHA-256")
                    .digest(idempotencyKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0,32);
        } catch(java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable",impossible);
        }
    }

    JsonNode kingdeeCall(String path,Map<String,String> headers,Object body) throws Exception {
        if(!path.matches("/v2/[A-Za-z0-9_/-]+")) throw new IllegalArgumentException("Invalid Kingdee API path");
        JsonNode result=post(kingdee+"/kapi"+path,body,headers);
        if(!result.path("status").asBoolean()) {
            String message=result.path("message").asText("");
            throw new IllegalStateException("金蝶接口失败: "+result.path("errorCode").asText()
                    +(message.isBlank()?"":" - "+message));
        }
        return result;
    }

    List<String> capturedApprovalIds(String code) throws Exception {
        Path dir=credentials.resolve("approval-events");
        if(!Files.isDirectory(dir))return List.of();
        List<String> ids=new ArrayList<>();
        try(var files=Files.list(dir)) {
            for(Path path:files.filter(file->file.getFileName().toString().endsWith(".json")).toList()) {
                JsonNode event=json.readTree(Files.readString(path)).path("event");
                if(code.equals(event.path("approval_code").asText()))ids.add(event.path("instance_code").asText());
            }
        }
        return ids;
    }
    JsonNode config(String file) throws Exception {
        Path path=credentials.resolve(file);
        return Files.exists(path)?json.readTree(Files.readString(path)):json.createObjectNode();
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

    int publishMaterials(List<Map<String,Object>> materials) throws Exception {
        JsonNode target=config("material-bitable.json");
        if(!target.hasNonNull("table_id")||!target.hasNonNull("app_token"))return -1;
        String token=feishuToken();
        String base="/bitable/v1/apps/"+target.path("app_token").asText()+"/tables/"+target.path("table_id").asText()+"/records";
        Map<String,JsonNode> existing=new HashMap<>();
        String page="";
        do {
            JsonNode data=feishuCall("GET",base+"?page_size=100"+(page.isBlank()?"":"&page_token="+
                java.net.URLEncoder.encode(page,java.nio.charset.StandardCharsets.UTF_8)),null,token);
            for(JsonNode item:data.path("items")){
                String key=bitableText(item.path("fields").path("物料标识"));
                if(!key.isBlank()&&existing.putIfAbsent(key,item)!=null)throw new IllegalStateException("Duplicate material key in Feishu");
            }
            page=data.path("has_more").asBoolean()?data.path("page_token").asText():"";
        }while(!page.isBlank());
        int changed=0;
        for(var material:materials){
            String org=Objects.toString(material.get("organization_code"),""),code=Objects.toString(material.get("material_code"),"");
            String key=org+" / "+code;
            Map<String,String> fields=Map.of("物料标识",key,"组织编码",org,"物料编码",code,
                "物料名称",Objects.toString(material.get("material_name"),""),"基本单位",Objects.toString(material.get("unit_code"),""),
                "状态",Boolean.TRUE.equals(material.get("active"))?"有效":"停用");
            JsonNode old=existing.get(key);
            if(old!=null&&fields.entrySet().stream().allMatch(e->e.getValue().equals(bitableText(old.path("fields").path(e.getKey())))))continue;
            if(old==null){
                UUID hash=UUID.nameUUIDFromBytes(("material:"+key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                String clientToken=new UUID((hash.getMostSignificantBits()&0xffffffffffff0fffL)|0x4000L,hash.getLeastSignificantBits()).toString();
                feishuCall("POST",base+"?client_token="+clientToken,Map.of("fields",fields),token);
            }else feishuCall("PUT",base+"/"+old.path("record_id").asText(),Map.of("fields",fields),token);
            changed++;
        }
        return changed;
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
        withKey.put("Idempotency-Key",safeIdempotencyKey(key));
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
