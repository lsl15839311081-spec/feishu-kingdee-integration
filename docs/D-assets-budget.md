# D 模块：固定资产与预算

本模块负责固定资产领用、变更、处置，以及预算查询、联动校验和字段映射。当前使用的是模拟字段和模拟预算数据，真实飞书表单字段、金蝶 AI 星空单据标识待甲方联调资料确认后再替换。

本分支只新增 `business/assets` 下的业务代码、测试和样例，没有修改公共集成层的代码；另有一个测试用于验证 `ApprovalSync.receive` 与 D 模块映射的接入方式。

## 1. 固定资产审批映射

入口：`AssetsService.mapDocument(Approval)`，可直接作为 `ApprovalSync.receive` 的映射函数（`assetsService::mapDocument`）。

支持 `businessType=ASSET` 的三类申请，`actionType` 不区分大小写：

| actionType | 必填字段 | 映射目标（模拟占位） |
| --- | --- | --- |
| `REQUISITION`（领用） | `assetName` 或 `assetCode`；`quantity` 为正整数 | `ASSET_REQUISITION` |
| `CHANGE`（变更） | `assetCode`、`changeReason`、非空 `changes`；`assetName` 可选 | `ASSET_CHANGE` |
| `DISPOSAL`（处置） | `assetCode`、`disposalMethod`、`disposalReason`；`assetName` 可选 | `ASSET_DISPOSAL` |

补充约定：

- 为兼容现有 `examples/approvals.json` 中的 ASSET 样例，缺少 `actionType` 时按 `REQUISITION` 处理。
- 输出沿用原审批字段，并将 `actionType` 统一为大写；`lines` 中放入一行资产信息（`assetCode`、`assetName`、`quantity`，有值才放）。
- `DocumentTarget.formId` 目前是模拟占位，`billTypeCode` 留空，需以金蝶测试账套实际表单标识为准。
- 校验失败抛出 `IllegalArgumentException`；非 ASSET 类型（包括 BUDGET）返回 `null`。
- 样例见 `examples/d-assets-budget-samples.json`。

## 2. 预算查询与校验

入口：`BudgetService`。

- `find(BudgetQuery)`：查询预算余额。
- `check(BudgetQuery, requestedAmount, currency)`：按维度查询并校验金额，供 B/C 的预算校验调用。
- `check(Approval)`：解析 BUDGET 模拟审批字段（`projectCode` 或 `expenseItemCode`、`requestedAmount`、`currency`，以及可选的预算维度）。

余额口径：`可用余额 = 预算数 - 已占用 - 已发生`。`requestedAmount <= 可用余额` 时通过；否则返回不足金额和“预算余额不足，请申请预算调剂”。未找到预算、币种不一致时均不通过。

`BudgetQuery` 目前包含 `organizationCode`、`departmentCode`、`budgetYear`、`period`、`expenseItemCode`、`projectCode`，未使用的维度传 `null`。

`integration.mode=mock` 时由 `MockBudgetBalanceReader` 提供以下模拟数据：

| 维度 | 预算数 | 已占用 | 已发生 | 可用余额 |
| --- | ---: | ---: | ---: | ---: |
| `projectCode=PRJ001` | 10000 | 2000 | 0 | 8000 |
| `projectCode=PRJ002` | 1000 | 0 | 0 | 1000 |
| `ORG001 / DEPT001 / 2026 / 2026-12 / TRAVEL` | 5000 | 1200 | 800 | 3000 |

预算校验不会创建金蝶单据，因此 `AssetsService.mapDocument` 对 BUDGET 返回 `null`。BUDGET 的模拟审批可用 `BudgetService.check(Approval)` 校验；`examples/d-assets-budget-samples.json` 提供通过和不足两组样例。

## 3. 需要 A 接入的公共点

### 固定资产

当前公共 Mock 入口 `MockApprovalEvents` 只映射 EXPENSE，ASSET 仍返回 `AWAITING_MODULE`。接入时，在审批已通过且需要建单的情况下，对 `Business.ASSET` 使用 `assetsService.mapDocument(approval)`（或把同一个函数交给 `ApprovalSync.receive`），预期返回带目标表单和资产明细行的 `DocumentRequest`，公共层保存后状态为 `SAVED`。

接入后 `examples/verify_sync.py` 中 ASSET 的预期需要从 `AWAITING_MODULE` 调整为 `SAVED`，并建议增加领用/变更/处置和重复推送样例。

### 预算

预算校验发生在飞书填单/提交前，不属于“审批通过后建单”。需要公共层确认：

- 对外入口：是独立 HTTP 接口，还是由 B/C 的业务接口在提交前调用；
- 调用时点：填单/提交前；
- 输入：`BudgetQuery` 各维度 + `requestedAmount` + `currency`；
- 输出：`BudgetCheckResult`（`allowed`、`requestedAmount`、`availableAmount`、`shortfall`、`message`）；
- 异常样例：缺少预算维度/金额、未找到预算、币种不一致、预算不足。

B/C 可以直接注入 `BudgetService` 调用 `check(BudgetQuery, amount, currency)`；如果由飞书侧发起，需要 A 提供对应的接收接口。真实金蝶预算余额查询适配器需实现 `BudgetBalanceReader`。

### 其他

- 本分支在 `pom.xml` 增加了 `spring-boot-starter-test`（`test` scope），用于单元测试。如团队有统一测试依赖安排，可在合并时调整。
- 需要甲方确认的真实字段：固定资产 `FormId`/单据子类型、资产编码/名称字段、变更内容结构、处置方式字典；预算维度、预算年度/期间格式、币种及金额口径。当前代码中的字段名均为模拟样例字段。

## 4. 测试

```powershell
mvn test
```

当前包含 `AssetsServiceTest`、`BudgetServiceTest` 和 `AssetsIntegrationTest`，覆盖领用兼容样例、变更/处置映射、非法字段、预算通过/不足/未找到/币种不一致、BUDGET 审批字段解析、Mock 预算数据，以及把 `assetsService::mapDocument` 传给 `ApprovalSync.receive` 后的建单与重复推送查回。

尚未实现：飞书填单时资产卡片查询/选择、真实金蝶接口调用、预算余额同步到飞书、项目预算工作单元管理。这些需要公共读取契约和甲方字段资料后继续。
