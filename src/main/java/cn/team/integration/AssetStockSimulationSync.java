package cn.team.integration;

import cn.team.integration.business.assets.stock.AssetStockLedger;
import cn.team.integration.business.assets.stock.AssetStockApprovalParser;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

/** Opt-in bridge for test approvals -> local stock ledger -> existing Feishu source table. */
@Service
@ConditionalOnProperty(name="integration.asset-stock-simulation.enabled", havingValue="true")
final class AssetStockSimulationSync {
    private static final String TEMPLATE = "E111E742-A4C4-43AB-907D-75857CE6A925";
    private static final Logger log = LoggerFactory.getLogger(AssetStockSimulationSync.class);
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final AssetStockLedger ledger;
    private final AssetStockApprovalParser parser = new AssetStockApprovalParser();

    AssetStockSimulationSync(EnterpriseApiClient api, JdbcTemplate db, PlatformTransactionManager manager) {
        this.api=api; this.db=db; this.ledger=new AssetStockLedger(db, manager);
    }

    @Scheduled(initialDelay=90000, fixedDelayString="${integration.asset-stock-simulation.interval-ms:15000}")
    synchronized void refresh() {
        try { sync(); }
        catch (Exception ex) {
            ledger.issue("_sync", "SYNC_BLOCKED_" + ex.getClass().getSimpleName());
            log.warn("Asset simulation sync blocked; inspect private configuration and asset_sim_issue. No approval data logged.");
        }
    }

    void sync() throws Exception {
        JsonNode config=api.config("asset-stock-simulation.json");
        if (!"approval-as-mock-outbound".equals(config.path("mode").asText())
                || !TEMPLATE.equals(config.path("approvalCode").asText())
                || !config.path("exclusiveStockWriter").asBoolean()) throw new IllegalArgumentException("SIMULATION_NOT_CONFIRMED");
        long baseline=config.path("baselineAtMs").asLong(0);
        if (baseline<=0 || baseline>System.currentTimeMillis()) throw new IllegalArgumentException("INVALID_BASELINE_TIME");
        String app=segment(config.path("appToken").asText()), table=segment(config.path("tableId").asText());
        String target=app+"/"+table+"/"+baseline;
        String base="/bitable/v1/apps/"+app+"/tables/"+table+"/records";
        String token=api.feishuToken();
        if (!ledger.initialized()) {
            if (!config.path("initializeBaseline").asBoolean()) throw new IllegalStateException("BASELINE_NOT_INITIALIZED");
            List<AssetStockLedger.Stock> stocks=new ArrayList<>();
            Set<String> pages=new HashSet<>();
            String page="";
            do {
                JsonNode data=api.feishuCall("GET",base+"?page_size=100"+(page.isEmpty()?"":"&page_token="+URLEncoder.encode(page,StandardCharsets.UTF_8)),null,token);
                for (JsonNode row:data.path("items")) {
                    JsonNode fields=row.path("fields");
                    if (fields.isEmpty()) continue;
                    if (!fields.hasNonNull("资产编码") && !fields.hasNonNull("型号") && !fields.hasNonNull("可用余量")) continue;
                    stocks.add(new AssetStockLedger.Stock(AssetStockApprovalParser.scalar(fields.path("资产编码")),
                            AssetStockApprovalParser.scalar(fields.path("型号")),segment(row.path("record_id").asText()),balance(fields.path("可用余量"))));
                }
                page=data.path("has_more").asBoolean()?data.path("page_token").asText():"";
                if (data.path("has_more").asBoolean() && (page.isBlank() || !pages.add(page))) throw new IllegalStateException("INVALID_PAGINATION");
            } while (!page.isEmpty());
            ledger.initialize(target,stocks);
        }
        ledger.requireTarget(target);
        AssetStockLedger.Projection projection=new AssetStockLedger.Projection() {
            public long read(String recordId) throws Exception {
                JsonNode row=api.feishuCall("GET",base+"/"+segment(recordId),null,token).path("record");
                if (!recordId.equals(row.path("record_id").asText()) || !ledger.codeForRecord(recordId).equals(
                        AssetStockApprovalParser.scalar(row.path("fields").path("资产编码"))))
                    throw new IllegalStateException("SOURCE_RECORD_CHANGED_REVIEW_REQUIRED");
                return balance(row.path("fields").path("可用余量"));
            }
            public void write(String recordId,long available) throws Exception {
                api.feishuCall("PUT",base+"/"+segment(recordId),Map.of("fields",Map.of("可用余量",available)),token);
            }
        };
        // Recover an interrupted publish before accepting more deductions.
        ledger.publish(projection);
        for (String instance:db.queryForList("SELECT instance_id FROM approval_record WHERE approval_code=? ORDER BY created_at,instance_id",String.class,TEMPLATE)) {
            try {
                // Never trust a callback's status or a form-submitted available balance.
                JsonNode approval=api.readApproval(segment(instance));
                if (!TEMPLATE.equals(approval.path("approval_code").asText()) || !instance.equals(approval.path("instance_code").asText()))
                    throw new IllegalArgumentException("APPROVAL_IDENTITY_MISMATCH");
                long created;
                try { created=Long.parseLong(approval.path("start_time").asText()); }
                catch (RuntimeException ex) { throw new IllegalArgumentException("INVALID_APPROVAL_TIME"); }
                if (created<baseline && !ledger.applied(instance)) continue;
                ledger.apply(parser.parse(approval,config));
                ledger.clearIssue(instance);
            } catch (Exception ex) {
                String message=ex.getMessage();
                ledger.issue(instance,message!=null && message.matches("[A-Z_]{1,128}")?message:ex.getClass().getSimpleName());
            }
            // Publish failures stop the scan; they never undo a committed deduction.
            ledger.publish(projection);
        }
        ledger.clearIssue("_sync");
    }

    private static long balance(JsonNode value) {
        try {
            if (!value.isNumber()) throw new IllegalArgumentException();
            long result=value.decimalValue().longValueExact();
            if (result<0) throw new IllegalArgumentException();
            return result;
        } catch (RuntimeException ex) { throw new IllegalArgumentException("INVALID_SOURCE_BALANCE"); }
    }
    private static String segment(String value) {
        if (!value.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("INVALID_RESOURCE_ID");
        return value;
    }
}
