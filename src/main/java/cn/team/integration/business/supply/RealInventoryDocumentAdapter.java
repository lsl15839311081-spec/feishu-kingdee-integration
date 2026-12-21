package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import cn.team.integration.Models.ApprovalStatus;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;

/** Business adapter only. Actual ERP field mapping must be supplied from the verified API contract. */
public final class RealInventoryDocumentAdapter {
    public enum Direction { IN, OUT }
    public enum State { SAVED, SKIPPED, REVIEW_REQUIRED, UNKNOWN }
    public record Line(String material, String unit, BigDecimal quantity) {
        public Line {
            required(material); required(unit); Objects.requireNonNull(quantity);
            quantity = quantity.stripTrailingZeros();
            if (quantity.signum() <= 0 || quantity.scale() > 6 || quantity.precision()-quantity.scale() > 18)
                throw new IllegalArgumentException("Invalid inventory quantity");
        }
    }
    public record Command(String approvalId, String organization, String warehouse, Direction direction, List<Line> lines) {
        public Command {
            required(approvalId); required(organization); required(warehouse); Objects.requireNonNull(direction);
            if (lines == null || lines.isEmpty()) throw new IllegalArgumentException("Inventory lines required");
            // Stable aggregation permits equivalent duplicate rows and row reordering on a repeated callback.
            Map<String,Map<String,BigDecimal>> totals = new TreeMap<>();
            for (Line line : lines) totals.computeIfAbsent(line.material(), ignored -> new TreeMap<>())
                    .merge(line.unit(), line.quantity(), BigDecimal::add);
            List<Line> normalized = new ArrayList<>();
            totals.forEach((material, units) -> units.forEach((unit, quantity) -> normalized.add(new Line(material, unit, quantity))));
            lines = List.copyOf(normalized);
        }
    }
    public record Existing(String documentId, String documentNo, String status, Command businessValues) {
        public Existing { required(documentId); required(documentNo); required(status); Objects.requireNonNull(businessValues); }
    }
    public record Lookup(List<Existing> rows, boolean complete) {
        public Lookup { rows = List.copyOf(rows); }
    }
    public record Result(State state, Existing document) {}
    public record Paths(String lookup, String save) {
        public Paths { validPath(lookup); validPath(save); }
    }
    public interface Mapping {
        Object lookupRequest(Command command);
        Lookup readLookup(JsonNode response);
        Object saveRequest(Command command);
        /** Enable only after the ERP enforces uniqueness by approval source + organization + document type. */
        boolean sourceReferenceIsUnique();
    }
    private final EnterpriseApiClient api;
    private final Paths paths;
    private final Mapping mapping;
    public interface Availability {
        BigDecimal available(String organization, String warehouse, String material, String unit) throws Exception;
    }
    private final Availability availability;
    public RealInventoryDocumentAdapter(EnterpriseApiClient api, Paths paths, Mapping mapping, Availability availability) {
        this.api=Objects.requireNonNull(api); this.paths=Objects.requireNonNull(paths); this.mapping=Objects.requireNonNull(mapping);
        this.availability=Objects.requireNonNull(availability);
    }
    /** Caller must also use A's persistent task/locking/logging service around this operation. */
    public Result receive(Command command, ApprovalStatus status) throws Exception {
        Objects.requireNonNull(command); Objects.requireNonNull(status);
        Lookup before = lookup(command); // Query errors or incomplete pages must stop before a save.
        Result existing = reconcile(before, command, status);
        if (existing != null) return existing;
        if (status != ApprovalStatus.APPROVED) return new Result(State.SKIPPED,null);
        if (!mapping.sourceReferenceIsUnique()) throw new IllegalStateException("ERP source-reference uniqueness has not been confirmed");
        if (command.direction()==Direction.OUT) {
            for (Line line:command.lines()) {
                BigDecimal available=Objects.requireNonNull(availability.available(command.organization(),command.warehouse(),line.material(),line.unit()));
                if (available.compareTo(line.quantity())<0) throw new IllegalStateException("Insufficient ERP available quantity");
            }
        }
        Object payload = Objects.requireNonNull(mapping.saveRequest(command));
        String key="INVENTORY:"+command.direction()+":"+command.organization()+":"+command.approvalId();
        try {
            api.saveKingdee(paths.save(),payload,key);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Result(State.UNKNOWN,null);
        } catch (Exception uncertain) {
            // The ERP may have committed. Never issue a second save within this delivery.
            return confirm(command,status);
        }
        return confirm(command,status); // A successful save response is not a substitute for a verified query.
    }
    private Result confirm(Command command, ApprovalStatus status) {
        try {
            Result result = reconcile(lookup(command),command,status);
            return result == null ? new Result(State.UNKNOWN,null) : result;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return new Result(State.UNKNOWN,null);
        }
    }
    private Lookup lookup(Command command) throws Exception {
        Lookup result = Objects.requireNonNull(mapping.readLookup(api.queryKingdee(paths.lookup(),mapping.lookupRequest(command))));
        if (!result.complete()) throw new IllegalStateException("ERP lookup pagination is incomplete");
        // The mapping must return only the exact source-reference query, never an unfiltered directory.
        if (result.rows().stream().anyMatch(row -> !row.businessValues().approvalId().equals(command.approvalId()) ||
                !row.businessValues().organization().equals(command.organization())))
            throw new IllegalStateException("ERP lookup returned another approval or organization");
        return result;
    }
    private Result reconcile(Lookup lookup, Command command, ApprovalStatus status) {
        if (lookup.rows().isEmpty()) return null;
        if (lookup.rows().size()!=1) return new Result(State.REVIEW_REQUIRED,null);
        Existing document=lookup.rows().get(0);
        return new Result(status==ApprovalStatus.APPROVED && document.businessValues().equals(command)
                ? State.SAVED : State.REVIEW_REQUIRED,document);
    }
    private static void required(String value) {
        if (value==null || value.isBlank() || value.length()>128) throw new IllegalArgumentException("Missing or oversized identifier");
    }
    private static void validPath(String path) {
        if (path==null || !path.matches("/v2/[A-Za-z0-9_/-]+")) throw new IllegalArgumentException("Confirmed ERP path required");
    }
}
