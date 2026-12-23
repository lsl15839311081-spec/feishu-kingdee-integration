package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/**
 * Temporary diagnostic endpoint for the Kingdee cleanup-application API contract.
 * Only reaches fa/kmeta paths through the server-side authenticated transport.
 */
@RestController
@RequestMapping("/api/delivery/d/assets")
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class DModuleContractProbeApi {
    private final EnterpriseApiClient api;

    DModuleContractProbeApi(EnterpriseApiClient api) {
        this.api = api;
    }

    record ProbeRequest(String path, Object body, String method) {}

    @PostMapping("/kingdee-probe")
    Map<String,Object> probe(@RequestBody ProbeRequest request) throws Exception {
        if (request == null || request.path() == null)
            throw new IllegalArgumentException("Missing Kingdee path");
        JsonNode result = "GET".equalsIgnoreCase(request.method())
                ? api.probeKingdeeGet(request.path())
                : api.probeKingdee(request.path(), request.body());
        return Map.of("path", request.path(), "result", result);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    Map<String,String> invalid(IllegalArgumentException error) {
        return Map.of("message", error.getMessage() == null ? "Invalid input" : error.getMessage());
    }
}
