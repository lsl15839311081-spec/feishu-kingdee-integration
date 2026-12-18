package cn.team.integration.business.assets;

import java.util.Locale;

/** Fixed-asset application actions. Form identifiers are mock placeholders until Kingdee confirms them. */
public enum AssetAction {
    REQUISITION("ASSET_REQUISITION"),
    CHANGE("ASSET_CHANGE"),
    DISPOSAL("ASSET_DISPOSAL");

    private final String formId;

    AssetAction(String formId) {
        this.formId = formId;
    }

    public String formId() {
        return formId;
    }

    public static AssetAction parse(String value) {
        if (value == null) throw new IllegalArgumentException("Missing actionType");
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "REQUISITION", "领用" -> REQUISITION;
            case "CHANGE", "变更", "转移" -> CHANGE;
            case "DISPOSAL", "处置" -> DISPOSAL;
            default -> throw new IllegalArgumentException("Unsupported actionType: " + value);
        };
    }
}
