package cn.team.integration.business.assets;

/** Budget dimensions used to find a budget balance. Unused dimensions are null. */
public record BudgetQuery(String organizationCode, String departmentCode, String budgetYear,
                          String period, String expenseItemCode, String projectCode) {}
