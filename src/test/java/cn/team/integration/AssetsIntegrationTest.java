package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.business.assets.AssetsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:d-assets-budget-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.mode=always"
})
class AssetsIntegrationTest {
    @Autowired
    ApprovalSync sync;
    @Autowired
    MockClients mock;
    @Autowired
    AssetsService assets;

    @Test
    void assetMappingCanBeWiredIntoApprovalSync() {
        Approval approval = new Approval("FS-ASSET-IT-001", Business.ASSET, ApprovalStatus.APPROVED, "USER001",
                Map.of("actionType", "CHANGE", "assetCode", "FA001", "assetName", "Laptop",
                        "changeReason", "transfer", "changes", Map.of("userCode", "USER002")));
        mock.trigger(approval);

        ApprovalSync.Result first = sync.receive(approval, assets::mapDocument);
        ApprovalSync.Result replay = sync.receive(approval, assets::mapDocument);

        assertThat(first.syncStatus()).isEqualTo("SAVED");
        assertThat(first.documentNo()).isNotBlank();
        assertThat(replay.syncStatus()).isEqualTo("SAVED");
        assertThat(replay.documentNo()).isEqualTo(first.documentNo());
        assertThat(mock.getDocument(first.documentNo()).source().target().formId()).isEqualTo("ASSET_CHANGE");
    }
}
