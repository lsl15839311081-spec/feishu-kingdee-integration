package cn.team.integration;

import cn.team.integration.business.assets.AssetAction;
import cn.team.integration.business.finance.FinanceService;
import cn.team.integration.business.assets.FeishuAssetFormAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import cn.team.integration.RealFinancePreview.PushResult;
import cn.team.integration.RealFinancePreview.PushState;

/** Captures actual approval instances by explicitly configured template. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class RealApprovalCapture {
    private static final int FINANCE_ERROR_TYPE_LENGTH = 255;
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final RealBusinessDispatch dispatch;
    private final PurchaseApprovalPoll purchase;
    private final FeishuAssetFormAdapter assetAdapter;
    private final FinanceService finance;
    private final RealPaymentKingdee paymentKingdee;
    private static final long PUSH_RESULT_TTL = TimeUnit.SECONDS.toNanos(60);
    private final Map<String, RecentPush> recentPushes = new HashMap<>();

    private record RecentPush(PushResult result, long completedAt) {}
    @Value("${integration.real-test.finance-auto-save-draft:false}")
    private boolean autoSaveExpenseDraft;
    @Value("${integration.real-test.finance-ocr-executable:}")
    private String financeOcrExecutable = "";

    private final String purchaseTemplate;

    @Autowired
    RealApprovalCapture(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json, RealBusinessDispatch dispatch, PurchaseApprovalPoll purchase,
                        FeishuAssetFormAdapter assetAdapter, FinanceService finance,
                        @Value("${integration.real-test.purchase-template:D5E955E3-2E7A-4202-8963-C352F45AE7F5}") String purchaseTemplate) {
        this(api, db, json, dispatch, purchase, assetAdapter, finance, purchaseTemplate, new RealPaymentKingdee(api, json));
    }

    RealApprovalCapture(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json, RealBusinessDispatch dispatch,
                        PurchaseApprovalPoll purchase, FeishuAssetFormAdapter assetAdapter, FinanceService finance,
                        String purchaseTemplate, RealPaymentKingdee paymentKingdee) {
        this.api = api;
        this.db = db;
        this.json = json;
        this.dispatch = dispatch;
        this.purchase = purchase;
        this.assetAdapter = assetAdapter;
        this.finance = finance;
        this.paymentKingdee = paymentKingdee;
        this.purchaseTemplate = purchaseTemplate;
    }

    @Scheduled(initialDelay=60000,fixedDelayString="${integration.real-test.approval-capture-interval-ms:120000}")
    void scheduled() {
        try { refresh(); }
        catch(Exception ex) { /* Status is available per template. */ }
    }

    synchronized List<Map<String,Object>> refresh() throws Exception {
        JsonNode config=api.config("approval-templates.json");
        String token=api.feishuToken();
        List<Map<String,Object>> results=new ArrayList<>();
        for(JsonNode template:config.path("templates")) {
            String code=template.path("code").asText(),business=template.path("business").asText();
            if(!code.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException("Invalid template code");
            Models.Business.valueOf(business);
            if ("PROCUREMENT".equals(business) && !purchaseTemplate.equals(code)) continue;
            String key="FEISHU:TEMPLATE:"+code;
            db.update("""
                INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
                VALUES(?,'APPROVAL_CAPTURE','FEISHU','PLATFORM','RUNNING',1)
                ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
                """,key);
            long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
            int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
            try {
                if ("PROCUREMENT".equals(business)) {
                    var result=purchase.refresh();
                    finish(task,attempt,"VERIFIED",null);
                    results.add(Map.of("template",code,"business",business,"count",result.get("count"),"success",true));
                    continue;
                }
                long now=System.currentTimeMillis();
                int days=Math.max(1,Math.min(config.path("lookbackDays").asInt(30),90));
                Set<String> ids=new LinkedHashSet<>(api.recentApprovalIds(token,code,now-days*86400000L,now));
                ids.addAll(api.capturedApprovalIds(code));
                ids.addAll(db.queryForList("SELECT instance_id FROM approval_record WHERE approval_code=?",String.class,code));
                int count=0;
                for(String id:ids) {
                    JsonNode approval=api.feishuApproval(token,id);
                    if(!code.equals(approval.path("approval_code").asText())||!id.equals(approval.path("instance_code").asText()))continue;
                    String applicant=approval.path("user_id").asText(approval.path("open_id").asText());
                    saveApproval(id, code, business, applicant, approval);
                    count++;
                    if (Set.of("EXPENSE", "PAYMENT").contains(business)
                            && Set.of("APPROVED", "PENDING").contains(approval.path("status").asText())) {
                        captureFinance(id, business, approval);
                    } else if (!Set.of("EXPENSE", "PAYMENT").contains(business)) {
                        dispatch.dispatch(approval, Models.Business.valueOf(business));
                    }
                }
                finish(task,attempt,"VERIFIED",null);
                results.add(Map.of("template",code,"business",business,"count",count,"success",true));
            } catch(Exception ex) {
                finish(task,attempt,"FAILED",ex.getClass().getSimpleName());
                results.add(Map.of("template",code,"business",business,"success",false));
            }
        }
        return results;
    }

    private void saveApproval(String id, String code, String business, String applicant, JsonNode approval) {
        db.update("""
                INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
                VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE approval_status=VALUES(approval_status),
                raw_payload=VALUES(raw_payload),updated_at=CURRENT_TIMESTAMP
                """, id, code, business, applicant, approval.path("status").asText(), approval.toString());
    }

    private void captureFinance(String id, String business, JsonNode approval) throws InterruptedException {
        PushResult result;
        try {
            var preview = new RealFinancePreview(api, finance, json, id);
            var rules = preview.rules();
            var rule = rules.path(approval.path("approval_code").asText());
            boolean approved = "APPROVED".equals(approval.path("status").asText());
            boolean configuredDraft = "EXPENSE".equals(business) && rule.path("kingdeeDraft").isObject();
            if (autoSaveExpenseDraft && approved && configuredDraft) {
                result = processExpense(approval, preview, rules, true);
                if (result.state() == PushState.PUSHED_ALREADY) {
                    checkInvoices(approval, preview, rule, capturedInvoiceSource(approval, rule, id));
                }
            } else if (configuredDraft
                    || rule.has("invoiceNumberControlIds") || rule.has("invoiceAttachmentControlIds")
                    || rule.path("kingdeeReadback").has("invoiceHistory")) {
                result = checkInvoices(approval, preview, rule, capturedInvoiceSource(approval, rule, id));
            } else {
                return;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception ex) {
            result = failed(ex);
        }
        if (result != null && result.state() != PushState.INVOICE_SKIPPED) remember(id, result);
        else db.update("""
                DELETE FROM finance_push_status WHERE instance_id=?
                AND push_state IN ('INVOICE_DUPLICATE','INVOICE_UNREADABLE')
                """, id);
    }

    private String capturedInvoiceSource(JsonNode approval, JsonNode rule, String id) {
        var lookup = rule.path("kingdeeReadback").path("documents");
        String serial = approval.path("serial_number").asText("");
        if (!serial.isBlank() && RealFinancePreview.EXPENSE_QUERY_SOURCE.equals(lookup.path("path").asText())) {
            return serial;
        }
        return id;
    }

    synchronized PushResult pushFinance(String instanceId) throws Exception {
        long now = System.nanoTime();
        recentPushes.values().removeIf(entry -> now - entry.completedAt() >= PUSH_RESULT_TTL);
        var previous = recentPushes.get(instanceId);
        if (previous != null) return previous.result();

        JsonNode approval;
        try {
            approval = api.readApproval(instanceId);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception failure) {
            if (db.queryForList("""
                    SELECT instance_id FROM approval_record WHERE instance_id=? AND business_type='PAYMENT'
                    """, String.class, instanceId).isEmpty()) throw failure;
            var result = failed(failure);
            remember(instanceId, result);
            return result;
        }
        if (!instanceId.equals(approval.path("instance_code").asText())) {
            return new PushResult(PushState.INVALID_FIELDS);
        }
        String code = approval.path("approval_code").asText();
        boolean payment = RealPaymentKingdee.TEST_APPROVAL_CODE.equals(code);
        PushResult result;
        try {
            var preview = new RealFinancePreview(api, finance, json, instanceId);
            var rules = preview.rules();
            payment = payment || "PAYMENT".equals(rules.path(code).path("type").asText());
            result = payment ? processPayment(approval, preview, rules) : processExpense(approval, preview, rules, true);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception failure) {
            result = failed(failure);
        }
        remember(instanceId, result);
        if (!payment) recentPushes.put(instanceId, new RecentPush(result, System.nanoTime()));
        return result;
    }

    private PushResult processPayment(JsonNode approval, RealFinancePreview preview, JsonNode rules)
            throws Exception {
        var rule = rules.path(approval.path("approval_code").asText());
        if (rule.isMissingNode()) return new PushResult(PushState.MAPPING_PENDING);
        if (!"PAYMENT".equals(rule.path("type").asText())) return new PushResult(PushState.INVALID_FIELDS);
        Models.DocumentRequest document;
        try {
            document = preview.preview(approval, rules);
        } catch (IllegalArgumentException invalid) {
            return new PushResult(PushState.INVALID_FIELDS);
        }
        try {
            var saved = paymentKingdee.pushDraft(document, rule);
            var state = "Add".equals(saved.type()) ? PushState.PUSHED_CREATED : PushState.PUSHED_ALREADY;
            return new PushResult(state, saved.number(), null);
        } catch (RealPaymentKingdee.AmountMismatch mismatch) {
            return new PushResult(PushState.AMOUNT_MISMATCH);
        }
    }

    synchronized PushResult pushExpense(JsonNode approval, boolean explicitWrite) throws Exception {
        String id = approval.path("instance_code").asText();
        boolean push = autoSaveExpenseDraft || explicitWrite;
        PushResult result;
        try {
            var preview = new RealFinancePreview(api, finance, json, id);
            result = processExpense(approval, preview, preview.rules(), push);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception failure) {
            if (!push) throw failure;
            result = failed(failure);
        }
        if (push) remember(id, result);
        return result;
    }

    private PushResult processExpense(JsonNode approval, RealFinancePreview preview, JsonNode rules, boolean push)
            throws Exception {
        String code = approval.path("approval_code").asText();
        var rule = rules.path(code);
        if (rule.isMissingNode()) return new PushResult(PushState.MAPPING_PENDING);
        Models.DocumentRequest document;
        try {
            document = preview.preview(approval, rules);
        } catch (IllegalArgumentException invalid) {
            return new PushResult(PushState.INVALID_FIELDS);
        }
        if (document.businessType() != Models.Business.EXPENSE) return new PushResult(PushState.INVALID_FIELDS);
        return preview.checkExpense(document, rule, push, () -> checkInvoices(approval, preview, rule,
                RealFinancePreview.expenseSource(document, rule.path("kingdeeReadback").path("documents"))));
    }

    private PushResult checkInvoices(JsonNode approval, RealFinancePreview preview, JsonNode rule, String source)
            throws Exception {
        List<String> numbers;
        try {
            numbers = preview.invoiceNumbers(approval, rule, financeOcrExecutable);
            if (numbers.isEmpty()) {
                return new PushResult(preview.hasInvoiceAttachments(approval, rule)
                        ? PushState.INVOICE_UNREADABLE : PushState.INVOICE_SKIPPED);
            }
        } catch (RealFinanceKingdeeQueries.DuplicateInvoice duplicate) {
            return new PushResult(PushState.INVOICE_DUPLICATE);
        } catch (IllegalArgumentException | java.io.IOException unreadable) {
            return new PushResult(PushState.INVOICE_UNREADABLE);
        }
        String id = approval.path("instance_code").asText();
        String code = approval.path("approval_code").asText();
        var history = rule.path("kingdeeReadback").path("invoiceHistory");
        try {
            for (String number : numbers) {
                if (!db.queryForList("SELECT invoice_number FROM invoice_registry WHERE invoice_number=? AND instance_id<>?",
                        String.class, number, id).isEmpty()) {
                    return new PushResult(PushState.INVOICE_DUPLICATE);
                }
            }
            if (history.isObject()) {
                var queries = new RealFinanceKingdeeQueries(api, json);
                for (String number : numbers) queries.checkInvoiceHistory(history, source, number);
            }
            registerInvoices(id, code, numbers);
            return null;
        } catch (RealFinanceKingdeeQueries.DuplicateInvoice duplicate) {
            return new PushResult(PushState.INVOICE_DUPLICATE);
        }
    }

    void registerInvoices(String id, String code, List<String> numbers) {
        var transaction = new TransactionTemplate(new JdbcTransactionManager(Objects.requireNonNull(db.getDataSource())));
        transaction.executeWithoutResult(status -> {
            for (String number : numbers.stream().sorted().toList()) {
                db.update("""
                        INSERT INTO invoice_registry(invoice_number,instance_id,approval_code,status)
                        VALUES(?,?,?,'REGISTERED') ON DUPLICATE KEY UPDATE invoice_number=invoice_number
                        """, number, id, code);
                String owner = db.queryForObject(
                        "SELECT instance_id FROM invoice_registry WHERE invoice_number=? FOR UPDATE", String.class, number);
                if (!id.equals(owner)) throw new RealFinanceKingdeeQueries.DuplicateInvoice();
            }
        });
    }

    private PushResult failed(Exception failure) {
        String type = failure.getClass().getSimpleName();
        String message = failure.getMessage();
        LoggerFactory.getLogger(RealApprovalCapture.class)
                .warn("Finance push failed: {}: {}", type, message, failure);
        String diagnostic = type + ": " + message;
        int end = Math.min(diagnostic.length(), FINANCE_ERROR_TYPE_LENGTH);
        if (end < diagnostic.length() && Character.isSurrogatePair(diagnostic.charAt(end - 1), diagnostic.charAt(end))) {
            end--;
        }
        return new PushResult(PushState.PUSH_FAILED, null, diagnostic.substring(0, end));
    }

    private void remember(String id, PushResult result) {
        String state = result.state().name();
        String document = result.documentNo();
        // Reuse the optional diagnostic column for the invoice notice on successful pushes.
        String diagnostic = result.invoiceStatus() == null ? result.errorType() : result.invoiceStatus().name();
        db.update("""
                INSERT INTO finance_push_status(instance_id,push_state,document_no,error_type) VALUES(?,?,?,?)
                ON DUPLICATE KEY UPDATE
                push_state=CASE WHEN push_state='PUSHED_CREATED' AND ?='PUSHED_ALREADY'
                    AND document_no=? THEN push_state ELSE ? END,
                error_type=CASE WHEN ?='PUSHED_ALREADY' AND document_no=? AND error_type='INVOICE_SKIPPED'
                    THEN error_type ELSE ? END,
                document_no=VALUES(document_no)
                """, id, state, document, diagnostic, state, document, state, state, document, diagnostic);
    }

    private void finish(long task,int attempt,String state,String error) {
        db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",state,error,task);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
            task,attempt,"FEISHU_APPROVAL_CAPTURE",state,error);
    }

    Map<String, Object> detail(String instanceId) throws Exception {
        var rows = db.queryForList("""
            SELECT raw_payload, business_type FROM approval_record
            WHERE instance_id=? AND approval_code IS NOT NULL AND (business_type<>'PROCUREMENT' OR approval_code=?)
            """, instanceId, purchaseTemplate);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        JsonNode data = json.readTree(rows.getFirst().get("raw_payload").toString());
        JsonNode form = data.path("form");
        if (form.isTextual()) form = json.readTree(form.asText());
        if (!form.isArray()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String business = Objects.toString(rows.getFirst().get("business_type"), "");
        boolean financeDetail = "EXPENSE".equals(business) || "PAYMENT".equals(business);
        return Map.of("name", data.path("approval_name").asText("业务审批"),
                "status", data.path("status").asText(), "serialNo", data.path("serial_number").asText(""),
                "fields", displayFields(form, financeDetail));
    }

    private static final String PROVIDED_IN_FEISHU = "已提供（明细请在飞书查看）";
    // Text inputs in the three expense templates can be renamed. Match their IDs as well.
    private static final Set<String> BANK_WIDGETS = Set.of(
            "widget17980898130090001", "widget17980893376640001", "widget17980903014840001",
            "widget17982210640510001", "widget17982211403580001", "widget17982211911990001",
            "widget17983754320200001", "widget17983752121360001", "widget17983752138930001",
            "widget16510493228640001");
    private static final java.util.regex.Pattern BANK_FIELD = java.util.regex.Pattern.compile(
            "银行(?:卡|账户|账号|名称)|(?:收款|付款)银行|开户(?:银行|支行|行|名)|账号|账户|卡号|户名|bank(?:account|card|name)|account(?:number|no|name)|iban");

    private boolean bankField(JsonNode field) {
        if (BANK_WIDGETS.contains(field.path("id").asText(""))) return true;
        String type = field.path("type").asText("").toLowerCase(Locale.ROOT);
        String label = field.path("name").asText("").replace('帐','账')
                .replaceAll("[\\s\\p{Z}_-]+", "").toLowerCase(Locale.ROOT);
        return "account".equals(type) || BANK_FIELD.matcher(type).find() || BANK_FIELD.matcher(label).find();
    }

    // Redact only the display projection. The source form stays intact for Kingdee.
    private List<Map<String, Object>> displayFields(JsonNode form, boolean financeDetail) {
        var fields = new ArrayList<Map<String, Object>>();
        for (JsonNode field : form) {
            String name = field.path("name").asText();
            if (name.isBlank()) continue;
            String type = field.path("type").asText();
            JsonNode value = field.path("value");
            if (financeDetail && bankField(field)) {
                boolean empty = value.isMissingNode() || value.isNull()
                        || (value.isTextual() && value.asText().isBlank())
                        || (value.isContainerNode() && value.isEmpty());
                fields.add(Map.of("name", name, "value", empty ? "—" : PROVIDED_IN_FEISHU));
            } else if ("fieldList".equals(type) && value.isArray()) {
                var lines = new ArrayList<List<Map<String, Object>>>();
                for (JsonNode line : value) if (line.isArray()) lines.add(displayFields(line, financeDetail));
                fields.add(Map.of("name", name, "rows", lines));
            } else if (Set.of("amount", "number", "formula", "date", "serialNumber", "radioV2",
                    "input", "textarea", "text").contains(type) && value.isValueNode() && !value.isNull()) {
                fields.add(Map.of("name", name, "value", value.asText()));
            } else if (!value.isMissingNode() && !value.isNull()) {
                fields.add(Map.of("name", name, "value", PROVIDED_IN_FEISHU));
            }
        }
        return fields;
    }
    List<Map<String,Object>> records() {
        var rows=db.queryForList("""
            SELECT a.instance_id,JSON_UNQUOTE(JSON_EXTRACT(a.raw_payload,'$.serial_number')) serial_no,
                   a.approval_code,a.business_type,a.approval_status,a.updated_at,t.status sync_status,t.last_error,
                   a.raw_payload,f.push_state finance_state,f.document_no finance_document_no,
                   CASE WHEN f.error_type='INVOICE_SKIPPED' THEN f.error_type END finance_invoice_status,
                   CASE WHEN f.push_state='PUSH_FAILED' THEN f.error_type END finance_error_type
            FROM approval_record a LEFT JOIN sync_task t ON t.task_key=CONCAT('REAL_BUSINESS:',a.instance_id)
            LEFT JOIN finance_push_status f ON f.instance_id=a.instance_id
            WHERE a.approval_code IS NOT NULL AND a.business_type<>'PROCUREMENT' AND a.approval_code<>?
            ORDER BY serial_no DESC,a.created_at DESC LIMIT 500
            """, purchaseTemplate);
        for(int i=0;i<rows.size();i++) {
            var record=new LinkedHashMap<>(rows.get(i));
            Object raw=(Object)record.remove("raw_payload");
            record.put("application_type",applicationType(record.get("business_type"),raw));
            if ("PAYMENT".equals(record.get("business_type"))) {
                record.putAll(paymentSummary(raw));
            }
            rows.set(i,record);
        }
        return rows;
    }

    Map<String,String> paymentSummary(Object payload) {
        var items = new LinkedHashSet<String>();
        String control = "";
        try {
            JsonNode form = json.readTree(String.valueOf(payload)).path("form");
            if (form.isTextual()) form = json.readTree(form.asText());
            for (JsonNode field : form) {
                if (bankField(field)) continue;
                if (isPaymentField(field, "widget17920542851380001", "付款控制")) {
                    control = field.path("value").asText("").strip();
                }
                if (!"fieldList".equals(field.path("type").asText())) continue;
                for (JsonNode row : field.path("value")) {
                    for (JsonNode cell : row) {
                        if (bankField(cell) || !isPaymentField(cell, "widget17924595150330001", "费用项目")) continue;
                        String item = cell.path("value").asText("").strip();
                        if (!item.isEmpty()) items.add(item);
                    }
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // A malformed historical form must not prevent other approvals from loading.
        }
        return Map.of("expense_items", String.join("、", items), "payment_control", control);
    }

    private static boolean isPaymentField(JsonNode field, String id, String name) {
        return id.equals(field.path("id").asText()) || name.equals(field.path("name").asText().strip());
    }

    private String applicationType(Object businessType,Object rawPayload) {
        String business = String.valueOf(businessType);
        if (!"ASSET".equals(business) && !"EXPENSE".equals(business)) return "—";
        try {
            JsonNode raw=json.readTree(String.valueOf(rawPayload));
            if ("EXPENSE".equals(business)) return expenseApplicationType(raw.path("form"));
            var normalized=assetAdapter.normalize(raw,null);
            return switch(AssetAction.parse(Objects.toString(normalized.fields().get("actionType"),""))) {
                case REQUISITION -> "领用";
                case CHANGE -> "转移";
                case DISPOSAL -> "处置";
            };
        } catch(Exception invalid) {
            return "—";
        }
    }

    private String expenseApplicationType(JsonNode form) throws com.fasterxml.jackson.core.JsonProcessingException {
        if (form.isTextual()) form = json.readTree(form.asText());
        if (!form.isArray()) return "—";
        var names = new LinkedHashSet<String>();
        for (JsonNode field : form) {
            JsonNode rows = field.path("value");
            if (!"fieldList".equals(field.path("type").asText()) || !rows.isArray()) continue;
            for (JsonNode row : rows) {
                if (!row.isArray()) continue;
                for (JsonNode cell : row) {
                    String name = cell.path("value").textValue();
                    if (!bankField(cell) && cell.path("name").asText().contains("费用项目") && name != null && !name.isBlank()) {
                        names.add(name);
                    }
                }
            }
        }
        return names.isEmpty() ? "—" : String.join("、", names);
    }
}
