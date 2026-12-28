package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.assertj.core.api.Assertions.assertThat;

public class PurchaseListTest {
    // H2 in MySQL mode does not provide the two JSON functions in the list projection.
    public static String extract(String json, String path) throws Exception {
        return new ObjectMapper().readTree(json).path(path.substring(2)).asText();
    }

    public static String unquote(String text) {
        return text;
    }

    @Test
    void searchableSummaryIncludesOlderLinksWithoutExposingMappingPayloads() {
        var database = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName("purchase-list;MODE=MySQL").addScript("schema-base.sql").build();
        try {
            var db = new JdbcTemplate(database);
            db.execute("CREATE ALIAS JSON_EXTRACT FOR 'cn.team.integration.PurchaseListTest.extract'");
            db.execute("CREATE ALIAS JSON_UNQUOTE FOR 'cn.team.integration.PurchaseListTest.unquote'");
            db.update("""
                INSERT INTO approval_record(instance_id,business_type,applicant_id,approval_status,raw_payload)
                SELECT CONCAT('i',x),'PROCUREMENT','applicant','APPROVED',CONCAT('{"serial_number":"',x,'"}')
                FROM SYSTEM_RANGE(1,101)
                """);
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no)
                SELECT instance_id,'ORG','pm_purapplybill',CONCAT('KD-',instance_id) FROM approval_record
                """);
            db.update("""
                INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,request_payload)
                SELECT CONCAT('task',x),CONCAT('i',x),'REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','payload'
                FROM SYSTEM_RANGE(1,101) ORDER BY x
                """);
            var api = new DeliveryApi(db, null, null);
            var summary = api.purchases(true);
            assertThat(summary).hasSize(101).allMatch(row -> row.mapping() == null);
            assertThat(summary.getLast().serialNo()).isEqualTo("1");
            assertThat(summary.getLast().documentNo()).isEqualTo("KD-i1");
            assertThat(api.purchases(false)).hasSize(100).allMatch(row -> "payload".equals(row.mapping()));
        } finally {
            database.shutdown();
        }
    }
}
