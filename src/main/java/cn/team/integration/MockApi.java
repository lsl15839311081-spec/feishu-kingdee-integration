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
    private final cn.team.integration.business.supply.FeishuProcurementAdapter procurement;
    MockApi(MockClients mock, ApprovalSync sync, MockApprovalEvents events,
            cn.team.integration.business.supply.FeishuProcurementAdapter procurement) {
        this.mock = mock;
        this.sync = sync;
        this.events = events;
        this.procurement = procurement;
    }
    @PostMapping("/feishu/procurement/preview")
    Approval previewProcurement(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestParam(name="applicantId", required=false) String applicantId) {
        return procurement.normalize(input, applicantId);
    }
    @PostMapping("/feishu/procurement/sync")
    ApprovalSync.Result receiveProcurement(@RequestBody com.fasterxml.jackson.databind.JsonNode input,
            @RequestParam(name="applicantId", required=false) String applicantId) {
        return events.receive(procurement.normalize(input, applicantId), false);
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
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ErrorBody> invalid() {
        return ResponseEntity.badRequest().body(new ErrorBody("INVALID_INPUT", "Check required fields, enum values and JSON syntax"));
    }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<ErrorBody> missing() {
        return ResponseEntity.status(404).body(new ErrorBody("NOT_FOUND", "Unknown mock record"));
    }
}

