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
    private final FeishuProcurementAdapter adapter;
    private final EnterpriseApiClient api;

    DeliveryApi(JdbcTemplate db, FeishuProcurementAdapter adapter, EnterpriseApiClient api) {
        this.db=db; this.adapter=adapter; this.api=api;
    }

    record Purchase(String instanceId,String documentNo,String status,String organization,String documentId,
                    String mapping,String updatedAt,String serialNo) {}
    @GetMapping("/purchases")
    List<Purchase> purchases(@RequestParam(defaultValue = "false") boolean summary) {
        // The searchable list needs all links, but never the original request payload.
        // Preserve the bounded, full response for existing verification clients.
        return db.query("""
            SELECT t.instance_id,r.document_no,t.status,r.kingdee_organization_code,r.kingdee_document_id,
                   %s,t.updated_at,JSON_UNQUOTE(JSON_EXTRACT(a.raw_payload,'$.serial_number')) serial_no FROM sync_task t
            JOIN document_relation r ON t.instance_id=r.instance_id
            LEFT JOIN approval_record a ON a.instance_id=t.instance_id
            WHERE t.task_type IN ('REAL_PURCHASE_TEST','REAL_PURCHASE_APPROVAL') AND r.kingdee_form_id='pm_purapplybill'
            ORDER BY t.id DESC,r.id DESC %s
            """.formatted(summary ? "NULL" : "t.request_payload", summary ? "" : "LIMIT 100"),
                (rs,n)->new Purchase(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getString(5),rs.getString(6),rs.getTimestamp(7).toString(),rs.getString(8)));
    }

    @GetMapping("/verify/{instanceId}")
    Map<String,Object> verify(@PathVariable String instanceId) {
        Purchase purchase=purchases(false).stream().filter(p->p.instanceId().equals(instanceId)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("未找到已登记的真实联调记录"));
        try {
            JsonNode approval=api.feishuApproval(api.feishuToken(),instanceId);
            var normalized=adapter.normalize(approval,null);
            JsonNode response=api.kingdeeList(api.kingdeeHeaders(),1,1,Map.of("billno",List.of(purchase.documentNo())));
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
}
