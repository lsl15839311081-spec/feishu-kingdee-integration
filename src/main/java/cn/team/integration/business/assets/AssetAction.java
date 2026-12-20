package cn.team.integration.business.assets;

import java.util.Locale;

/** Fixed-asset application actions. Target forms are confirmed; form identifiers remain mock placeholders until Kingdee FormIds are provided. */
public enum AssetAction {
    REQUISITION("ASSET_REQUISITION"), // 资产申请单
    CHANGE("ASSET_CHANGE"),            // 资产变更单
    DISPOSAL("ASSET_DISPOSAL");        // 清理申请单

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
