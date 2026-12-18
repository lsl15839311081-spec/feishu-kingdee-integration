package cn.team.integration;

import java.util.List;
import cn.team.integration.KingdeeMaterialReader.Material;

/** Writes material options to the configured Feishu Bitable. */
public interface FeishuMaterialOptions {
    /** Update by organization and material code. Repeating a batch must not create duplicate options. */
    void upsertMaterials(List<Material> materials);
}
