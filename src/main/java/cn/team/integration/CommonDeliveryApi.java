package cn.team.integration;

import java.util.*;
import java.math.BigDecimal;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.assets.FeishuAssetFormAdapter;
import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery/common")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class CommonDeliveryApi {
    private final RealMasterData master;
    private final RealApprovalCapture capture;
    private final EnterpriseApiClient api;
    private final FinanceService finance;
    private final AssetsService assets;
    private final FeishuAssetFormAdapter assetAdapter;
    private final ObjectMapper json;

    CommonDeliveryApi(RealMasterData master, RealApprovalCapture capture, EnterpriseApiClient api,
                      FinanceService finance, AssetsService assets, FeishuAssetFormAdapter assetAdapter,
                      ObjectMapper json) {
        this.master = master;
        this.capture = capture;
        this.api = api;
        this.finance = finance;
        this.assets = assets;
        this.assetAdapter = assetAdapter;
        this.json = json;
    }
    @GetMapping("/materials") List<Map<String,Object>> materials(){return master.materials();}
    @PostMapping("/materials/refresh") Map<String,Object> syncMaterials() throws Exception{return master.syncMaterials();}
    @GetMapping("/approvals") List<Map<String,Object>> approvals(){return capture.records();}
    @GetMapping("/approvals/{instanceId}") Map<String,Object> detail(@PathVariable String instanceId) throws Exception{return capture.detail(instanceId);}
    /** Read the real approval and validate normalization only. No documents are saved. */
    @GetMapping("/approvals/{instanceId}/preview")
    Map<String, Object> preview(@PathVariable String instanceId) throws Exception {
        var raw = api.readApproval(instanceId);
        String code = raw.path("approval_code").asText();
        if ("E111E742-A4C4-43AB-907D-75857CE6A925".equals(code)) {
            var approval = assetAdapter.normalize(raw, null);
            if (approval.status() != Models.ApprovalStatus.APPROVED
                    || !cn.team.integration.business.assets.AssetAction.REQUISITION.equals(
                        cn.team.integration.business.assets.AssetAction.parse(
                            Objects.toString(approval.fields().get("actionType"), "")))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Only approved requisition can be previewed without verified real asset cards");
            }
            var document = assets.mapDocument(approval);
            return Map.of("business", "ASSET", "action", "REQUISITION", "lineCount", document.lines().size(),
                    "stage", "READ_ONLY_MAPPING_VERIFIED");
        }
        var preview = new RealFinancePreview(api, finance, json, instanceId);
        var rules = preview.rules();
        if (!rules.has(code)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No real finance mapping");
        var document = preview.preview(raw, rules);
        return Map.of("business", document.businessType(), "lineCount", document.lines().size(),
                "amount", document.fields().get("amount"), "stage", "READ_ONLY_MAPPING_VERIFIED");
    }
    @PostMapping("/approvals/refresh") List<Map<String,Object>> capture() throws Exception{return capture.refresh();}

    @GetMapping("/approvals/{instanceId}/finance-check")
    Map<String, String> checkFinance(@PathVariable String instanceId) throws Exception {
        var preview = new RealFinancePreview(api, finance, json, instanceId);
        var rules = preview.rules();
        var raw = api.readApproval(instanceId);
        var rule = rules.path(raw.path("approval_code").asText());
        if (rule.isMissingNode()) return Map.of("state", "MAPPING_PENDING");
        var lookup = rule.path("kingdeeReadback").path("documents");
        Models.DocumentRequest document;
        try {
            document = preview.preview(raw, rules);
        } catch (IllegalArgumentException invalidMapping) {
            return Map.of("state", "INVALID_FIELDS");
        }
        if (document.businessType() == Models.Business.PAYMENT) {
            return new RealPaymentKingdee(api, json).check(document, rule);
        }
        if (!api.pointsToKingdeeTestAccount()) {
            return Map.of("state", "KINGDEE_TEST_ACCOUNT_REQUIRED");
        }
        if (!lookup.isObject()) {
            return Map.of("state", "PENDING");
        }
        var amount = new BigDecimal(document.fields().get("amount").toString());
        try {
            return new RealFinanceKingdeeDocuments(api, json)
                    .find(RealFinancePreview.expenseSource(document, lookup), amount, lookup)
                    .map(match -> Map.of("state", "MATCHED", "documentNo", match.number()))
                    .orElseGet(() -> Map.of("state", "NO_DOCUMENT"));
        } catch (RealFinanceKingdeeDocuments.AmountMismatch mismatch) {
            return Map.of("state", "AMOUNT_MISMATCH");
        }
    }
}
