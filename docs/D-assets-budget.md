# D 模块：固定资产与预算

本模块负责固定资产领用、变更、处置，以及预算查询、联动校验、预算余额同步和字段映射。已支持甲方 2026-12-15 资料来源中的飞书固定资产申请字段（“申请类型”和“明细”多行）；金蝶侧目标单据已确认：领用 → 资产申请单、转移 → 资产变更单、处置 → 清理申请单（2026-12-18），FormId 和接口字段仍待提供；资产查询和预算数据当前使用 Mock 接口。

本分支只新增 `business/assets` 下的业务代码、测试和样例，没有修改公共集成层的代码；另有一个测试用于验证 `ApprovalSync.receive` 与 D 模块映射的接入方式。

## 1. 固定资产审批映射

入口：`AssetsService.mapDocument(Approval)`，可直接作为 `ApprovalSync.receive` 的映射函数（`assetsService::mapDocument`）。

支持 `businessType=ASSET` 的三类申请。`actionType` 不区分大小写，也接受飞书表单中的 `申请类型` 中文值：`领用`、`转移`（兼容 `变更`）、`处置`。

| actionType | 必填字段 | 金蝶目标单据（FormId 仍为模拟占位） |
| --- | --- | --- |
| `REQUISITION`（领用） | `assetName` 或 `assetCode`；`quantity` 为正整数 | 资产申请单（占位 `ASSET_REQUISITION`） |
| `CHANGE`（转移/变更） | 有效 `assetCode` 或可唯一匹配的 `assetName`；`changeReason`；实际表单字段 `转入部门`、`新责任人`、`存放地点`，或兼容旧 Mock 的非空 `changes` | 资产变更单（占位 `ASSET_CHANGE`） |
| `DISPOSAL`（处置） | 有效 `assetCode` 或可唯一匹配的 `assetName`；实际表单字段 `存放地点`，或兼容旧 Mock 的 `disposalMethod`+`disposalReason` | 清理申请单（占位 `ASSET_DISPOSAL`） |

补充约定：

- 为兼容现有 `examples/approvals.json` 中的 ASSET 样例，缺少 `actionType` 时按 `REQUISITION` 处理。
- 输出沿用原审批字段，并将 `actionType` 统一为大写；`lines` 中放入每行资产信息（`assetCode`、`assetName`、`cardNumber`、`model`、`quantity`、`expectedUseTime`、`useDepartment`、`responsiblePerson`，有值才放）。转移/处置通过资产卡片解析后会把 `assetCode`/`cardNumber` 补入行数据。
- `DocumentTarget.formId` 目前仍是模拟占位，`billTypeCode` 留空；目标单据已确认，实际 FormId 待金蝶测试账套提供后替换。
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
- 测试表单的 `资产编码` 不是必填项：领用仍只要求 `assetName`/`assetCode` 至少有一个；转移和处置必须能用有效资产编码找到卡片，或在缺编码时按当前 Mock 资产数据按名称（+型号）唯一匹配。找不到或匹配到多张卡片都会抛出 `IllegalArgumentException` 并提示补充有效资产编码。
- `line` 中的 `model`、`expectedUseTime`、`useDepartment`、`responsiblePerson` 原样传递，不强制转换类型。
- “明细”中的名称/部门/责任人字段目前只支持中文标签和上述英文字段名；如果实际 Feishu API 使用控件 ID，需要 A 提供样例后补充映射。
- 2026-12-16 已从测试表单确认：选择“转移”时新增 `变更原因`、`转入部门`、`新责任人`、`存放地点`；选择“处置”时新增 `存放地点`；`领用` 没有额外条件字段。

### 金蝶目标单据（2026-12-18 确认）

- 领用 → 资产申请单；
- 转移 → 资产变更单；
- 处置 → 清理申请单。

测试环境已观察到：资产变更单支持把 `使用部门`、`使用人`、`存放地点` 作为变更项目，并显示变更前/变更后列。仍待甲方/A 提供三张单据的实际 FormId、接口字段文档、多行资产的处理规则、变更前值来源以及测试账号权限/样单。

### 资产卡片查询与唯一匹配（2026-12-19，Mock）

- `AssetCardQueryService.findVisible(AssetCardQuery, requesterDepartmentCode)`：供飞书填单选择资产使用的模拟查询。
  - 按资产编码、关键字（编码/名称/型号）、资产类别、组织、使用状态筛选；
  - 可见范围：调用人所在部门的资产 + 仓库在库且没有责任人的资产；其他部门已分配资产不可见；
  - 返回字段：资产编码、卡片编号、资产名称、型号、资产类别、组织、使用部门、责任人、存放地点、使用状态、是否在库。
- `AssetCardQueryService.findUniqueExistingAsset(assetCode, assetName, model)`：转移/处置映射校验。优先按资产编码查找；没有编码时按名称（可加型号）唯一匹配；编码不存在、名称找不到或不唯一时失败并提示补充资产编码。
- 当前 Mock 数据由 `MockAssetCardReader` 提供，真实金蝶资产卡片读取适配器仍待接入。调用人部门应由公共层根据飞书用户/部门映射传入。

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

### 预算余额同步（2026-12-19，Mock）

- `BudgetBalanceCatalog.list()` 返回全部预算维度及余额；`MockBudgetBalanceReader` 同时实现了该接口。
- `BudgetBalanceSyncService.sync()` 读取全部预算余额，并调用 `FeishuBudgetOptions.upsertBudgetBalances(...)`。
- 当前 Mock 写入实现为 `MockFeishuBudgetOptions`，按预算维度覆盖更新，重复同步不会产生重复记录。
- 真实飞书写入适配器、定时任务及同步频率待 A/甲方确认；本分支提供按需调用的业务服务和 Mock 写入接口。
- 按 2026-12-14 的 D 需求 v1.0，本期暂不做预算占用、释放和预算调剂审批流程；冻结/核销等后续需求等甲方确认后再实现。

## 3. 需要 A 接入的公共点

### 固定资产

当前公共 Mock 入口 `MockApprovalEvents` 只映射 EXPENSE，ASSET 仍返回 `AWAITING_MODULE`。接入时，在审批已通过且需要建单的情况下，对 `Business.ASSET` 使用 `assetsService.mapDocument(approval)`（或把同一个函数交给 `ApprovalSync.receive`），预期返回带目标表单和资产明细行的 `DocumentRequest`，公共层保存后状态为 `SAVED`。

接入后 `examples/verify_sync.py` 中 ASSET 的预期需要从 `AWAITING_MODULE` 调整为 `SAVED`，并建议增加领用/变更/处置和重复推送样例。

飞书填单选择资产时，公共层需要按当前飞书用户映射出部门编码，调用 `AssetCardQueryService.findVisible(query, requesterDepartmentCode)` 返回选项；不能在返回结果中暴露其他部门的已分配资产。

### 预算

预算校验发生在飞书填单/提交前，不属于“审批通过后建单”。需要公共层确认：

- 对外入口：是独立 HTTP 接口，还是由 B/C 的业务接口在提交前调用；
- 调用时点：填单/提交前；
- 输入：`BudgetQuery` 各维度 + `requestedAmount` + `currency`；
- 输出：`BudgetCheckResult`（`allowed`、`requestedAmount`、`availableAmount`、`shortfall`、`message`）；
- 异常样例：缺少预算维度/金额、未找到预算、币种不一致、预算不足。

B/C 可以直接注入 `BudgetService` 调用 `check(BudgetQuery, amount, currency)`；如果由飞书侧发起，需要 A 提供对应的接收接口。真实金蝶预算余额查询适配器需实现 `BudgetBalanceReader`。

预算余额同步接口由公共层决定触发方式（定时或按需）：调用 `BudgetBalanceSyncService.sync()`，并由飞书侧实现 `FeishuBudgetOptions`，或者复用 `MockFeishuBudgetOptions` 的模拟数据。当前本分支只提供 Mock 端口和业务服务，未直接写飞书。

### 其他

- 本分支在 `pom.xml` 增加了 `spring-boot-starter-test`（`test` scope），用于单元测试。如团队有统一测试依赖安排，可在合并时调整。
- 需要 A 确认的真实字段：飞书审批数据进入 `Approval.fields` 时字段键是中文标签、控件 ID 还是统一英文键；需提供一份固定资产申请的脱敏原始样单。
- 需要甲方/A 提供的内容：资产申请单、资产变更单、清理申请单的 FormId 和接口字段文档；飞书 `存放地点`、`转入部门`、`新责任人` 等字段到金蝶的实际映射；预算维度、预算年度/期间格式、币种及金额口径。

## 4. 测试

```powershell
mvn test
```

当前包含 `AssetsServiceTest`、`AssetCardQueryServiceTest`、`BudgetServiceTest`、`BudgetBalanceSyncServiceTest` 和 `AssetsIntegrationTest`，共 25 个测试。覆盖旧样例兼容、飞书中文表单字段与多行明细、中文申请类型别名（含“转移”）、转移/处置条件字段、资产编码/名称唯一匹配与歧义拒绝、资产可见范围筛选、非法字段、预算通过/不足/未找到/币种不一致、部门+费用项目维度、Mock 预算数据和预算同步，以及把 `assetsService::mapDocument` 传给 `ApprovalSync.receive` 后的建单与重复推送查回。

尚未实现：真实金蝶资产卡片/预算查询适配器、真实金蝶资产单据接口及 FormId、真实飞书写入和定时同步、项目预算工作单元管理。这些需要公共读取契约和甲方字段资料后继续。

## A 集成联调补充（2026-12-20）

已通过飞书审批后台及实际定义 API 核对固定资产模板 definitionCode 为 E111E742-A4C4-43AB-907D-75857CE6A925，并在测试飞书应用订阅；虚拟机飞书长连接已建立。真实控件及选项元数据见 [asset-template-fields.json](../examples/asset-template-fields.json)，其中数量为 input 字符串控件、明细为 fieldList、型号为关联多维表格的 radioV2、部门及责任人为对象/人员控件。模板定义可直接用于下一步编写控件 ID 解析。历史实例查询返回零条，创建测试实例的部门映射失败（需实际 open_department_id），所以还没有真实实例 form 或实际回调样例。所有原始详情仅存测试虚拟机。
