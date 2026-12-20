package cn.team.integration.business.assets;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssetCardQueryServiceTest {
    private final AssetCardQueryService service =
            new AssetCardQueryService(new MockAssetCardReader());
    private static final AssetCardQuery ALL = new AssetCardQuery(null, null, null, null, null);

    @Test
    void showsOwnDepartmentAndUnassignedInStockAssets() {
        assertThat(service.findVisible(ALL, "DEPT001"))
                .extracting(AssetCard::assetCode)
                .containsExactly("ASSET001", "FA001", "FA002", "FA004");
    }

    @Test
    void hidesAssignedAssetsOfOtherDepartments() {
        assertThat(service.findVisible(ALL, "DEPT001"))
                .extracting(AssetCard::assetCode)
                .doesNotContain("FA003", "FA005", "FA006");
    }

    @Test
    void withoutDepartmentShowsOnlyUnassignedInStockAssets() {
        assertThat(service.findVisible(ALL, null))
                .extracting(AssetCard::assetCode)
                .containsExactly("FA002");
    }

    @Test
    void supportsKeywordCategoryOrganizationAndStatusFilters() {
        assertThat(service.findVisible(
                new AssetCardQuery(null, "lap", "IT", "ORG001", "在用"), "DEPT001"))
                .extracting(AssetCard::assetCode)
                .containsExactly("ASSET001", "FA001");

        assertThat(service.findVisible(
                new AssetCardQuery(null, "monitor", "IT", "ORG001", "在用"), "DEPT001"))
                .extracting(AssetCard::assetCode)
                .containsExactly("FA004");
    }

    @Test
    void resolvesUniqueCardByNameAndRejectsAmbiguity() {
        AssetCard unique = service.findUniqueExistingAsset(null, "Laptop", "MODEL-A");
        assertThat(unique.assetCode()).isEqualTo("FA001");

        assertThat(service.findUniqueExistingAsset("FA004", "Monitor", null).assetCode())
                .isEqualTo("FA004");
        assertThatThrownBy(() -> service.findUniqueExistingAsset(null, "Monitor", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.findUniqueExistingAsset("UNKNOWN", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
