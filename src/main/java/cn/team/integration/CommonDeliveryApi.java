package cn.team.integration;

import java.util.*;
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
        var rules = api.config("finance-preview.json");
        if (!rules.has(code)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No real finance mapping");
        var document = new RealFinancePreview(api, finance, json, instanceId).preview(raw, rules);
        return Map.of("business", document.businessType(), "lineCount", document.lines().size(),
                "amount", document.fields().get("amount"), "stage", "READ_ONLY_MAPPING_VERIFIED");
    }
    @PostMapping("/approvals/refresh") List<Map<String,Object>> capture() throws Exception{return capture.refresh();}
}
