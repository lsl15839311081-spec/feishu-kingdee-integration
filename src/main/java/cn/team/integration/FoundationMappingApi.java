package cn.team.integration;

import java.util.ConcurrentModificationException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery/foundation")
class FoundationMappingApi {
    private final FoundationMappings mappings;

    FoundationMappingApi(FoundationMappings mappings) {
        this.mappings = mappings;
    }

    @GetMapping
    FoundationMappings.Snapshot current() throws Exception {
        return mappings.current();
    }

    @PutMapping
    FoundationMappings.Snapshot replace(@RequestBody FoundationMappings.Snapshot snapshot) throws Exception {
        return mappings.replace(snapshot);
    }

    @GetMapping("/tests")
    FoundationMappings.TestReport tests() throws Exception {
        return mappings.testReport();
    }

    @GetMapping("/resolve")
    Map<String, Object> resolve(@RequestParam FoundationMappings.Type type,
            @RequestParam String feishuId, @RequestParam String organizationCode,
            @RequestParam(defaultValue = "false") boolean test) throws Exception {
        var code = test ? mappings.resolveTest(type, feishuId, organizationCode)
                : mappings.resolveVerified(type, feishuId, organizationCode);
        return code.<Map<String, Object>>map(value -> Map.of("found", true, "kingdeeCode", value, "test", test))
                .orElseGet(() -> Map.of("found", false, "test", test));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("message", error.getMessage()));
    }

    @ExceptionHandler(ConcurrentModificationException.class)
    ResponseEntity<Map<String, String>> conflict(ConcurrentModificationException error) {
        return ResponseEntity.status(409).body(Map.of("message", error.getMessage()));
    }
}
