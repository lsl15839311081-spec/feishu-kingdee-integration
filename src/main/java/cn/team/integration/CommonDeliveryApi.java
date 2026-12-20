package cn.team.integration;

import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery/common")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class CommonDeliveryApi {
    private final RealMasterData master;
    private final RealApprovalCapture capture;
    CommonDeliveryApi(RealMasterData master,RealApprovalCapture capture){this.master=master;this.capture=capture;}
    @GetMapping("/materials") List<Map<String,Object>> materials(){return master.materials();}
    @PostMapping("/materials/refresh") Map<String,Object> syncMaterials() throws Exception{return master.syncMaterials();}
    @GetMapping("/approvals") List<Map<String,Object>> approvals(){return capture.records();}
    @PostMapping("/approvals/refresh") List<Map<String,Object>> capture() throws Exception{return capture.refresh();}
}
