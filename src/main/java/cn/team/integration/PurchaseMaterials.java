package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Creates a missing material for the non-stock purchase flow.  The caller only
 * invokes this for a blank source material code; a non-blank but unknown code
 * must still be reviewed instead of being silently replaced.
 */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class PurchaseMaterials {
    static final String CREATE_PATH="/v2/basedata/material/create_materials";
    /** 外购件, so the created material can be referenced by purchasing documents. */
    static final String PURCHASED_MATERIAL_ATTR="10040";

    private final EnterpriseApiClient api;

    PurchaseMaterials(EnterpriseApiClient api) { this.api=api; }

    record Created(String code,String unit) {}

    Created create(String organization,String approvalId,int lineNumber,String name,String specification) throws Exception {
        if(organization==null||organization.isBlank())
            throw new IllegalArgumentException("缺少组织，无法自动创建物料");
        if(name==null||name.trim().isEmpty())
            throw new IllegalArgumentException("缺少物料名称，无法自动创建物料");
        String code=materialCode(approvalId,lineNumber);
        String unit=unitFor(specification);
        Map<String,Object> material=new LinkedHashMap<>();
        material.put("number",code);
        material.put("name",name.trim());
        material.put("createorg",Map.of("number",organization.trim()));
        material.put("baseunit",Map.of("number",unit));
        String model=specification==null?"":specification.trim();
        if(!model.isEmpty()) material.put("modelnum",model);
        material.put("bd_materialcommon",Map.of("materialattr",PURCHASED_MATERIAL_ATTR));
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("materials",List.of(material));
        request.put("optionDTO",Map.of("batch_size",100));
        api.saveKingdee(CREATE_PATH,Map.of("reqData",request),
                "PURCHASE_MATERIAL:"+approvalId+":"+lineNumber);
        return new Created(code,unit);
    }

    /** Deterministic per approval line, so an interrupted retry targets the same code. */
    static String materialCode(String approvalId,int lineNumber) {
        String compact=approvalId==null?"":approvalId.replace("-","");
        if(compact.length()<8) throw new IllegalArgumentException("审批实例 ID 无法生成物料编码");
        return "FS-"+compact.substring(0,Math.min(16,compact.length()))+"-"+String.format(Locale.ROOT,"%02d",lineNumber);
    }

    /**
     * The approval specification is only a basic description.  Use the known
     * "double" unit when it clearly denotes 双; do not reject or guess other
     * specifications, and fall back to the confirmed pcs unit.
     */
    static String unitFor(String specification) {
        String value=specification==null?"":specification.trim().toLowerCase(Locale.ROOT);
        return "双".equals(value)||"double".equals(value)?"double":"pcs";
    }
}
