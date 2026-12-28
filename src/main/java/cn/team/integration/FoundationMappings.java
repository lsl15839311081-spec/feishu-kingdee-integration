package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One managed organization directory; its mappings are shared with the business modules. */
@Service
public class FoundationMappings implements ApplicationRunner {
    public enum Mode { TEST, VERIFIED }
    public enum Type { ORGANIZATION, DEPARTMENT, PERSON }
    public record Organization(String name, String feishuId, String kingdeeCode) {}
    public record Department(String name, String code, String feishuId, String kingdeeCode) {}
    public record Person(String name, String employeeNo, String departmentCode, String feishuId, String kingdeeCode) {}
    public record Directory(Mode mode, Organization organization, List<Department> departments, List<Person> people) {}
    public record Snapshot(long revision, Directory data) {}
    private record Mapping(Type type, String feishuId, String organizationCode, String kingdeeCode, boolean enabled) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;

    FoundationMappings(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void run(ApplicationArguments args) throws Exception {
        if (!db.queryForList("SELECT id FROM foundation_directory WHERE id=1").isEmpty()) return;
        try (var input = getClass().getResourceAsStream("/foundation-default.json")) {
            var directory = json.readValue(Objects.requireNonNull(input), Directory.class);
            validate(directory);
            for (var mapping : mappings(directory)) insertMapping(mapping, true);
            db.update("INSERT INTO foundation_directory(id,revision,payload) VALUES(1,1,?)", json.writeValueAsString(directory));
        }
    }

    public Snapshot current() throws Exception {
        return read(false);
    }

    @Transactional(rollbackFor = Exception.class)
    public Snapshot replace(Snapshot requested) throws Exception {
        if (requested == null) throw new IllegalArgumentException("A directory is required");
        validate(requested.data());
        Snapshot previous = read(true);
        if (requested.revision() != previous.revision()) {
            throw new ConcurrentModificationException("Directory changed; reload before saving");
        }
        if (previous.data().equals(requested.data())) return previous;
        for (var mapping : mappings(previous.data())) {
            db.update("""
                DELETE FROM organization_mapping
                WHERE mapping_type=? AND feishu_id=? AND kingdee_organization_code=? AND kingdee_code=? AND enabled=?
                """, mapping.type().name(), mapping.feishuId(), mapping.organizationCode(), mapping.kingdeeCode(), mapping.enabled());
        }
        for (var mapping : mappings(requested.data())) insertMapping(mapping, false);
        long next = previous.revision() + 1;
        db.update("UPDATE foundation_directory SET revision=?,payload=?,updated_at=CURRENT_TIMESTAMP WHERE id=1", next, json.writeValueAsString(requested.data()));
        db.update("INSERT INTO audit_log(actor_id,action,target_type,target_id,outcome,details) VALUES(?,?,?,?,?,?)",
                "delivery-platform", "REPLACE", "FOUNDATION_DIRECTORY", "1", "SUCCESS",
                "revision=" + next + ", mode=" + requested.data().mode());
        return new Snapshot(next, requested.data());
    }

    /** Real document adapters must call this method; disabled test mappings are excluded. */
    public Optional<String> resolveVerified(Type type, String feishuId, String organizationCode) {
        return db.queryForList("""
            SELECT kingdee_code FROM organization_mapping
            WHERE mapping_type=? AND feishu_id=? AND kingdee_organization_code=? AND enabled=TRUE
            """, String.class, type.name(), feishuId, organizationCode).stream().findFirst();
    }

    public record ApprovalIdentity(String applicantName, String departmentName, String serialNo, String startTime) {}

    /** Resolve the display identity of stored approvals against the active verified directory. */
    @Transactional(readOnly = true)
    public Map<String,ApprovalIdentity> approvalIdentities() throws Exception {
        Directory directory = current().data();
        Map<String,Person> people = new HashMap<>();
        Map<String,Department> departments = new HashMap<>();
        if (directory.mode() == Mode.VERIFIED) {
            directory.people().forEach(person -> people.put(person.feishuId(), person));
            directory.departments().forEach(department -> departments.put(department.code(), department));
        }
        Map<String,ApprovalIdentity> results = new LinkedHashMap<>();
        for (var record : db.queryForList("SELECT instance_id,applicant_id,raw_payload FROM approval_record")) {
            String applicant = Objects.toString(record.get("applicant_id"), "");
            String serial = "";
            String startTime = "";
            String explicitDepartment = "";
            Person person = people.get(applicant);
            try {
                var raw = json.readTree(Objects.toString(record.get("raw_payload"), "{}"));
                serial = raw.path("serial_number").asText("");
                startTime = raw.path("start_time").asText("");
                explicitDepartment = raw.path("department_id").asText("");
                if (person == null) person = people.get(raw.path("user_id").asText(""));
                if (person == null) person = people.get(raw.path("open_id").asText(""));
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                // Older rows may lack a readable raw payload. Only an exact stored applicant ID is used.
            }
            Department department = person == null ? null : departments.get(person.departmentCode());
            if (!explicitDepartment.isBlank()) {
                String sourceDepartment = explicitDepartment;
                department = departments.values().stream().filter(d -> d.feishuId().equals(sourceDepartment)).findFirst().orElse(null);
            }
            results.put(Objects.toString(record.get("instance_id")),
                    new ApprovalIdentity(person == null ? (applicant.isBlank() ? "待核实" : "待核实 (" + applicant + ")") : person.name(),
                            department == null ? "待核实" : department.name(), serial, startTime));
        }
        return results;
    }
    /** Resolved codes are suitable for a verified target contract, never inferred from names. */
    public record ApprovalCodes(String organizationCode, String applicantCode, String departmentCode) {
        public Map<String,Object> fields() {
            var result = new LinkedHashMap<String,Object>();
            if (!organizationCode.isBlank()) result.put("kingdeeOrganizationCode", organizationCode);
            if (!applicantCode.isBlank()) result.put("kingdeeApplicantCode", applicantCode);
            if (!departmentCode.isBlank()) result.put("kingdeeDepartmentCode", departmentCode);
            return result;
        }

        public List<String> missing() {
            var missing = new ArrayList<String>();
            if (organizationCode.isBlank()) missing.add("ORGANIZATION");
            if (applicantCode.isBlank()) missing.add("PERSON");
            if (departmentCode.isBlank()) missing.add("DEPARTMENT");
            return missing;
        }
    }

    @Transactional(readOnly = true)
    public ApprovalCodes resolveApproval(String userId, String openId, String targetOrganization, String departmentId) throws Exception {
        if (Objects.toString(targetOrganization, "").startsWith("MOCK-")) {
            throw new IllegalArgumentException("Test organization cannot be used in real dispatch");
        }
        return resolveApproval(current().data(), Mode.VERIFIED, userId, openId, targetOrganization, departmentId);
    }

    @Transactional(readOnly = true)
    public ApprovalCodes resolveTestApproval(String userId, String openId, String targetOrganization, String departmentId) throws Exception {
        Directory directory = current().data();
        if (directory.mode() != Mode.TEST) return new ApprovalCodes("", "", "");
        return resolveApproval(directory, Mode.TEST, userId, openId, targetOrganization, departmentId);
    }

    private ApprovalCodes resolveApproval(Directory directory, Mode mode, String userId, String openId,
                                            String targetOrganization, String departmentId) {
        Set<String> ids = new LinkedHashSet<>();
        if (userId != null && !userId.isBlank()) ids.add(userId);
        if (openId != null && !openId.isBlank()) ids.add(openId);
        String organization = Objects.toString(targetOrganization, "");
        if (mode == Mode.TEST && !organization.isBlank() && !directory.organization().kingdeeCode().equals(organization)) {
            return new ApprovalCodes("", "", "");
        }
        Person person = null;
        if (directory.mode() == mode
                && (organization.isBlank() || directory.organization().kingdeeCode().equals(organization))) {
            var matches = directory.people().stream().filter(p -> ids.contains(p.feishuId())).toList();
            if (matches.size() > 1) throw new IllegalArgumentException("Conflicting Feishu applicant IDs");
            if (!matches.isEmpty()) {
                person = matches.getFirst();
                if (organization.isBlank()) {
                    organization = lookup(directory, mode, Type.ORGANIZATION, directory.organization().feishuId(),
                            directory.organization().kingdeeCode()).orElse("");
                }
            }
        }
        if (organization.isBlank()) return new ApprovalCodes("", "", "");
        Set<String> applicantCodes = new LinkedHashSet<>();
        for (String id : ids) lookup(directory, mode, Type.PERSON, id, organization).ifPresent(applicantCodes::add);
        if (applicantCodes.size() > 1) throw new IllegalArgumentException("Conflicting Kingdee applicant mappings");
        String applicant = applicantCodes.stream().findFirst().orElse("");
        String department = Objects.toString(departmentId, "");
        if (department.isBlank() && person != null && person.kingdeeCode().equals(applicant)) {
            String departmentCode = person.departmentCode();
            department = directory.departments().stream().filter(d -> d.code().equals(departmentCode))
                    .map(Department::feishuId).findFirst().orElse("");
        }
        return new ApprovalCodes(organization, applicant,
                department.isBlank() ? "" : lookup(directory, mode, Type.DEPARTMENT, department, organization).orElse(""));
    }

    private Optional<String> lookup(Directory directory, Mode mode, Type type, String feishuId, String organizationCode) {
        if (mode == Mode.VERIFIED) return resolveVerified(type, feishuId, organizationCode);
        if (directory.mode() != Mode.TEST) return Optional.empty();
        return mappings(directory).stream()
                .filter(m -> m.type() == type && m.feishuId().equals(feishuId) && m.organizationCode().equals(organizationCode))
                .map(Mapping::kingdeeCode)
                .filter(code -> db.queryForObject("""
                        SELECT COUNT(*) FROM organization_mapping WHERE mapping_type=? AND feishu_id=?
                        AND kingdee_organization_code=? AND kingdee_code=? AND enabled=FALSE
                        """, Integer.class, type.name(), feishuId, organizationCode, code) == 1)
                .findFirst();
    }

    public record TestResult(Models.Business business, String employeeName, String employeeNo, String departmentName,
                             String feishuOrganizationId, String feishuUserId, String feishuDepartmentId,
                             ApprovalCodes codes, List<String> missing, boolean passed) {}
    public record TestReport(long revision, Mode mode, List<TestResult> results) {}

    /** Each module's applicant mapping is exercised against the current saved test directory. */
    @Transactional(readOnly = true)
    public TestReport testReport() throws Exception {
        Snapshot snapshot = current();
        Directory directory = snapshot.data();

        var results = new ArrayList<TestResult>();
        var businesses = directory.mode() == Mode.TEST
                ? List.of(Models.Business.PROCUREMENT, Models.Business.EXPENSE, Models.Business.PAYMENT, Models.Business.ASSET)
                : List.of(Models.Business.values());
        for (var business : businesses) {
            for (Person person : directory.people()) {
                Department department = directory.departments().stream()
                        .filter(d -> d.code().equals(person.departmentCode())).findFirst().orElse(null);
                // Use only the source user ID, so organization and department are matched automatically.
                var codes = resolveApproval(directory, directory.mode(), person.feishuId(), "", "", "");
                boolean passed = codes.missing().isEmpty()
                        && codes.organizationCode().equals(directory.organization().kingdeeCode())
                        && codes.applicantCode().equals(person.kingdeeCode())
                        && department != null && codes.departmentCode().equals(department.kingdeeCode());
                results.add(new TestResult(business, person.name(), person.employeeNo(), department == null ? "" : department.name(),
                        directory.organization().feishuId(), person.feishuId(), department == null ? "" : department.feishuId(),
                        codes, codes.missing(), passed));
            }
        }
        return new TestReport(snapshot.revision(), directory.mode(), List.copyOf(results));
    }

    /** Explicit test lookup for rehearsal against the managed self-defined directory. */
    public Optional<String> resolveTest(Type type, String feishuId, String organizationCode) throws Exception {
        return lookup(current().data(), Mode.TEST, type, feishuId, organizationCode);
    }

    private Snapshot read(boolean lock) throws Exception {
        var row = db.queryForMap("SELECT revision,payload FROM foundation_directory WHERE id=1" + (lock ? " FOR UPDATE" : ""));
        return new Snapshot(((Number) row.get("revision")).longValue(),
                json.readValue(row.get("payload").toString(), Directory.class));
    }

    private void insertMapping(Mapping mapping, boolean adoptExistingTest) {
        var rows = db.queryForList("""
                SELECT kingdee_code,enabled FROM organization_mapping
                WHERE mapping_type=? AND feishu_id=? AND kingdee_organization_code=?
                """, mapping.type().name(), mapping.feishuId(), mapping.organizationCode());
        if (!rows.isEmpty()) {
            var existing = rows.getFirst();
            if (adoptExistingTest && !mapping.enabled() && mapping.kingdeeCode().equals(existing.get("kingdee_code"))
                    && ("false".equalsIgnoreCase(String.valueOf(existing.get("enabled"))) || "0".equals(String.valueOf(existing.get("enabled"))))) return;
            throw new IllegalArgumentException("Mapping conflicts with existing shared data: " + mapping.feishuId());
        }
        db.update("""
            INSERT INTO organization_mapping(mapping_type,feishu_id,kingdee_organization_code,kingdee_code,enabled)
            VALUES(?,?,?,?,?)
            """, mapping.type().name(), mapping.feishuId(), mapping.organizationCode(), mapping.kingdeeCode(), mapping.enabled());
    }

    private static List<Mapping> mappings(Directory directory) {
        Organization org = directory.organization();
        boolean enabled = directory.mode() == Mode.VERIFIED;
        var result = new ArrayList<Mapping>();
        result.add(new Mapping(Type.ORGANIZATION, org.feishuId(), org.kingdeeCode(), org.kingdeeCode(), enabled));
        for (Department d : directory.departments()) {
            result.add(new Mapping(Type.DEPARTMENT, d.feishuId(), org.kingdeeCode(), d.kingdeeCode(), enabled));
        }
        for (Person p : directory.people()) {
            result.add(new Mapping(Type.PERSON, p.feishuId(), org.kingdeeCode(), p.kingdeeCode(), enabled));
        }
        return result;
    }

    private static void validate(Directory directory) {
        if (directory == null || directory.mode() == null || directory.organization() == null
                || directory.departments() == null || directory.people() == null) {
            throw new IllegalArgumentException("Mode, organization, departments and people are required");
        }
        Organization org = directory.organization();
        required(org.name(), "Organization name");
        required(org.feishuId(), "Organization Feishu ID");
        required(org.kingdeeCode(), "Organization Kingdee code");
        Set<String> departmentCodes = new HashSet<>();
        Set<String> employeeNumbers = new HashSet<>();
        for (Department department : directory.departments()) {
            if (department == null) throw new IllegalArgumentException("Empty department");
            required(department.name(), "Department name");
            unique(departmentCodes, department.code(), "Department code");
            required(department.feishuId(), "Department Feishu ID");
            required(department.kingdeeCode(), "Department Kingdee code");
        }
        for (Person person : directory.people()) {
            if (person == null) throw new IllegalArgumentException("Empty person");
            required(person.name(), "Person name");
            unique(employeeNumbers, person.employeeNo(), "Employee number");
            if (!(directory.mode() == Mode.VERIFIED && Objects.toString(person.departmentCode(), "").isBlank())
                    && !departmentCodes.contains(person.departmentCode())) {
                throw new IllegalArgumentException("Unknown department for employee " + person.employeeNo());
            }
            required(person.feishuId(), "Person Feishu ID");
            required(person.kingdeeCode(), "Person Kingdee code");
        }
        Map<Type, Set<String>> sourceIds = new EnumMap<>(Type.class);
        Map<Type, Set<String>> targetCodes = new EnumMap<>(Type.class);
        for (Mapping mapping : mappings(directory)) {
            unique(sourceIds.computeIfAbsent(mapping.type(), key -> new HashSet<>()), mapping.feishuId(), "Feishu ID");
            unique(targetCodes.computeIfAbsent(mapping.type(), key -> new HashSet<>()), mapping.kingdeeCode(), "Kingdee code");
            if (mapping.enabled() && (mapping.feishuId().startsWith("MOCK-") || mapping.kingdeeCode().startsWith("MOCK-"))) {
                throw new IllegalArgumentException("Verified mappings cannot contain MOCK codes");
            }
        }
    }

    private static void required(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.strip()) || value.length() > 128) {
            throw new IllegalArgumentException(field + " must contain 1 to 128 characters without surrounding spaces");
        }
    }

    private static void unique(Set<String> values, String value, String field) {
        required(value, field);
        if (!values.add(value)) throw new IllegalArgumentException("Duplicate " + field + ": " + value);
    }
}
