package cn.team.integration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.util.NoSuchElementException;
import cn.team.integration.Models.*;

@RestController
@RequestMapping("/mock")
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockApi {
    private final MockClients mock;
    private final ApprovalSync sync;
    private final MockApprovalEvents events;
    MockApi(MockClients mock, ApprovalSync sync, MockApprovalEvents events) {
        this.mock = mock;
        this.sync = sync;
        this.events = events;
    }
    @PostMapping("/sync/events")
    ApprovalSync.Result dispatch(@RequestBody Approval input,
            @RequestParam(defaultValue="false") boolean simulateLostResponse) {
        return events.receive(input, simulateLostResponse);
    }
    @GetMapping("/sync/{id}")
    ApprovalSync.Result syncResult(@PathVariable String id) { return sync.result(id); }
    @PostMapping("/events")
    Approval trigger(@RequestBody Approval input) { return mock.trigger(input); }
    @GetMapping("/approvals/{id}")
    Approval approval(@PathVariable String id) { return mock.getApproval(id); }
    @PostMapping("/documents")
    Document save(@RequestBody DocumentRequest input) { return mock.save(input); }
    @GetMapping("/documents/{no}")
    Document document(@PathVariable String no) { return mock.getDocument(no); }

    record ErrorBody(String code, String message) {}
    @ExceptionHandler(cn.team.integration.business.supply.MockInventoryService.InsufficientStock.class)
    ResponseEntity<ErrorBody> insufficientStock() {
        return ResponseEntity.status(409).body(new ErrorBody("INSUFFICIENT_STOCK", "可用库存不足，整单未出库"));
    }
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ErrorBody> invalid() {
        return ResponseEntity.badRequest().body(new ErrorBody("INVALID_INPUT", "Check required fields, enum values and JSON syntax"));
    }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<ErrorBody> missing() {
        return ResponseEntity.status(404).body(new ErrorBody("NOT_FOUND", "Unknown mock record"));
    }
}

