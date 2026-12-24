package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
    static final String QUERY_PATH="/v2/basedata/bd_material/batchQuery";
    static final String SUBMIT_PATH="/v2/basedata/bd_material/batchSubmit";
    static final String AUDIT_PATH="/v2/basedata/bd_material/batchAudit";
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
        JsonNode existing=find(organization.trim(),code);
        if(existing!=null) return new Created(code,baseUnit(existing,unit));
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
        try {
            api.saveKingdee(CREATE_PATH,Map.of("reqData",request),
                    "PURCHASE_MATERIAL:"+approvalId+":"+lineNumber);
        } catch(Exception failure) {
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            JsonNode uncertain=find(organization.trim(),code);
            if(uncertain!=null) return new Created(code,baseUnit(uncertain,unit));
            throw failure;
        }
        JsonNode created=find(organization.trim(),code);
        if(created==null) throw new IllegalStateException("物料新增后回查不到: "+code);
        return new Created(code,baseUnit(created,unit));
    }

    private static String baseUnit(JsonNode row,String fallback) {
        String unit=row.path("baseunit_number").asText("");
        return unit.isBlank()?fallback:unit;
    }

    /**
     * A merged material starts as a draft.  Purchasing documents can only use
     * an audited, enabled material, so submit then audit it through the same
     * base-data APIs a reviewer would use.  This also repairs the saved rule
     * from an earlier attempt that created the material but had not activated it.
     */
    void ensureActive(String organization,String materialCode) throws Exception {
        JsonNode row=find(organization,materialCode);
        if(row==null) throw new IllegalStateException("未查到自动创建的物料: "+materialCode);
        String status=row.path("status").asText();
        if("A".equals(status)) {
            submitOrAudit(SUBMIT_PATH,"提交",row);
            row=find(organization,materialCode);
            if(row==null) throw new IllegalStateException("物料提交后回查不到: "+materialCode);
            status=row.path("status").asText();
        }
        if("B".equals(status)) {
            submitOrAudit(AUDIT_PATH,"审核",row);
            row=find(organization,materialCode);
            if(row==null) throw new IllegalStateException("物料审核后回查不到: "+materialCode);
            status=row.path("status").asText();
        }
        if(!"C".equals(status)) throw new IllegalStateException("自动创建的物料未审核通过: "+status);
        if(!"1".equals(row.path("enable").asText()))
            throw new IllegalStateException("自动创建的物料已审核但未启用: "+materialCode);
    }

    private JsonNode find(String organization,String materialCode) throws Exception {
        for(int page=1;page<=1000;page++) {
            JsonNode data=api.queryKingdee(QUERY_PATH,Map.of("data",Map.of(),"pageNo",page,"pageSize",100)).path("data");
            JsonNode rows=data.path("rows");
            if(!rows.isArray()) throw new IllegalStateException("物料查询未返回 rows");
            for(JsonNode row:rows) {
                if(organization.equals(row.path("org_number").asText())
                        &&materialCode.equals(row.path("number").asText())) return row;
            }
            if(data.path("lastPage").asBoolean()||rows.isEmpty()) return null;
        }
        throw new IllegalStateException("物料查询分页超限");
    }

    private void submitOrAudit(String path,String action,JsonNode row) throws Exception {
        String id=row.path("id").asText();
        if(id.isBlank()) throw new IllegalStateException("金蝶物料缺少 id，不能"+action);
        String key="PURCHASE_MATERIAL:"+id+":"+action;
        // Base data submit/audit uses singular id (unlike purchase orders' ids array).
        try {
            api.saveKingdee(path,Map.of("data",Map.of("id",id)),key);
        } catch(IllegalStateException singularFailure) {
            String text=Objects.toString(singularFailure.getMessage(),"");
            if(!text.contains("ids")&&!text.contains("id")&&!text.contains("必填")) throw singularFailure;
            api.saveKingdee(path,Map.of("data",Map.of("ids",List.of(id))),key+":IDS_FALLBACK");
        }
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
