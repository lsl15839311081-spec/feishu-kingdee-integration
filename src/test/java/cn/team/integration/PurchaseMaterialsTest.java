package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PurchaseMaterialsTest {
    final ObjectMapper json=new ObjectMapper();

    @Test void mergedCreateRequestUsesBasicDescriptionAndPurchaseMaterialAttr() throws Exception {
        EnterpriseApiClient api=mock(EnterpriseApiClient.class);
        when(api.saveKingdee(anyString(),any(),anyString())).thenReturn(json.createObjectNode());
        PurchaseMaterials materials=new PurchaseMaterials(api);
        String id="71113BA3-6A00-49DD-9BA0-D2C647150D42";

        PurchaseMaterials.Created created=materials.create("ryhk.test",id,1,"不涉及仓库物品","双");

        assertEquals("FS-71113BA36A0049DD-01",created.code());
        assertEquals("double",created.unit());
        ArgumentCaptor<Object> captured=ArgumentCaptor.forClass(Object.class);
        verify(api).saveKingdee(eq("/v2/basedata/material/create_materials"),captured.capture(),
                eq("PURCHASE_MATERIAL:"+id+":1"));
        var request=json.valueToTree(captured.getValue());
        assertEquals(1,request.at("/reqData/materials").size());
        var material=request.at("/reqData/materials/0");
        assertEquals(created.code(),material.path("number").asText());
        assertEquals("不涉及仓库物品",material.path("name").asText());
        assertEquals("ryhk.test",material.at("/createorg/number").asText());
        assertEquals("double",material.at("/baseunit/number").asText());
        assertEquals("双",material.path("modelnum").asText());
        assertEquals("10040",material.at("/bd_materialcommon/materialattr").asText());
        assertEquals(100,request.at("/reqData/optionDTO/batch_size").asInt());
    }

    @Test void unknownSpecificationFallsBackToConfirmedUnitInsteadOfRejecting() {
        assertEquals("double",PurchaseMaterials.unitFor("双"));
        assertEquals("pcs",PurchaseMaterials.unitFor("盒"));
        assertEquals("pcs",PurchaseMaterials.unitFor(null));
    }
}
