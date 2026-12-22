package cn.team.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:d-module-api-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.mode=always"
})
@AutoConfigureMockMvc
class DModuleApiHttpTest {
    @Autowired
    MockMvc mvc;

    @Test
    void exposesBudgetCatalogAndCheckOverHttp() throws Exception {
        mvc.perform(get("/api/delivery/d/budget/balances"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mock").value(true))
                .andExpect(jsonPath("$.entries.length()").value(3))
                .andExpect(jsonPath("$.entries[2].expenseItemCode").value("TRAVEL"))
                .andExpect(jsonPath("$.entries[2].availableAmount").value(3000));

        mvc.perform(post("/api/delivery/d/budget/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationCode":"ORG001","departmentCode":"DEPT001",
                                 "budgetYear":"2026","period":"2026-12","expenseItemCode":"TRAVEL",
                                 "requestedAmount":3001,"currency":"CNY"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.shortfall").value(1))
                .andExpect(jsonPath("$.message").value("预算余额不足，请申请预算调剂"));
    }

    @Test
    void exposesAssetVisibilityAndRejectsMissingDepartment() throws Exception {
        mvc.perform(post("/api/delivery/d/assets/visible")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requesterDepartmentCode\":\"DEPT001\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mock").value(true))
                .andExpect(jsonPath("$.cards.length()").value(4));

        mvc.perform(post("/api/delivery/d/assets/visible")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requesterDepartmentCode\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }
}
