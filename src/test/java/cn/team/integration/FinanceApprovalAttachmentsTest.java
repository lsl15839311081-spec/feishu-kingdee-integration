package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FinanceApprovalAttachmentsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void selectsInvoiceAttachmentsFromConfiguredDetailControls() throws Exception {
        var form = json.readTree("""
                [{"id":"unrelated","type":"attachment","value":"https://other.example/file"},
                 {"id":"table","type":"fieldList","value":[[
                    {"id":"invoice","type":"attachmentV2","value":["https://files.example/invoice?signature=test"]}
                 ]]}]
                """);
        assertEquals(List.of(URI.create("https://files.example/invoice?signature=test")),
                FinanceApprovalAttachments.links(form, Set.of("invoice"), Set.of("files.example")));
        assertThrows(IllegalArgumentException.class,
                () -> FinanceApprovalAttachments.links(form, Set.of("invoice"), Set.of("other.example")));
    }
}
