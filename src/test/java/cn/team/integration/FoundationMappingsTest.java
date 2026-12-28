package cn.team.integration;

import java.util.ConcurrentModificationException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:foundation;MODE=MySQL;DB_CLOSE_DELAY=-1")
class FoundationMappingsTest {
    @Autowired FoundationMappings mappings;
    @Autowired JdbcTemplate db;

    @Test
    @org.springframework.transaction.annotation.Transactional
    void approvalTimeComesFromTheSourceNotTheLastSync() throws Exception {
        db.update("""
                INSERT INTO approval_record(instance_id,business_type,applicant_id,approval_status,raw_payload)
                VALUES ('with-time','EXPENSE','user','APPROVED','{"start_time":"1797766006664"}'),
                       ('legacy','PAYMENT','user','APPROVED','{}')
                """);
        var identities = mappings.approvalIdentities();
        assertEquals("1797766006664", identities.get("with-time").startTime());
        assertEquals("", identities.get("legacy").startTime());
    }

    @Test
    void seedReplaceValidateAndKeepUnrelatedMappings() throws Exception {
        var previous = mappings.current();
                assertEquals(3, previous.data().people().size());
        var report = mappings.testReport();
        assertEquals(12, report.results().size());
        assertTrue(report.results().stream().allMatch(FoundationMappings.TestResult::passed));
        assertEquals(4, report.results().stream().map(FoundationMappings.TestResult::business).distinct().count());
        assertEquals(new FoundationMappings.ApprovalCodes("MOCK-KD-ORG-001", "MOCK-KD-EMP-001", "MOCK-KD-DEPT-001"),
                mappings.resolveTestApproval("MOCK-FS-USER-001", "", "", ""));
        assertEquals(3, mappings.resolveTestApproval("unknown", "", "", "").missing().size());
        assertEquals(3, mappings.resolveApproval("MOCK-FS-USER-001", "", "", "").missing().size());
        String org = previous.data().organization().kingdeeCode();
        assertEquals("MOCK-KD-EMP-001", mappings.resolveTest(FoundationMappings.Type.PERSON, "MOCK-FS-USER-001", org).orElseThrow());
        assertTrue(mappings.resolveVerified(FoundationMappings.Type.PERSON, "MOCK-FS-USER-001", org).isEmpty());
        db.update("INSERT INTO organization_mapping(mapping_type,feishu_id,kingdee_organization_code,kingdee_code,enabled) VALUES('PERSON','unrelated','other-org','other-code',TRUE)");
        var person = new FoundationMappings.Person("Test name", "E1", "D1", "real-user", "real-employee");
        var directory = new FoundationMappings.Directory(FoundationMappings.Mode.VERIFIED,
                new FoundationMappings.Organization("Test organization", "real-org", "erp-org"),
                List.of(new FoundationMappings.Department("Test department", "D1", "real-dept", "erp-dept")),
                List.of(person));
        var invalid = new FoundationMappings.Directory(directory.mode(), directory.organization(), List.of(), directory.people());
        assertThrows(IllegalArgumentException.class, () -> mappings.replace(new FoundationMappings.Snapshot(previous.revision(), invalid)));
        assertEquals(previous, mappings.current());
        var next = mappings.replace(new FoundationMappings.Snapshot(previous.revision(), directory));
        assertEquals(previous.revision() + 1, next.revision());
        assertEquals(6, mappings.testReport().results().size());
        assertTrue(mappings.testReport().results().stream().allMatch(FoundationMappings.TestResult::passed));
        assertEquals(new FoundationMappings.ApprovalCodes("erp-org", "real-employee", "erp-dept"),
                mappings.resolveApproval("", "real-user", "", ""));
        assertEquals("real-employee", mappings.resolveVerified(FoundationMappings.Type.PERSON, "real-user", "erp-org").orElseThrow());
        assertTrue(mappings.resolveTest(FoundationMappings.Type.PERSON, "MOCK-FS-USER-001", org).isEmpty());
        assertEquals("other-code", mappings.resolveVerified(FoundationMappings.Type.PERSON, "unrelated", "other-org").orElseThrow());
        assertThrows(ConcurrentModificationException.class, () -> mappings.replace(previous));
        assertEquals(next, mappings.current());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE target_type='FOUNDATION_DIRECTORY'", Integer.class));
        var partial = new FoundationMappings.Directory(FoundationMappings.Mode.VERIFIED, directory.organization(), List.of(),
                List.of(new FoundationMappings.Person("Test name", "E1", "", "real-user", "real-employee")));
        mappings.replace(new FoundationMappings.Snapshot(next.revision(), partial));
        assertEquals(List.of("DEPARTMENT"), mappings.resolveApproval("real-user","","","").missing());
    }
}
