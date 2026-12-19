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
            WHERE t.task_type='REAL_PURCHASE_TEST' AND r.kingdee_form_id='pm_purapplybill'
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
            var params=Map.of("client_id",clientId,"client_secret",secret("kingdee-test-secret"),"username",username,
                    "accountId",accountId,"nonce",UUID.randomUUID().toString(),"language","zh_CN",
                    "timestamp",LocalDateTime.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            JsonNode kd=post(kingdee+"/kapi/oauth2/getToken",params,Map.of());
            if(!kd.path("status").asBoolean()) throw new IllegalStateException("金蝶认证失败");
            String kdToken=kd.path("data").path("access_token").asText(kd.path("data").path("accessToken").asText());
            JsonNode response=post(kingdee+"/kapi/v2/pm/pm_purapplybill/getList",
                    Map.of("pageNo",1,"pageSize",1,"data",Map.of("billno",List.of(purchase.documentNo()))),
                    Map.of("accesstoken",kdToken,"x-acgw-identity",secret("kingdee-test-identity")));
            if(!response.path("status").asBoolean()) throw new IllegalStateException("金蝶单据查询失败");
            JsonNode found=null;
            for(JsonNode row:response.path("data").path("rows")) {
                if(purchase.documentNo().equals(row.path("billno").asText())) {found=row;break;}
            }
            if(found==null || !purchase.documentId().equals(found.path("id").asText()))
                throw new IllegalStateException("金蝶未返回对应单据");
            return Map.of("feishuStatus",normalized.status().name(),"documentNo",purchase.documentNo(),
                    "kingdeeStatus",found.path("billstatus").asText(),"lineCount",found.path("billentry").size(),
                    "verified",true);
        } catch(Exception e) {
            // Do not include upstream response bodies or request credentials in browser errors.
            return Map.of("verified",false,"message","真实接口查询未成功，请检查服务日志与接口配置");
        }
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

