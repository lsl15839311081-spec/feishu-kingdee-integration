package cn.team.integration;

import java.util.List;

/** Reads material master data. Stock and budget balances have separate query rules. */
public interface KingdeeMaterialReader {
    record Material(String organizationCode, String materialCode, String name, String unitCode, boolean active) {}
    record Page(List<Material> materials, String nextCursor) {}

    /** Start with a null cursor. Keep the same organization for the entire scan. */
    Page listMaterials(String organizationCode, String cursor);
}
