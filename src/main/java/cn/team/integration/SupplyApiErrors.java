package cn.team.integration;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes={SupplyQueryApi.class,SupplyInventoryApi.class})
class SupplyApiErrors {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> mapping(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("message","字段或已确认接口配置不完整，请核对 C 模块接入配置"));
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String,String>> unavailable(Exception error) {
        return ResponseEntity.status(502).body(Map.of("message","真实接口查询未成功，请稍后重试或检查服务配置"));
    }
}
