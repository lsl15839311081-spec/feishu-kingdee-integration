package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetsServiceTest {
    private final AssetsService service = new AssetsService(id -> {
        throw new UnsupportedOperationException();
    });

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
    void rejectsInvalidAssetFields() {
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of("assetName", "Laptop"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "TRANSFER", "assetName", "Laptop", "quantity", 1))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mapDocument(asset(Map.of(
                "actionType", "CHANGE", "assetName", "Laptop", "changeReason", "reason",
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
    }

    private static Approval asset(Map<String,Object> fields) {
        return new Approval("FS-ASSET-001", Business.ASSET, ApprovalStatus.APPROVED, "USER001", fields);
    }
}
