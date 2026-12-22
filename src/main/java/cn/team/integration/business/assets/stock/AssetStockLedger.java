package cn.team.integration.business.assets.stock;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Test stock only. The database is authoritative; Bitable is its published projection. */
public final class AssetStockLedger {
    public record Stock(String code, String model, String recordId, long available) {}
    public record Line(String code, long quantity) {}
    public record Command(String instanceId, String status, String action, List<Line> lines) {}
    public interface Projection {
        long read(String recordId) throws Exception;
        void write(String recordId, long available) throws Exception;
    }
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json = new ObjectMapper();

    public AssetStockLedger(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        db.execute("CREATE TABLE IF NOT EXISTS asset_sim_guard (id INT PRIMARY KEY, target VARCHAR(512) NOT NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS asset_sim_stock (code VARCHAR(128) PRIMARY KEY, model VARCHAR(512) NOT NULL, record_id VARCHAR(128) NOT NULL UNIQUE, available BIGINT NOT NULL, published BIGINT NOT NULL, CHECK(available>=0), CHECK(published>=0))");
        db.execute("CREATE TABLE IF NOT EXISTS asset_sim_movement (instance_id VARCHAR(128) PRIMARY KEY, payload TEXT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        db.execute("CREATE TABLE IF NOT EXISTS asset_sim_issue (instance_id VARCHAR(128) PRIMARY KEY, error_code VARCHAR(128) NOT NULL, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
    }

    /** Explicit, one-time baseline. A restart must never re-import already reduced quantities. */
    public void initialize(String target, List<Stock> stocks) {
        if (target == null || target.isBlank() || stocks.isEmpty()) throw new IllegalArgumentException("EMPTY_BASELINE");
        Set<String> codes = new HashSet<>(), records = new HashSet<>();
        for (Stock stock : stocks) {
            if (stock.code() == null || stock.code().isBlank() || stock.model() == null || stock.model().isBlank()
                    || stock.recordId() == null || stock.recordId().isBlank() || stock.available() < 0
                    || !codes.add(stock.code()) || !records.add(stock.recordId())) throw new IllegalArgumentException("INVALID_BASELINE");
        }
        tx.executeWithoutResult(s -> {
            db.update("INSERT INTO asset_sim_guard(id,target) VALUES(1,?)", target);
            for (Stock stock : stocks) db.update("INSERT INTO asset_sim_stock(code,model,record_id,available,published) VALUES(?,?,?,?,?)",
                    stock.code(), stock.model(), stock.recordId(), stock.available(), stock.available());
        });
    }

    public void requireTarget(String target) {
        if (!target.equals(db.queryForObject("SELECT target FROM asset_sim_guard WHERE id=1", String.class)))
            throw new IllegalStateException("BASELINE_TARGET_MISMATCH");
    }

    private void lock() { db.queryForObject("SELECT id FROM asset_sim_guard WHERE id=1 FOR UPDATE", Integer.class); }

    public String apply(Command command) {
        if (command.instanceId() == null || !command.instanceId().matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("INVALID_INSTANCE");
        return tx.execute(s -> {
            lock();
            List<String> old = db.queryForList("SELECT payload FROM asset_sim_movement WHERE instance_id=?", String.class, command.instanceId());
            if (!"APPROVED".equals(command.status()) || !"REQUISITION".equals(command.action())) {
                if (!old.isEmpty()) throw new IllegalStateException("APPLIED_APPROVAL_CHANGED_REVIEW_REQUIRED");
                return "IGNORED";
            }
            if (command.lines() == null || command.lines().isEmpty()) throw new IllegalArgumentException("EMPTY_LINES");
            SortedMap<String, Long> totals = new TreeMap<>();
            for (Line line : command.lines()) {
                if (line.code() == null || line.code().isBlank() || line.quantity() <= 0) throw new IllegalArgumentException("INVALID_QUANTITY_OR_CODE");
                totals.merge(line.code(), line.quantity(), Math::addExact);
            }
            String payload;
            try { payload = json.writeValueAsString(totals); }
            catch (Exception ex) { throw new IllegalArgumentException("INVALID_LINES"); }
            if (!old.isEmpty()) {
                if (!old.getFirst().equals(payload)) throw new IllegalStateException("APPLIED_APPROVAL_CHANGED_REVIEW_REQUIRED");
                return "DUPLICATE";
            }
            for (var item : totals.entrySet()) {
                List<Long> balances = db.queryForList("SELECT available FROM asset_sim_stock WHERE code=?", Long.class, item.getKey());
                if (balances.size() != 1) throw new IllegalArgumentException("UNKNOWN_ASSET_CODE");
                if (balances.getFirst() < item.getValue()) throw new IllegalArgumentException("INSUFFICIENT_STOCK");
            }
            for (var item : totals.entrySet()) db.update("UPDATE asset_sim_stock SET available=available-? WHERE code=?", item.getValue(), item.getKey());
            db.update("INSERT INTO asset_sim_movement(instance_id,payload) VALUES(?,?)", command.instanceId(), payload);
            return "APPLIED";
        });
    }

    /** Absolute writes permit retry after a lost response without another deduction. */
    public int publish(Projection projection) {
        return tx.execute(s -> {
            lock();
            int count = 0;
            for (var row : db.queryForList("SELECT code,record_id,available,published FROM asset_sim_stock WHERE available<>published ORDER BY code")) {
                String id = (String) row.get("record_id");
                long desired = ((Number) row.get("available")).longValue(), previous = ((Number) row.get("published")).longValue();
                try {
                    long actual = projection.read(id);
                    if (actual != previous && actual != desired) throw new IllegalStateException("EXTERNAL_STOCK_CHANGED_REVIEW_REQUIRED");
                    if (actual != desired) projection.write(id, desired);
                    if (projection.read(id) != desired) throw new IllegalStateException("PROJECTION_READBACK_FAILED");
                    db.update("UPDATE asset_sim_stock SET published=? WHERE code=?", desired, row.get("code"));
                    count++;
                } catch (Exception ex) {
                    throw new IllegalStateException("STOCK_PROJECTION_PENDING", ex);
                }
            }
            return count;
        });
    }

    public long available(String code) { return db.queryForObject("SELECT available FROM asset_sim_stock WHERE code=?", Long.class, code); }
    public String codeForRecord(String recordId) { return db.queryForObject("SELECT code FROM asset_sim_stock WHERE record_id=?", String.class, recordId); }
    public boolean initialized() { return db.queryForObject("SELECT COUNT(*) FROM asset_sim_guard", Integer.class) == 1; }
    public boolean applied(String instanceId) { return db.queryForObject("SELECT COUNT(*) FROM asset_sim_movement WHERE instance_id=?", Integer.class, instanceId) != 0; }
    public void issue(String instanceId, String error) {
        if (db.update("UPDATE asset_sim_issue SET error_code=?,updated_at=CURRENT_TIMESTAMP WHERE instance_id=?", error, instanceId) == 0)
            db.update("INSERT INTO asset_sim_issue(instance_id,error_code) VALUES(?,?)", instanceId, error);
    }
    public void clearIssue(String instanceId) { db.update("DELETE FROM asset_sim_issue WHERE instance_id=?", instanceId); }
}
