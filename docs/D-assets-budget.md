# D 模块：固定资产与预算

本模块负责固定资产领用、变更、处置，以及预算查询、联动校验和字段映射。已支持甲方 2026-12-15 资料来源中的飞书固定资产申请字段（“申请类型”和“明细”多行）；金蝶侧固定资产单据仍待确认（甲方文档标注“需要探讨一下”），预算数据仍为模拟数据。

本分支只新增 `business/assets` 下的业务代码、测试和样例，没有修改公共集成层的代码；另有一个测试用于验证 `ApprovalSync.receive` 与 D 模块映射的接入方式。

## 1. 固定资产审批映射

入口：`AssetsService.mapDocument(Approval)`，可直接作为 `ApprovalSync.receive` 的映射函数（`assetsService::mapDocument`）。

支持 `businessType=ASSET` 的三类申请。`actionType` 不区分大小写，也接受飞书表单中的 `申请类型` 中文值：`领用`、`转移`（兼容 `变更`）、`处置`。

| actionType | 必填字段 | 映射目标（模拟占位） |
| --- | --- | --- |
| `REQUISITION`（领用） | `assetName` 或 `assetCode`；`quantity` 为正整数 | `ASSET_REQUISITION` |
| `CHANGE`（转移/变更） | `assetName` 或 `assetCode`；`changeReason`；实际表单字段 `转入部门`、`新责任人`、`存放地点`，或兼容旧 Mock 的非空 `changes` | `ASSET_CHANGE` |
| `DISPOSAL`（处置） | `assetName` 或 `assetCode`；实际表单字段 `存放地点`，或兼容旧 Mock 的 `disposalMethod`+`disposalReason` | `ASSET_DISPOSAL` |

补充约定：

- 为兼容现有 `examples/approvals.json` 中的 ASSET 样例，缺少 `actionType` 时按 `REQUISITION` 处理。
- 输出沿用原审批字段，并将 `actionType` 统一为大写；`lines` 中放入每行资产信息（`assetCode`、`assetName`、`model`、`quantity`、`expectedUseTime`、`useDepartment`、`responsiblePerson`，有值才放）。
- `DocumentTarget.formId` 目前是模拟占位，`billTypeCode` 留空，需以金蝶测试账套实际表单标识为准。
- 校验失败抛出 `IllegalArgumentException`；非 ASSET 类型（包括 BUDGET）返回 `null`。
- 样例见 `examples/d-assets-budget-samples.json`。

### 飞书实际表单字段兼容（2026-12-15）

甲方提供的固定资产申请截图中，表单包含“申请类型*、必要性说明*、明细（可多行）、是否需要相关人员审批*”：

| 飞书字段 | 支持的值/别名 | 输出字段 |
| --- | --- | --- |
| 申请类型 | `领用` / `转移` / `处置`（兼容 `变更`），或 `REQUISITION` / `CHANGE` / `DISPOSAL` | `actionType` |
| 明细 | 数组；每行支持 `资产编码`、`资产名称`、`型号`/`设备型号`、`数量`、`预计使用时间`、`使用部门`、`责任人` | `lines` |
| 明细（英文字段样例） | `资产编码`=`assetCode`、`资产名称`=`assetName`、`型号`=`model`、`数量`=`quantity`、`预计使用时间`=`expectedUseTime`、`使用部门`=`useDepartment`、`责任人`=`responsiblePerson` | 同上 |
| 转移附加字段 | `变更原因`、`转入部门`、`新责任人`、`存放地点`（测试表单均为必填）；旧 Mock 的 `changes` 仍兼容 | 保留在 `fields` |
| 处置附加字段 | 测试表单为 `存放地点`（必填）；旧 Mock 的 `处置方式`/`处置原因` 仍兼容；未提供原因时用 `必要性说明` 兜底 | 保留在 `fields` |

兼容说明：

- 仍兼容 `examples/approvals.json` 中无 `actionType`、无“明细”的旧 ASSET 样例；无 `actionType` 时按 `REQUISITION` 处理。
- 测试表单的 `资产编码` 不是必填项，代码对三种申请只要求 `assetName`/`assetCode` 至少有一个；`assetName`、`型号`、`数量`、`预计使用时间`、`使用部门` 在飞书表单内仍由表单自身校验。
- `line` 中的 `model`、`expectedUseTime`、`useDepartment`、`responsiblePerson` 原样传递，不强制转换类型。
- “明细”中的名称/部门/责任人字段目前只支持中文标签和上述英文字段名；如果实际 Feishu API 使用控件 ID，需要 A 提供样例后补充映射。
- 2026-12-16 已从测试表单确认：选择“转移”时新增 `变更原因`、`转入部门`、`新责任人`、`存放地点`；选择“处置”时新增 `存放地点`；`领用` 没有额外条件字段。

## 2. 预算查询与校验

入口：`BudgetService`。

- `find(BudgetQuery)`：查询预算余额。
- `check(BudgetQuery, requestedAmount, currency)`：按维度查询并校验金额，供 B/C 的预算校验调用。
- `check(Approval)`：解析 BUDGET 模拟审批字段（`projectCode` 或 `expenseItemCode`、`requestedAmount`、`currency`，以及可选的预算维度）。

余额口径：`可用余额 = 预算数 - 已占用 - 已发生`。`requestedAmount <= 可用余额` 时通过；否则返回不足金额和“预算余额不足，请申请预算调剂”。未找到预算、币种不一致时均不通过。

`BudgetQuery` 目前包含 `organizationCode`、`departmentCode`、`budgetYear`、`period`、`expenseItemCode`、`projectCode`，未使用的维度传 `null`。甲方资料明确预算要与各部门挂钩、用“费用项目”识别结余；`departmentCode` + `expenseItemCode` 是后续真实预算校验的主维度，当前 Mock 数据同时保留了项目预算样例以兼容 BCD 交接包。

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
- 需要 A 确认的真实字段：飞书审批数据进入 `Approval.fields` 时字段键是中文标签、控件 ID 还是统一英文键；需提供一份固定资产申请的脱敏原始样单。
- 需要甲方确认的真实字段：固定资产 `FormId`/单据子类型，以及 `存放地点`、`转入部门`、`新责任人` 等字段在金蝶中的映射；预算维度、预算年度/期间格式、币种及金额口径。

## 4. 测试

```powershell
mvn test
```

当前包含 `AssetsServiceTest`、`BudgetServiceTest` 和 `AssetsIntegrationTest`，覆盖旧样例兼容、飞书中文表单字段与多行明细、中文申请类型别名（含“转移”）、转移/处置条件字段、非法字段、预算通过/不足/未找到/币种不一致、BUDGET 审批字段解析、Mock 预算数据，以及把 `assetsService::mapDocument` 传给 `ApprovalSync.receive` 后的建单与重复推送查回。

尚未实现：飞书填单时资产卡片查询/选择、真实金蝶接口调用、预算余额同步到飞书、项目预算工作单元管理。这些需要公共读取契约和甲方字段资料后继续。
