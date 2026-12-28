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
    private final FoundationMappings foundation;
    @org.springframework.beans.factory.annotation.Value("${integration.real-test.finance-ocr-executable:}")
    private String ocrExecutable = "";
    @org.springframework.beans.factory.annotation.Value("${integration.real-test.finance-auto-save-draft:false}")
    private boolean autoSaveExpenseDraft;
    /** Last open accounting date of the test policy; overridable for a different test ledger. */
    @org.springframework.beans.factory.annotation.Value("${integration.real-test.asset-change-date:2026-09-30}")
    private String assetChangeDate = "2026-09-30";
    @org.springframework.beans.factory.annotation.Value("${integration.real-test.asset-change-biz-date:2026-09-01}")
    private String assetChangeBizDate = "2026-09-01";

    RealBusinessDispatch(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json,
                         FinanceService finance, AssetsService assets, FeishuAssetFormAdapter assetAdapter, FoundationMappings foundation) {
        this.api=api;
        this.db=db;
        this.json=json;
        this.finance=finance;
        this.assets=assets;
        this.assetAdapter=assetAdapter;
        this.foundation=foundation;
    }

    record Outcome(String stage, String reason, Map<String,Object> result) {}

    JsonNode financeRules() throws Exception {
        return new RealFinancePreview(api,finance,json,"").rules();
    }
    Models.DocumentRequest financeDocument(JsonNode approval, JsonNode rules) throws Exception {
        var document = new RealFinancePreview(api,finance,json,approval.path("instance_code").asText()).preview(approval,rules);
        return withFoundation(document, approval, rules.path(approval.path("approval_code").asText()).path("kingdeeDraft").path("organizationCode").asText());
    }

    Outcome preview(JsonNode approval, Business business) throws Exception {
        String id=approval.path("instance_code").asText();
        String code=approval.path("approval_code").asText();
        if (!"APPROVED".equals(approval.path("status").asText())) {
            return new Outcome("WAITING_APPROVAL", "审批尚未通过", Map.of());
        }
        return switch (business) {
            case EXPENSE, PAYMENT -> {
                JsonNode rules=financeRules();
                if (!rules.has(code)) {
                    yield new Outcome("NEEDS_MAPPING", "缺少已验证的财务表单映射", Map.of());
                }
                var doc=financeDocument(approval,rules);
                if (doc.businessType()!=business) throw new IllegalArgumentException("Finance business mismatch");
                yield new Outcome("AWAITING_ERP", "字段验证通过，待金蝶新增及查询接口",
                        withMappingStatus(Map.of("business",business.name(),"lineCount",doc.lines().size(),"amount",doc.fields().get("amount")), approval, rules.path(code).path("kingdeeDraft").path("organizationCode").asText()));
            }
            case ASSET -> {
                var normalized=assetAdapter.normalize(approval,null);
                AssetAction action=AssetAction.parse(Objects.toString(normalized.fields().get("actionType"),""));
                if (action==AssetAction.DISPOSAL) {
                    Object assetLines=normalized.fields().get("assets");
                    int lineCount=assetLines instanceof List<?> list ? list.size() : 0;
                    yield new Outcome("AWAITING_ERP", "已通过字段校验，待金蝶清理申请单写入",
                            withMappingStatus(Map.of("business",business.name(),"action",action.name(),"lineCount",lineCount), approval, ""));
                }
                if (action!=AssetAction.REQUISITION) {
                    yield new Outcome("AWAITING_ERP", "资产转移字段验证通过，待金蝶资产变更单新增及回查",
                            withMappingStatus(Map.of("business",business.name(),"action",action.name()), approval, ""));
                }
                var doc=assets.mapDocument(normalized);
                yield new Outcome("AWAITING_ERP", "资产领用字段验证通过，待资产申请单新增及回查接口",
                        withMappingStatus(Map.of("business",business.name(),"action",action.name(),"lineCount",doc.lines().size()), approval, ""));
            }
            case PROCUREMENT -> new Outcome("DELEGATED", "采购由原版采购任务处理", Map.of());
            case INVENTORY -> {
                var tasks=db.queryForList("SELECT id,status,last_error FROM sync_task WHERE task_key=?","REAL_INVENTORY:"+id);
                if (tasks.isEmpty()) yield new Outcome("AWAITING_ERP", "待确认真实出入库模板及金蝶契约，并启用 C 出入库任务",Map.of());
                var task=tasks.getFirst();
                yield new Outcome(Objects.toString(task.get("status"),"AWAITING_ERP"),"详情见 C 模块出入库任务",task);
            }
            case BUDGET -> new Outcome("AWAITING_ERP", "待真实预算数据及查询接口", Map.of());
        };
    }

    private FoundationMappings.ApprovalCodes codes(JsonNode approval, String organization) throws Exception {
        return foundation.resolveApproval(approval.path("user_id").asText(), approval.path("open_id").asText(),
                organization, approval.path("department_id").asText());
    }

    private Map<String,Object> withMappingStatus(Map<String,Object> result, JsonNode approval, String organization) throws Exception {
        var resolved = codes(approval, organization);
        var details = new LinkedHashMap<>(result);
        details.put("foundationMapping", resolved.fields());
        details.put("missingFoundationMappings", resolved.missing());
        return details;
    }

    private Models.DocumentRequest withFoundation(Models.DocumentRequest document, JsonNode approval, String organization) throws Exception {
        var fields = new LinkedHashMap<>(document.fields());
        fields.putAll(codes(approval, organization).fields());
        return new Models.DocumentRequest(document.instanceId(), document.businessType(), fields, document.target(), document.lines());
    }

    private Outcome dispatchFinance(JsonNode approval, Outcome pending) throws Exception {
        String id=approval.path("instance_code").asText();
        JsonNode rules=financeRules();
        JsonNode rule=rules.path(approval.path("approval_code").asText());
        JsonNode draft=rule.path("kingdeeDraft");
        if (!"MEETING_TRAINING".equals(rule.path("type").asText())
                || !(autoSaveExpenseDraft || draft.path("dispatchEnabled").asBoolean(false))
                || !id.equals(draft.path("allowedInstance").asText())) {
            return pending;
        }
        String organization=draft.path("organizationCode").asText();
        String formId=draft.path("formId").asText();
        if (organization.isBlank() || formId.isBlank() || !draft.path("draftOnlyConfirmed").asBoolean(false)
                || !draft.path("uniqueSourceConfirmed").asBoolean(false)) {
            return new Outcome("AWAITING_ERP", "待确认金蝶建单契约、组织和单据类型", pending.result());
        }
        var service=new RealFinancePreview(api,finance,json,id);
        service.setOcrExecutable(ocrExecutable);
        var document=withFoundation(service.prepare(approval,rules), approval, organization);
        var saved=service.saveTestDraft(document,rule);
        var result=saved.document();
        db.update("""
            INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,document_status)
            VALUES(?,?,?,?,?)
            ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
            """,id,organization,formId,result.number(),result.status());
        var details=new LinkedHashMap<>(pending.result());
        details.put("documentNo",result.number());
        details.put("documentStatus",result.status());
        return new Outcome("VERIFIED","金蝶暂存单已回查核对",details);
    }

    @Transactional
    public void dispatch(JsonNode approval, Business business) throws Exception {
        // The existing purchase worker owns the real write path and its task journal.
        if (business==Business.PROCUREMENT) return;
        String id=approval.path("instance_code").asText();
        String key="REAL_BUSINESS:"+id;
        if (business==Business.ASSET) {
            var already=db.queryForList("SELECT status FROM sync_task WHERE task_key=?",key);
            if (!already.isEmpty() && "VERIFIED".equals(already.getFirst().get("status"))) return;
        }
        Outcome outcome;
        try {
            outcome=preview(approval,business);
            if ((business==Business.EXPENSE || business==Business.PAYMENT) && "AWAITING_ERP".equals(outcome.stage())) {
                outcome=dispatchFinance(approval, outcome);
            }
            if (business==Business.ASSET && "AWAITING_ERP".equals(outcome.stage())
                    && "DISPOSAL".equals(outcome.result().get("action"))) {
                outcome=dispatchAssetDisposal(approval,outcome);
            }
            if (business==Business.ASSET && "AWAITING_ERP".equals(outcome.stage())
                    && "REQUISITION".equals(outcome.result().get("action"))) {
                outcome=dispatchAssetRequisition(approval,outcome);
            }
            if (business==Business.ASSET && "AWAITING_ERP".equals(outcome.stage())
                    && "CHANGE".equals(outcome.result().get("action"))) {
                outcome=dispatchAssetChange(approval,outcome);
            }
        } catch (IllegalArgumentException ex) {
            String detail=ex.getMessage();
            outcome=new Outcome("NEEDS_MAPPING",detail==null||detail.isBlank()
                    ?"审批字段无法完成业务校验":"审批字段无法完成业务校验："+detail,Map.of());
        } catch (Exception ex) {
            outcome=new Outcome("FAILED","业务验证失败: "+ex.getClass().getSimpleName(),Map.of());
        }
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

    private Outcome dispatchAssetDisposal(JsonNode approval, Outcome pending) {
        try {
            var normalized=assetAdapter.normalize(approval,null);
            var codes=codes(approval,"");
            if (codes.organizationCode().isBlank() || codes.applicantCode().isBlank()) {
                return new Outcome("NEEDS_MAPPING", "缺少金蝶组织或申请人真实映射", pending.result());
            }
            var payload=RealAssetClearanceDocuments.buildSaveRequest(normalized,codes,
                    java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
            var documents=new RealAssetClearanceDocuments(api,json);
            var saved=documents.saveAndReadback(approval.path("instance_code").asText(),payload);
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,document_status)
                VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                """,approval.path("instance_code").asText(),codes.organizationCode(),
                    RealAssetClearanceDocuments.FORM_ID,saved.billNo(),saved.status());
            var details=new LinkedHashMap<>(pending.result());
            details.put("documentNo",saved.billNo());
            details.put("documentStatus",saved.status());
            return new Outcome("VERIFIED","金蝶清理申请单已保存并回查核对",details);
        } catch (IllegalArgumentException invalid) {
            String detail=invalid.getMessage();
            return new Outcome("NEEDS_MAPPING",detail==null||detail.isBlank()
                    ?"处置字段无法完成金蝶清理申请单校验":"处置字段无法完成金蝶清理申请单校验："+detail,pending.result());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Outcome("FAILED","金蝶清理申请单写入被中断",pending.result());
        } catch (Exception error) {
            String detail=error.getMessage();
            return new Outcome("FAILED","金蝶清理申请单写入或回查未通过："
                    +(detail==null||detail.isBlank()?error.getClass().getSimpleName():detail),pending.result());
        }
    }

    private Outcome dispatchAssetChange(JsonNode approval, Outcome pending) {
        try {
            var normalized=assetAdapter.normalize(approval,null);
            var codes=codes(approval,"");
            if (codes.organizationCode().isBlank() || codes.applicantCode().isBlank()) {
                return new Outcome("NEEDS_MAPPING", "缺少金蝶组织或申请人真实映射", pending.result());
            }
            Object assetLines=normalized.fields().get("assets");
            if (!(assetLines instanceof List<?> lines) || lines.size()!=1
                    || !(lines.get(0) instanceof Map<?,?> line)) {
                return new Outcome("NEEDS_MAPPING", "当前仅支持单资产转移，多资产尚未开放", pending.result());
            }
            String assetCode=Objects.toString(line.get("assetCode"),"").strip();
            if (assetCode.isBlank()) return new Outcome("NEEDS_MAPPING", "缺少资产编码", pending.result());

            String departmentFeishuId=referenceId(normalized.fields().get("transferInDepartment"),
                    "open_department_id","open_id","department_id","id");
            String departmentCode=foundation.resolveVerified(FoundationMappings.Type.DEPARTMENT,
                    departmentFeishuId,codes.organizationCode()).orElse("");
            if (departmentFeishuId.isBlank() || departmentCode.isBlank()) {
                return new Outcome("NEEDS_MAPPING", "转入部门未找到已验证的金蝶部门编码", pending.result());
            }
            String personFeishuId=referenceId(normalized.fields().get("newResponsiblePerson"),
                    "open_id","user_id","id");
            String personCode=foundation.resolveVerified(FoundationMappings.Type.PERSON,
                    personFeishuId,codes.organizationCode()).orElse("");
            if (personFeishuId.isBlank() || personCode.isBlank()) {
                return new Outcome("NEEDS_MAPPING", "新责任人未找到已验证的金蝶人员编码", pending.result());
            }

            CardState card=currentAssetCard(codes.organizationCode(),assetCode);
            if (!"READY".equals(card.businessStatus())) {
                return new Outcome("NEEDS_MAPPING", "资产卡片业务状态不是 READY：" + card.businessStatus(), pending.result());
            }
            String requestedStorage=Objects.toString(normalized.fields().get("storageLocation"),"").strip();
            if (!requestedStorage.equals(card.storageLocation())) {
                return new Outcome("NEEDS_MAPPING", "存放地点变更契约尚未验证，当前=" + card.storageLocation()
                        + "，申请=" + requestedStorage, pending.result());
            }
            if (card.departmentName().isBlank()) {
                return new Outcome("NEEDS_MAPPING", "无法从当前卡片取得变更前使用部门", pending.result());
            }
            var payload=RealAssetChangeDocuments.buildTransferChange(normalized,codes,
                    java.time.LocalDate.parse(assetChangeDate),java.time.LocalDate.parse(assetChangeBizDate),
                    card.departmentName(),departmentCode,card.personName(),personCode);
            var documents=new RealAssetChangeDocuments(api,json);
            var saved=documents.addAndReadback(approval.path("instance_code").asText(),payload);
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,document_status)
                VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                """,approval.path("instance_code").asText(),codes.organizationCode(),
                    RealAssetChangeDocuments.FORM_ID,saved.billNo(),saved.status());
            var details=new LinkedHashMap<>(pending.result());
            details.put("documentNo",saved.billNo());
            details.put("documentStatus",saved.status());
            details.put("changeItems",List.of("使用部门","使用人"));
            return new Outcome("VERIFIED","金蝶资产变更单已保存并回查核对（使用部门+使用人）",details);
        } catch (IllegalArgumentException invalid) {
            String detail=invalid.getMessage();
            return new Outcome("NEEDS_MAPPING",detail==null||detail.isBlank()
                    ?"转移字段无法完成金蝶资产变更单校验":"转移字段无法完成金蝶资产变更单校验："+detail,pending.result());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Outcome("FAILED","金蝶资产变更单写入被中断",pending.result());
        } catch (Exception error) {
            String detail=error.getMessage();
            return new Outcome("FAILED","金蝶资产变更单写入或回查未通过："
                    +(detail==null||detail.isBlank()?error.getClass().getSimpleName():detail),pending.result());
        }
    }

    private static String referenceId(Object value, String... keys) {
        if (value instanceof String text) return text.strip();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String id=referenceId(item,keys);
                if (!id.isBlank()) return id;
            }
        }
        if (value instanceof Map<?,?> map) {
            for (String key : keys) {
                Object item=map.get(key);
                if (item instanceof String text && !text.isBlank()) return text.strip();
            }
        }
        return "";
    }

    private record CardState(String businessStatus, String departmentName,
                             String personName, String storageLocation) {}

    private CardState currentAssetCard(String organizationCode, String assetCode) throws Exception {
        var lookup=new RealAssetCardLookup(api,json);
        Map<String,Object> view=lookup.list(organizationCode,assetCode);
        Object rawCards=view.get("cards");
        if (!(rawCards instanceof List<?> cards)) throw new IllegalStateException("Asset card lookup returned no cards");
        Map<?,?> found=null;
        for (Object rawCard : cards) {
            if (rawCard instanceof Map<?,?> card && assetCode.equals(String.valueOf(card.get("number")))) {
                if (found!=null) throw new IllegalStateException("Multiple asset cards matched " + assetCode);
                found=card;
            }
        }
        if (found==null) throw new IllegalStateException("资产卡片不存在：" + assetCode);
        String id=Objects.toString(found.get("id"),"").strip();
        if (id.isBlank()) throw new IllegalStateException("资产卡片缺少id：" + assetCode);
        Map<String,Object> detailRequest=new LinkedHashMap<>();
        detailRequest.put("pageNo",1);
        detailRequest.put("pageSize",20);
        detailRequest.put("data",Map.of("id",id));
        JsonNode response=api.queryKingdee("/v2/fa/fa_asset_card/query",detailRequest);
        JsonNode rows=response.path("data").path("rows");
        if (!rows.isArray() || rows.size()!=1) throw new IllegalStateException("资产卡片详情回查数量异常");
        JsonNode row=rows.get(0);
        if (!assetCode.equals(row.path("number").asText())) throw new IllegalStateException("资产卡片详情编码不一致");
        return new CardState(row.path("bizstatus").asText(""), text(row,"headusedept_name"),
                text(row,"headuseperson_name"), text(row,"storeplace_name"));
    }

    private static String text(JsonNode row, String field) {
        JsonNode value=row.path(field);
        return value.isMissingNode()||value.isNull() ? "" : value.asText("").strip();
    }

    private Outcome dispatchAssetRequisition(JsonNode approval, Outcome pending) {
        try {
            var normalized=assetAdapter.normalize(approval,null);
            var codes=codes(approval,"");
            if (codes.organizationCode().isBlank() || codes.applicantCode().isBlank()
                    || codes.departmentCode().isBlank()) {
                return new Outcome("NEEDS_MAPPING", "缺少金蝶组织、申请人或部门真实映射", pending.result());
            }
            var payload=RealAssetApplicationDocuments.buildSaveRequest(normalized,codes,
                    java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
            var documents=new RealAssetApplicationDocuments(api,json);
            var saved=documents.saveAndReadback(approval.path("instance_code").asText(),payload);
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,document_status)
                VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                """,approval.path("instance_code").asText(),codes.organizationCode(),
                    RealAssetApplicationDocuments.FORM_ID,saved.billNo(),saved.status());
            var details=new LinkedHashMap<>(pending.result());
            details.put("documentNo",saved.billNo());
            details.put("documentStatus",saved.status());
            return new Outcome("VERIFIED","金蝶资产申请单已保存并回查核对",details);
        } catch (IllegalArgumentException invalid) {
            String detail=invalid.getMessage();
            return new Outcome("NEEDS_MAPPING",detail==null||detail.isBlank()
                    ?"领用字段无法完成金蝶资产申请单校验":"领用字段无法完成金蝶资产申请单校验："+detail,pending.result());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Outcome("FAILED","金蝶资产申请单写入被中断",pending.result());
        } catch (Exception error) {
            String detail=error.getMessage();
            return new Outcome("FAILED","金蝶资产申请单写入或回查未通过："
                    +(detail==null||detail.isBlank()?error.getClass().getSimpleName():detail),pending.result());
        }
    }
}
