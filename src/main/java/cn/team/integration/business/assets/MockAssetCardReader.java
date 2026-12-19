package cn.team.integration.business.assets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

@Service
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
class MockAssetCardReader implements AssetCardReader {
    private static final List<AssetCard> CARDS = List.of(
            new AssetCard("FA001", "CARD-0001", "Laptop", "MODEL-A", "IT", "电子设备",
                    "ORG001", "DEPT001", "USER002", "HQ-3F", "在用", false),
            new AssetCard("ASSET001", "CARD-0002", "Dell Laptop", "MODEL-D", "IT", "电子设备",
                    "ORG001", "DEPT001", "USER005", "HQ-2F", "在用", false),
            new AssetCard("FA002", "CARD-0003", "Projector", "MODEL-P", "OFFICE", "办公设备",
                    "ORG001", null, null, "WAREHOUSE-A", "在库", true),
            new AssetCard("FA003", "CARD-0004", "Printer", "MODEL-R", "IT", "电子设备",
                    "ORG001", "DEPT002", "USER003", "DEPT2-1F", "在用", false),
            new AssetCard("FA004", "CARD-0005", "Monitor", "MONITOR-24", "IT", "电子设备",
                    "ORG001", "DEPT001", "USER004", "HQ-4F", "在用", false),
            new AssetCard("FA005", "CARD-0006", "Monitor", "MONITOR-24", "IT", "电子设备",
                    "ORG002", "DEPT002", "USER006", "DEPT2-2F", "在用", false),
            new AssetCard("FA006", "CARD-0007", "Router", "ROUTER-01", "IT", "电子设备",
                    "ORG001", "DEPT002", "USER007", "DEPT2-3F", "在用", true));

    @Override
    public List<AssetCard> find(AssetCardQuery query) {
        if (query == null) throw new IllegalArgumentException("Missing asset card query");
        return CARDS.stream()
                .filter(card -> matches(card.assetCode(), query.assetCode()))
                .filter(card -> containsAny(query.keyword(), card.assetCode(), card.assetName(), card.model()))
                .filter(card -> matches(card.assetCategoryCode(), query.assetCategoryCode()))
                .filter(card -> matches(card.organizationCode(), query.organizationCode()))
                .filter(card -> matches(card.useStatus(), query.useStatus()))
                .toList();
    }

    private static boolean matches(String actual, String expected) {
        if (expected == null || expected.isBlank()) return true;
        if (actual == null) return false;
        return actual.trim().equalsIgnoreCase(expected.trim());
    }

    private static boolean containsAny(String keyword, String... values) {
        if (keyword == null || keyword.isBlank()) return true;
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        for (String value : values) {
            if (value != null && value.toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }
}
