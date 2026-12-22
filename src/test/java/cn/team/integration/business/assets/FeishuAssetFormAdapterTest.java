package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeishuAssetFormAdapterTest {
    private static final String APPLICATION_TYPE_WIDGET = "widget17924688298740001";
    private final ObjectMapper json = new ObjectMapper();
    private final FeishuAssetFormAdapter adapter = new FeishuAssetFormAdapter(json);
    private final AssetsService assets = new AssetsService(id -> {
        throw new UnsupportedOperationException();
    }, new AssetCardQueryService(new MockAssetCardReader()));

    @Test
    void normalizesWidgetIdsFromActualAssetTemplate() throws Exception {
        Approval approval = adapter.normalize(sample(), null);

        assertThat(approval.instanceId()).isEqualTo("FS-ASSET-REAL-001");
        assertThat(approval.businessType()).isEqualTo(Business.ASSET);
        assertThat(approval.status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approval.applicantId()).isEqualTo("USER001");
        assertThat(approval.fields())
                .containsEntry("approvalCode", "E111E742-A4C4-43AB-907D-75857CE6A925")
                .containsEntry("actionType", "转移")
                .containsEntry("necessity", "部门调整")
                .containsEntry("changeReason", "部门调整")
                .containsEntry("storageLocation", "仓库A")
                .containsEntry("relatedApprovalRequired", "否")
                .containsKey("transferInDepartment")
                .containsKey("newResponsiblePerson");

        assertThat(approval.fields().get("assets")).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<Map<String,Object>> assetsList = (List<Map<String,Object>>) approval.fields().get("assets");
        assertThat(assetsList).singleElement().satisfies(asset -> {
            assertThat(asset)
                    .containsEntry("assetCode", "FA001")
                    .containsEntry("assetName", "Laptop")
                    .containsEntry("model", "MODEL-A")
                    .containsEntry("modelRemark", "无")
                    .containsEntry("quantity", "1")
                    .containsEntry("expectedUseTime", "2026-12-16T00:00:00+08:00")
                    .containsEntry("remark", "示例备注")
                    .containsKey("useDepartment")
                    .containsKey("responsiblePerson");
        });
    }

    @Test
    void normalizedApprovalFeedsTheAssetChangeMapping() throws Exception {
        DocumentRequest request = assets.mapDocument(adapter.normalize(sample(), null));

        assertThat(request.fields().get("actionType")).isEqualTo("CHANGE");
        assertThat(request.target().formId()).isEqualTo("ASSET_CHANGE");
        assertThat(request.lines()).singleElement().satisfies(line -> assertThat(line)
                .containsEntry("assetCode", "FA001")
                .containsEntry("assetName", "Laptop")
                .containsEntry("cardNumber", "CARD-0001")
                .containsEntry("modelRemark", "无")
                .containsEntry("remark", "示例备注"));
    }

    @Test
    void acceptsTextualFormAndRequiresApplicationType() throws Exception {
        ObjectNode textualForm = (ObjectNode) sample();
        textualForm.put("form", textualForm.path("form").toString());
        assertThat(adapter.normalize(textualForm, null).fields())
                .containsEntry("actionType", "转移");

        ObjectNode missingType = (ObjectNode) sample();
        ArrayNode controls = json.createArrayNode();
        for (JsonNode control : missingType.path("form")) {
            if (!APPLICATION_TYPE_WIDGET.equals(control.path("id").asText())) controls.add(control);
        }
        missingType.set("form", controls);
        assertThatThrownBy(() -> adapter.normalize(missingType, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Application type");
    }

    @Test
    void normalizesRealRedactedCallbackAndDetails() throws Exception {
        JsonNode callback = json.readTree(Files.readString(
                Path.of("examples", "feishu_asset_callback.json")));
        Approval fromDetails = adapter.normalize(callback.path("details"), null);
        Approval fromCallback = adapter.normalize(callback, null);

        assertThat(fromCallback).isEqualTo(fromDetails);
        assertThat(fromDetails.instanceId()).isEqualTo("TEST-ASSET-INSTANCE");
        assertThat(fromDetails.applicantId()).isEqualTo("TEST-USER");
        assertThat(fromDetails.fields())
                .containsEntry("actionType", "领用")
                .containsEntry("necessity", "测试文本")
                .doesNotContainKeys("changeReason", "transferInDepartment",
                        "newResponsiblePerson", "storageLocation");

        assertThat(fromDetails.fields().get("assets")).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<Map<String,Object>> assetsList = (List<Map<String,Object>>) fromDetails.fields().get("assets");
        assertThat(assetsList).singleElement().satisfies(asset -> {
            assertThat(asset)
                    .containsEntry("assetName", "测试文本")
                    .containsEntry("model", "台式机-RTX pro 2000 16G")
                    .containsEntry("quantity", "测试文本")
                    .containsEntry("expectedUseTime", "2026-12-20T00:00:00+08:00")
                    .containsEntry("responsiblePerson", List.of("TEST-USER"))
                    .containsKey("useDepartment")
                    .doesNotContainKeys("assetCode", "modelRemark", "remark");
        });

        ObjectNode runnable = (ObjectNode) callback.path("details").deepCopy();
        for (JsonNode control : runnable.path("form")) {
            if (!"widget17932385821610001".equals(control.path("id").asText())) continue;
            for (JsonNode row : control.path("value")) {
                for (JsonNode cell : row) {
                    if ("widget17924689041810001".equals(cell.path("id").asText()))
                        ((ObjectNode) cell).put("value", "1");
                }
            }
        }
        DocumentRequest request = assets.mapDocument(adapter.normalize(runnable, null));
        assertThat(request.fields().get("actionType")).isEqualTo("REQUISITION");
        assertThat(request.target().formId()).isEqualTo("ASSET_REQUISITION");
        assertThat(request.lines()).singleElement().satisfies(line -> assertThat(line)
                .containsEntry("assetName", "测试文本")
                .containsEntry("quantity", 1)
                .containsEntry("model", "台式机-RTX pro 2000 16G"));
    }

    @Test
    void fallsBackToCurrentTemplateLabelsWhenWidgetIdsChange() throws Exception {
        ObjectNode changed = (ObjectNode) sample();
        renameIds(changed);
        for (JsonNode control : changed.path("form")) {
            if (!"明细".equals(control.path("name").asText())) continue;
            for (JsonNode row : control.path("value")) {
                for (JsonNode cell : row) {
                    if ("数量".equals(cell.path("name").asText()))
                        ((ObjectNode) cell).put("name", "本次申请数量");
                }
            }
        }

        Approval approval = adapter.normalize(changed, null);
        assertThat(approval.fields())
                .containsEntry("actionType", "转移")
                .containsEntry("necessity", "部门调整");
        DocumentRequest request = assets.mapDocument(approval);
        assertThat(request.lines()).singleElement().satisfies(asset -> {
            assertThat(asset)
                    .containsEntry("assetCode", "FA001")
                    .containsEntry("assetName", "Laptop")
                    .containsEntry("model", "MODEL-A")
                    .containsEntry("quantity", 1)
                    .containsEntry("modelRemark", "无");
        });
    }

    private static void renameIds(JsonNode node) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            if (object.path("id").isTextual())
                object.put("id", "new-" + object.path("id").asText());
        }
        for (JsonNode child : node) renameIds(child);
    }

    private JsonNode sample() throws Exception {
        return json.readTree(Files.readString(Path.of("examples", "feishu_asset.json")));
    }
}
