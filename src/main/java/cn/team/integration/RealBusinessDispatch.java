package cn.team.integration;

import cn.team.integration.Models.Business;
import cn.team.integration.business.assets.AssetAction;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.assets.FeishuAssetFormAdapter;
import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Routes real captured approvals and records the verified stage of each business. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class RealBusinessDispatch {
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FinanceService finance;
    private final AssetsService assets;
    private final FeishuAssetFormAdapter assetAdapter;

    RealBusinessDispatch(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json,
                         FinanceService finance, AssetsService assets, FeishuAssetFormAdapter assetAdapter) {
        this.api=api;
        this.db=db;
        this.json=json;
        this.finance=finance;
        this.assets=assets;
        this.assetAdapter=assetAdapter;
    }

    record Outcome(String stage, String reason, Map<String,Object> result) {}

    Models.DocumentRequest financeDocument(JsonNode approval, JsonNode rules) throws Exception {
        return new RealFinancePreview(api,finance,json,approval.path("instance_code").asText()).preview(approval,rules);
    }

    Outcome preview(JsonNode approval, Business business) throws Exception {
        String id=approval.path("instance_code").asText();
        String code=approval.path("approval_code").asText();
        if (!"APPROVED".equals(approval.path("status").asText())) {
            return new Outcome("WAITING_APPROVAL", "审批尚未通过", Map.of());
        }
        return switch (business) {
            case EXPENSE, PAYMENT -> {
                JsonNode rules=api.config("finance-preview.json");
                if (!rules.has(code)) {
                    yield new Outcome("NEEDS_MAPPING", "缺少已验证的财务表单映射", Map.of());
                }
                var doc=new RealFinancePreview(api,finance,json,id).preview(approval,rules);
                if (doc.businessType()!=business) throw new IllegalArgumentException("Finance business mismatch");
                yield new Outcome("AWAITING_ERP", "字段验证通过，待金蝶新增及查询接口",
                        Map.of("business",business.name(),"lineCount",doc.lines().size(),"amount",doc.fields().get("amount")));
            }
            case ASSET -> {
                var normalized=assetAdapter.normalize(approval,null);
                AssetAction action=AssetAction.parse(Objects.toString(normalized.fields().get("actionType"),""));
                if (action!=AssetAction.REQUISITION) {
                    yield new Outcome("AWAITING_ERP", "资产转移或处置需真实资产卡片及目标单据接口",
                            Map.of("business",business.name(),"action",action.name()));
                }
                var doc=assets.mapDocument(normalized);
                yield new Outcome("AWAITING_ERP", "资产领用字段验证通过，待资产申请单新增及回查接口",
                        Map.of("business",business.name(),"action",action.name(),"lineCount",doc.lines().size()));
            }
            case PROCUREMENT -> new Outcome("DELEGATED", "采购由原版采购任务处理", Map.of());
            case INVENTORY -> new Outcome("AWAITING_ERP", "待真实出入库模板及金蝶单据契约", Map.of());
            case BUDGET -> new Outcome("AWAITING_ERP", "待真实预算数据及查询接口", Map.of());
        };
    }

    @Transactional
    public void dispatch(JsonNode approval, Business business) throws Exception {
        // The existing purchase worker owns the real write path and its task journal.
        if (business==Business.PROCUREMENT) return;
        String id=approval.path("instance_code").asText();
        Outcome outcome;
        try {
            outcome=preview(approval,business);
        } catch (IllegalArgumentException ex) {
            outcome=new Outcome("NEEDS_MAPPING","审批字段无法完成业务校验",Map.of());
        } catch (Exception ex) {
            outcome=new Outcome("FAILED","业务验证失败: "+ex.getClass().getSimpleName(),Map.of());
        }
        String key="REAL_BUSINESS:"+id;
        String payload=json.writeValueAsString(outcome.result());
        var prior=db.queryForList("SELECT status,last_error,request_payload FROM sync_task WHERE task_key=?",key);
        if (!prior.isEmpty() && Objects.equals(prior.getFirst().get("status"),outcome.stage())
                && Objects.equals(prior.getFirst().get("last_error"),outcome.reason())
                && Objects.equals(prior.getFirst().get("request_payload"),payload)) return;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count,request_payload,last_error)
            VALUES(?,?,'REAL_BUSINESS','FEISHU','KINGDEE',?,1,?,?)
            ON DUPLICATE KEY UPDATE status=VALUES(status),retry_count=retry_count+1,
                request_payload=VALUES(request_payload),last_error=VALUES(last_error),updated_at=CURRENT_TIMESTAMP
            """,key,id,outcome.stage(),payload,outcome.reason());
        var task=db.queryForMap("SELECT id,retry_count FROM sync_task WHERE task_key=?",key);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                task.get("id"),task.get("retry_count"),"REAL_BUSINESS_DISPATCH",outcome.stage(),outcome.reason());
    }
}
