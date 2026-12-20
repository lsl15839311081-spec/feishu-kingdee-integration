package cn.team.integration.business.assets;

/**
 * Asset picker filters. All criteria are optional. {@code keyword} matches asset code, name or model.
 */
public record AssetCardQuery(
        String assetCode,
        String keyword,
        String assetCategoryCode,
        String organizationCode,
        String useStatus) {
}
