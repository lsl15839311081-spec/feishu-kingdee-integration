package cn.team.integration.business.assets;

/** Fixed-asset card data used by the asset picker and change/disposal validation. */
public record AssetCard(
        String assetCode,
        String cardNumber,
        String assetName,
        String model,
        String assetCategoryCode,
        String assetCategoryName,
        String organizationCode,
        String useDepartmentCode,
        String responsiblePersonId,
        String storageLocation,
        String useStatus,
        boolean inStock) {

    public AssetCard {
        if (assetCode == null || assetCode.isBlank() || assetName == null || assetName.isBlank())
            throw new IllegalArgumentException("Missing asset identifier");
    }
}
