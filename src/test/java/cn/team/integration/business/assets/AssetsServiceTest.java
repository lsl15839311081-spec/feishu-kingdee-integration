package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetsServiceTest {
    private final AssetsService service = new AssetsService(id -> {
        throw new UnsupportedOperationException();
    }, new AssetCardQueryService(new MockAssetCardReader()));

    @Test
    void legacyAssetSampleMapsToRequisition() {
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("assetName", "Laptop");
        fields.put("quantity", 1);

        DocumentRequest request = service.mapDocument(asset(fields));

        assertThat(request.instanceId()).isEqualTo("FS-ASSET-001");
        assertThat(request.businessType()).isEqualTo(Business.ASSET);
        assertThat(request.fields())
                .containsEntry("actionType", "REQUISITION")
                .containsEntry("assetName", "Laptop")
                .containsEntry("quantity", 1);
        assertThat(request.target().formId()).isEqualTo("ASSET_REQUISITION");
        assertThat(request.target().billTypeCode()).isNull();
        assertThat(request.lines()).hasSize(1);
        assertThat(request.lines().getFirst())
                .containsEntry("assetName", "Laptop")
                .containsEntry("quantity", 1);
        assertThat(service.mapDocument(asset(fields))).isEqualTo(request);
        assertThat(fields).doesNotContainKey("actionType");
    }

    @Test
    void mapsChangeAndDisposalToTheirOwnForms() {
        DocumentRequest change = service.mapDocument(asset(Map.of(
                "actionType", "change",
                "assetCode", "FA001",
                "assetName", "Laptop",
                "changeReason", "transfer",
                "changes", Map.of("userCode", "USER002"))));
        assertThat(change.fields().get("actionType")).isEqualTo("CHANGE");
        assertThat(change.target().formId()).isEqualTo("ASSET_CHANGE");
        assertThat(change.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetCode", "FA001"));

        DocumentRequest disposal = service.mapDocument(asset(Map.of(
                "actionType", "DISPOSAL",
                "assetCode", "FA001",
                "assetName", "Laptop",
                "disposalMethod", "SCRAP",
                "disposalReason", "broken")));
        assertThat(disposal.fields().get("actionType")).isEqualTo("DISPOSAL");
        assertThat(disposal.target().formId()).isEqualTo("ASSET_DISPOSAL");
        assertThat(disposal.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetName", "Laptop"));
    }

    @Test
    void budgetApprovalDoesNotCreateADocument() {
        Approval budget = new Approval("FS-BUDGET-001", Business.BUDGET, ApprovalStatus.APPROVED,
                "USER001", Map.of("projectCode", "PRJ001", "requestedAmount", 5000));
        assertThat(service.mapDocument(budget)).isNull();
    }

    @Test
    void mapsFeishuFixedAssetFormWithChineseFieldsAndDetailRows() {
        Map<String,Object> fields = Map.of(
                "申请类型", "领用",
                "必要性说明", "外场办公",
                "明细", List.of(
                        Map.of("资产编码", "FA001", "资产名称", "Laptop", "型号", "MODEL-A",
                                "数量", 1, "预计使用时间", "2026-12-08",
                                "使用部门", Map.of("name", "DEPT001"), "责任人", "USER002"),
                        Map.of("资产名称", "Mouse", "型号", "MODEL-B", "数量", 2)),
                "是否需要相关人员审批", "是");

        DocumentRequest request = service.mapDocument(asset(fields));

        assertThat(request.fields()).containsEntry("actionType", "REQUISITION");
        assertThat(request.target().formId()).isEqualTo("ASSET_REQUISITION");
        assertThat(request.lines()).hasSize(2);
        assertThat(request.lines().get(0))
                .containsEntry("assetCode", "FA001")
                .containsEntry("assetName", "Laptop")
                .containsEntry("model", "MODEL-A")
                .containsEntry("quantity", 1)
                .containsEntry("expectedUseTime", "2026-12-08")
                .containsEntry("useDepartment", Map.of("name", "DEPT001"))
                .containsEntry("responsiblePerson", "USER002");
        assertThat(request.lines().get(1))
                .containsEntry("assetName", "Mouse")
                .containsEntry("model", "MODEL-B")
                .containsEntry("quantity", 2);
        assertThat(service.mapDocument(asset(fields))).isEqualTo(request);
    }

    @Test
    void acceptsChineseActionNamesAndFieldAliases() {
        DocumentRequest change = service.mapDocument(asset(Map.of(
                "申请类型", "变更",
                "变更原因", "使用人调整",
                "变更内容", Map.of("userCode", "USER002"),
                "明细", List.of(Map.of("资产编码", "FA001", "资产名称", "Laptop", "数量", 1)))));
        assertThat(change.fields().get("actionType")).isEqualTo("CHANGE");
        assertThat(change.target().formId()).isEqualTo("ASSET_CHANGE");
        assertThat(change.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetCode", "FA001"));

        DocumentRequest disposal = service.mapDocument(asset(Map.of(
                "申请类型", "处置",
                "处置方式", "SCRAP",
                "处置原因", "损坏",
                "明细", List.of(Map.of("资产编码", "FA001", "资产名称", "Laptop", "数量", 1)))));
        assertThat(disposal.fields().get("actionType")).isEqualTo("DISPOSAL");
        assertThat(disposal.target().formId()).isEqualTo("ASSET_DISPOSAL");
        assertThat(disposal.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetName", "Laptop"));
    }

    @Test
    void mapsTransferAndDisposalConditionalFieldsFromFeishuForm() {
        DocumentRequest transfer = service.mapDocument(asset(Map.of(
                "申请类型", "转移",
                "必要性说明", "部门调整",
                "变更原因", "组织调整",
                "转入部门", Map.of("name", "DEPT002"),
                "新责任人", "USER003",
                "存放地点", "LOCATION-A",
                "明细", List.of(Map.of("资产名称", "Laptop", "型号", "MODEL-A", "数量", 1)))));
        assertThat(transfer.fields().get("actionType")).isEqualTo("CHANGE");
        assertThat(transfer.target().formId()).isEqualTo("ASSET_CHANGE");
        assertThat(transfer.fields())
                .containsEntry("转入部门", Map.of("name", "DEPT002"))
                .containsEntry("新责任人", "USER003")
                .containsEntry("存放地点", "LOCATION-A");
        assertThat(transfer.lines()).singleElement()
                .satisfies(line -> assertThat(line)
                        .containsEntry("assetCode", "FA001")
                        .containsEntry("assetName", "Laptop")
                        .containsEntry("cardNumber", "CARD-0001"));

        DocumentRequest disposal = service.mapDocument(asset(Map.of(
                "申请类型", "处置",
                "必要性说明", "损坏报废",
                "存放地点", "WAREHOUSE-A",
                "明细", List.of(Map.of("资产编码", "FA001", "资产名称", "Laptop", "数量", 1)))));
        assertThat(disposal.fields().get("actionType")).isEqualTo("DISPOSAL");
        assertThat(disposal.target().formId()).isEqualTo("ASSET_DISPOSAL");
        assertThat(disposal.fields()).containsEntry("存放地点", "WAREHOUSE-A");
    }

    @Test
    void resolvesUniqueAssetNameAndRejectsAmbiguousOrUnknownAssets() {
        DocumentRequest changeByName = service.mapDocument(asset(Map.of(
                "actionType", "CHANGE",
                "assetName", "Laptop",
                "model", "MODEL-A",
                "changeReason", "transfer",
                "changes", Map.of("userCode", "USER002"))));
        assertThat(changeByName.lines()).singleElement()
                .satisfies(line -> assertThat(line)
                        .containsEntry("assetCode", "FA001")
                        .containsEntry("cardNumber", "CARD-0001"));

        DocumentRequest disposalByName = service.mapDocument(asset(Map.of(
                "actionType", "DISPOSAL",
                "assetName", "Laptop",
                "storageLocation", "WAREHOUSE-A")));
        assertThat(disposalByName.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetCode", "FA001"));

        DocumentRequest duplicateNameByCode = service.mapDocument(asset(Map.of(
                "actionType", "CHANGE",
                "assetCode", "FA004",
                "assetName", "Monitor",
                "changeReason", "transfer",
                "changes", Map.of("userCode", "USER004"))));
        assertThat(duplicateNameByCode.lines()).singleElement()
                .satisfies(line -> assertThat(line).containsEntry("assetCode", "FA004"));

        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "CHANGE",
                "assetName", "Monitor",
                "changeReason", "transfer",
                "changes", Map.of("userCode", "USER002")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "CHANGE",
                "assetCode", "UNKNOWN",
                "changeReason", "transfer",
                "changes", Map.of("userCode", "USER002")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "DISPOSAL",
                "assetName", "Ghost",
                "storageLocation", "WAREHOUSE-A"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsInvalidAssetFields() {
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of("assetName", "Laptop"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "TRANSFER", "assetName", "Laptop", "quantity", 1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "CHANGE", "changeReason", "reason",
                "changes", Map.of("userCode", "USER002")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "CHANGE", "assetCode", "FA001", "changeReason", "reason"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "DISPOSAL", "assetCode", "FA001", "disposalReason", "broken"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of("assetName", "Laptop", "quantity", 0))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of("assetName", "Laptop", "quantity", 1.5))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "申请类型", "领用", "明细", List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "申请类型", "领用", "明细", List.of("not-a-row")))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "申请类型", "转移",
                "变更原因", "组织调整",
                "明细", List.of(Map.of("资产编码", "FA001", "资产名称", "Laptop", "数量", 1))))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "申请类型", "处置",
                "必要性说明", "损坏报废",
                "明细", List.of(Map.of("资产编码", "FA001", "资产名称", "Laptop", "数量", 1))))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Approval asset(Map<String,Object> fields) {
        return new Approval("FS-ASSET-001", Business.ASSET, ApprovalStatus.APPROVED, "USER001", fields);
    }
}
