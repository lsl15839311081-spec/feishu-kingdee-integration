package cn.team.integration.business.assets;

import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

@Service
public class AssetCardQueryService {
    private final AssetCardReader cards;

    public AssetCardQueryService(AssetCardReader cards) {
        this.cards = cards;
    }

    /**
     * Assets visible to a requester: their department's cards plus in-stock cards
     * that have no responsible person.
     */
    public List<AssetCard> findVisible(AssetCardQuery query, String requesterDepartmentCode) {
        if (query == null) throw new IllegalArgumentException("Missing asset card query");
        String department = normalize(requesterDepartmentCode);
        return cards.find(query).stream()
                .filter(card -> visible(card, department))
                .sorted(Comparator.comparing(AssetCard::assetCode, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /**
     * Resolves the asset card referenced by a change or disposal request.
     * An asset code must exist; a name-only reference is accepted only when it
     * selects exactly one card (optionally constrained by model).
     */
    public AssetCard findUniqueExistingAsset(String assetCode, String assetName, String model) {
        String code = normalize(assetCode);
        if (code != null) {
            return cards.find(new AssetCardQuery(code, null, null, null, null)).stream()
                    .filter(card -> code.equalsIgnoreCase(card.assetCode()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown assetCode: " + code));
        }

        String name = normalize(assetName);
        if (name == null) throw new IllegalArgumentException("Missing assetCode or assetName");
        String modelValue = normalize(model);
        List<AssetCard> matches = cards.find(new AssetCardQuery(null, name, null, null, null)).stream()
                .filter(card -> name.equalsIgnoreCase(normalize(card.assetName())))
                .filter(card -> modelValue == null || modelValue.equalsIgnoreCase(normalize(card.model())))
                .toList();
        if (matches.isEmpty())
            throw new IllegalArgumentException("No asset card found for assetName: " + name);
        if (matches.size() > 1)
            throw new IllegalArgumentException("Multiple asset cards match assetName: " + name + "; provide assetCode");
        return matches.getFirst();
    }

    private static boolean visible(AssetCard card, String requesterDepartment) {
        boolean ownDepartment = requesterDepartment != null
                && requesterDepartment.equalsIgnoreCase(normalize(card.useDepartmentCode()));
        boolean unassignedInStock = card.inStock() && normalize(card.responsiblePersonId()) == null;
        return ownDepartment || unassignedInStock;
    }

    private static String normalize(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
