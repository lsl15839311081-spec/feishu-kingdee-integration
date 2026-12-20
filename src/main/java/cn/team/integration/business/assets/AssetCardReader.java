package cn.team.integration.business.assets;

import java.util.List;

/** Reads fixed-asset cards from Kingdee or a mock source. */
public interface AssetCardReader {
    /** Returns cards matching every non-blank criterion. */
    List<AssetCard> find(AssetCardQuery query);
}
