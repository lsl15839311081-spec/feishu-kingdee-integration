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
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported actionType: " + value);
        }
    }
}
