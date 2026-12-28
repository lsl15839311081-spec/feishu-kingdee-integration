package cn.team.integration;

import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery/catalog")
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class PurchaseCatalogApi {
    private final PurchaseCatalog catalog;
    private final PurchaseApprovalPoll poll;
    PurchaseCatalogApi(PurchaseCatalog catalog,PurchaseApprovalPoll poll) { this.catalog = catalog; this.poll = poll; }
    @GetMapping("/approvals/{id}/mapping")
    Map<String,Object> mapping(@PathVariable String id) throws Exception { return poll.mapping(id); }
    @PostMapping("/approvals/{id}/mapping")
    Map<String,Object> mapping(@PathVariable String id,@RequestBody PurchaseApprovalPoll.MappingRequest request) throws Exception {
        return poll.saveMapping(id,request);
    }
    @GetMapping("/approvals")
    List<Map<String,Object>> approvals() { return poll.approvals(); }
    @PostMapping("/approvals/refresh")
    Map<String,Object> refreshApprovals() { return poll.refresh(); }
    @PostMapping("/approvals/recover-regression-review")
    Map<String,Object> recoverRegressionReview() throws Exception { return poll.recoverRegressionReview(); }

    @GetMapping
    List<Map<String,Object>> records() { return catalog.records(); }

    @PostMapping("/refresh")
    Map<String,Object> refresh() { return catalog.refresh(); }

    @GetMapping("/logs")
    List<Map<String,Object>> logs() { return catalog.logs(); }
}
