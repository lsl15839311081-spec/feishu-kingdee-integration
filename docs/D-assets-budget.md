# D 模块：固定资产与预算

本模块负责固定资产领用、变更、处置，以及预算查询、联动校验、预算余额同步和字段映射。已支持甲方 2026-12-15 资料来源中的飞书固定资产申请字段（“申请类型”和“明细”多行），并按 2026-12-20 的真实模板控件 ID 增加了飞书表单解析适配（已用真实脱敏回调/详情样例核对）；金蝶侧目标单据已确认：领用 → 资产申请单、转移 → 资产变更单、处置 → 清理申请单（2026-12-18），FormId 和接口字段仍待提供；资产查询和预算数据当前使用 Mock 接口。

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
- 固定资产测试模板的真实控件 ID 已通过 A 提供的模板定义确认，`FeishuAssetFormAdapter` 负责把控件 ID 转为上述兼容字段；已收到领用类型的真实脱敏回调/实例详情样例并完成解析校验，转移/处置真实样例待补充。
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

### 真实飞书固定资产表单控件适配（2026-12-20）

- 新增 `FeishuAssetFormAdapter`，控件 ID 取自 `examples/asset-template-fields.json`（模板编码 `E111E742-A4C4-43AB-907D-75857CE6A925`）。
- 解析顶层控件：`申请类型`、`必要性说明`、`变更原因`、`转入部门`、`新责任人`、`存放地点`、`是否需要相关人员审批`；解析 `明细` 中的资产编码、名称、型号、备注(型号)、数量、预计使用时间、使用部门、责任人、备注。
- 输出 `Approval.fields` 使用规范化键（如 `actionType`、`necessity`、`changeReason`、`transferInDepartment`、`newResponsiblePerson`、`storageLocation`、`assets`）；支持 `form` 为数组或 JSON 字符串，并兼容直接传入实例详情或含 `event`/`details` 包装的回调对象。
- `AssetsService` 会保留行数据中的 `modelRemark`、`remark`；真实模板要求 `申请类型` 必须存在且为文本。
- 合成样例见 `examples/feishu_asset.json`（覆盖完整字段和多行结构）；另将用户提供的真实脱敏回调/实例详情样例保存为 `examples/feishu_asset_callback.json`（领用场景）。该真实样例的“数量”值被脱敏成“测试文本”，只用于结构解析验证；执行金额/数量校验时需传入实际数字。
- 真实领用样例中仅包含实际出现的控件（没有资产编码、型号备注、备注，也没有转移附加字段），适配器按实际控件存在情况输出，缺失的其他动作字段不在输出中。

## 2. 预算查询与校验

按飞书用户部门限定范围的新增预算查询入口，见 [预算查询门户](budget-query-portal.md)。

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

主分支已通过 `MockApprovalEvents` 将 `Business.ASSET` 交给 `assetsService.mapDocument`，`MockDashboardApi` 提供 `/mock/dashboard/assets/query` 和 `/mock/dashboard/budget/sync` 测试入口；`examples/verify_sync.py` 的 ASSET 样例已按 `SAVED` 校验。真实固定资产单据的目标 FormId、请求体和字段映射仍需接入金蝶测试账套验证。

飞书填单选择资产时，公共层需要按当前飞书用户映射出部门编码，调用 `AssetCardQueryService.findVisible(query, requesterDepartmentCode)` 返回选项；不能在返回结果中暴露其他部门的已分配资产。当前 MockDashboard 的资产查询使用 Mock 数据，真实飞书填单查询接口待接入。

### 预算

预算校验发生在飞书填单/提交前，不属于“审批通过后建单”。需要公共层确认：

- 对外入口：是独立 HTTP 接口，还是由 B/C 的业务接口在提交前调用；
- 调用时点：填单/提交前；
- 输入：`BudgetQuery` 各维度 + `requestedAmount` + `currency`；
- 输出：`BudgetCheckResult`（`allowed`、`requestedAmount`、`availableAmount`、`shortfall`、`message`）；
- 异常样例：缺少预算维度/金额、未找到预算、币种不一致、预算不足。

B/C 可以直接注入 `BudgetService` 调用 `check(BudgetQuery, amount, currency)`；如果由飞书侧发起，需要 A 提供对应的接收接口。真实金蝶预算余额查询适配器需实现 `BudgetBalanceReader`。

预算余额同步接口由公共层决定触发方式（定时或按需）：调用 `BudgetBalanceSyncService.sync()`，并由飞书侧实现 `FeishuBudgetOptions`，或者复用 `MockFeishuBudgetOptions` 的模拟数据。`MockDashboardApi` 当前已提供 `/mock/dashboard/budget/sync` 测试入口和 `/mock/dashboard/budget/check` 查询入口；真实飞书写入适配器和定时任务待接入。

### 其他

- 本分支在 `pom.xml` 增加了 `spring-boot-starter-test`（`test` scope），用于单元测试。如团队有统一测试依赖安排，可在合并时调整。
- 飞书固定资产模板的控件 ID 已确认（见 `examples/asset-template-fields.json`）；已用领用类型的真实脱敏回调/详情样例验证 `FeishuAssetFormAdapter`。转移/处置真实样例、真实人员/部门编码值仍待补充核对。
- 需要甲方/A 提供的内容：资产申请单、资产变更单、清理申请单的 FormId 和接口字段文档；飞书 `存放地点`、`转入部门`、`新责任人` 等字段到金蝶的实际映射；预算维度、预算年度/期间格式、币种及金额口径。

## 4. 测试

```powershell
mvn test
```

当前包含 `AssetsServiceTest`、`AssetCardQueryServiceTest`、`FeishuAssetFormAdapterTest`、`BudgetServiceTest`、`BudgetBalanceSyncServiceTest`、`AssetsIntegrationTest`、`DModuleApiTest`、`DModuleApiHttpTest`、`RealAssetCardLookupTest` 和 `DModuleMarkupTest`，共 38 个 D 模块测试（全量 94 个 Java 测试）。覆盖旧样例兼容、飞书中文表单字段与多行明细、真实资产模板控件 ID 解析（含真实脱敏回调和详情包装）、中文申请类型别名（含“转移”）、转移/处置条件字段、资产编码/名称唯一匹配与歧义拒绝、资产可见范围筛选、非法字段、预算通过/不足/未找到/币种不一致、部门+费用项目维度、Mock 预算数据和预算同步，以及把 `assetsService::mapDocument` 传给 `ApprovalSync.receive` 后的建单与重复推送查回。

尚未实现：真实固定资产审批的转移/处置样例验证与真实建单、真实金蝶资产卡片/预算查询适配器、真实金蝶资产单据接口及 FormId、真实飞书写入和定时同步、项目预算工作单元管理。这些需要测试环境访问、甲方字段资料及三方联调后继续。

## A 集成联调补充（2026-12-20）

已通过飞书审批后台及实际定义 API 核对固定资产模板 definitionCode 为 E111E742-A4C4-43AB-907D-75857CE6A925，并在测试飞书应用订阅；虚拟机飞书长连接已建立。真实控件及选项元数据见 [asset-template-fields.json](../examples/asset-template-fields.json)，其中数量为 input 字符串控件、明细为 fieldList、型号为关联多维表格的 radioV2、部门及责任人为对象/人员控件。已按该定义实现 `FeishuAssetFormAdapter` 控件 ID 解析，并用合成样例 `examples/feishu_asset.json` 及真实脱敏回调/实例详情样例 `examples/feishu_asset_callback.json` 验证；当时全量 Java 测试为 48 项通过。此前历史实例查询返回零条、创建测试实例的部门映射失败（需实际 open_department_id）；现在已收到领用类真实脱敏样例，转移/处置真实样例仍待补充。所有原始详情仅存测试虚拟机。

## 金蝶测试资产卡片联调（2026-12-21）

目标是在测试组织 `ryhk` 中新增一张专用固定资产卡片，为转移、处置审批的资产匹配提供可查询样本。

计划测试数据（尚未正式建卡）：

| 字段 | 值 |
| --- | --- |
| 所属组织 | `ryhk` |
| 资产名称 | 飞书金蝶联调测试资产 |
| 数量 | 1 |
| 备注 | 仅用于飞书金蝶 D 模块转移、处置接口联调测试，不作为正式业务资产使用。 |

测试机真实 API 验证结果：

- `POST /kapi/v2/fa/fa_asset_card/getList`，请求 `data.org_number=ryhk`，返回 HTTP 200、`status=true`、`errorCode=0`，`totalCount=0`。
- `POST /kapi/v2/fa/fa_asset_card/add` 已进入接口参数校验，返回 HTTP 200、`status=false`、`errorCode=400`。仅提供组织、资产名称、数量及备注时，提示以下字段必填：`originmethod_number`、`originmethod_name`、`isstoraged`、`realaccountdate`、`assetunit_number`、`number`、`usestatus_number`、`unit_number`、`finentry`、`billno`、`storeplace_number`、`assetcat_number`、`headusedept_number`。
- `POST /kapi/v2/fa/fa_assetcategory/getList` 和 `POST /kapi/v2/fa/fa_storeplace/getList` 均能返回记录；具体候选编码及其在 `ryhk` 的适用性待确认。
- 其他组织的资产卡片详情可以返回财务分录字段 `fin_originalval`、`fin_accumdepre`、`fin_networth`、`fin_policy_name`，其值不能直接作为 `ryhk` 的建卡财务参数。
- 新增尝试完成后重新查询 `ryhk`，`totalCount=0`，尚未创建资产卡片。当前金蝶网页登录账号不可用，测试 API 授权仍有效。需从该账套确定有效的取得方式、使用状态、计量单位、使用部门、资产政策与财务分录等必填资料，再提交创建并回查验证。

后续验收以 `ryhk` 中实际可查询、具有唯一资产编码且满足转移/处置业务状态要求的卡片为准。本文只记录脱敏接口和测试结果。
### 测试卡片已建卡并审核（后续真实回查）

用户在金蝶测试账套完成专用资产卡片的保存、审核。测试机通过真实金蝶 API 精确回查：卡片编号及资产编码 `ryhk.tes0DZSB_000007`，资产名称 `飞书金蝶联调测试资产`，数量 1，资产类别电子设备，使用部门运营管理中心，存放地点办公室，在库资产 `true`，资产原值及净值 1.00，会计政策为中国准则会计政策，预计使用期间 36 个月。

| 请求 | HTTP / 业务结果 | 数据 |
| --- | --- | --- |
| `POST /kapi/v2/fa/fa_asset_card/getList`，`data.org_number=ryhk` | 200 / 0 | `totalCount=0` |
| 同接口，`data.org_number=ryhk.test` | 200 / 0 | `totalCount=7`，精确命中测试卡片 1 张 |
| `POST /kapi/v2/fa/fa_asset_card/query`，传 `pageNo`、`pageSize` 及 `data.id`、`data.org_number=ryhk.test` | 200 / 0 | 详情 1 条，`billstatus=C`（已审核），`bizstatus=READY` |

目前应使用实际组织编码 `ryhk.test` 进行后续联调。详情回查发现卡片 `remark` 为空，卡片联调用途在本节明确记录，未修改已审核卡片。

创建接口参数实测补充：`assetunit_number` 为货主组织编码，`org_number` 为资产组织编码，均传 `ryhk.test` 后进入下一步会计政策校验。`finentry` 为财务分录数组，接口必填 `fin_finaccountdate`、`fin_policy_number`、`fin_preusingamount`，只传会计政策名称会返回 `603`（会计政策不存在）。已通过详情确认财务分录字段 `fin_policy_name`、`fin_originalval`、`fin_networth`、`fin_preusingamount`；新增所需会计政策编码仍待获取。用户已通过界面建卡，本轮不再重复创建。

使用实际组织编码复验后续接口：

- `POST /kapi/v2/fa/fa_change_dept/getList` 仍返回 `DubboServiceLookup`、`Duplicate key org.number`；`/query` 返回 `603`（缺少资产变更单自身的 `id`）。清理申请单的候选查询路径仍返回 404 / `2530`，需正式 API 配置。
- 飞书使用真实卡片编码提交两类测试审批均返回 `1390001`（部门控件值无法映射）。通讯录部门详情接口返回 HTTP 403 / `40004`（`no dept authority error`）；用户详情虽返回成功，但无部门 ID 字段。需补部门可见范围及人员部门读取权限。两笔审批均未创建成功。
- 卡片本身已通过回查，作为后续转移及处置的有效资产匹配样本。真实资产变更、清理单据及飞书审批流程验收仍待接口修复和授权。

## 业务联通管理平台中的 D 模块功能（2026-12-21）

平台 `delivery.html` 的 **固定资产** 和 **预算管理** 页签已增加 D 模块专属区域，后端由 `DModuleApi`（预算/资产可见范围）和 `DModuleRealApi`（真实金蝶资产卡片查询）提供支持：

- **固定资产页签**
  - 查询真实金蝶资产卡片：`GET /api/delivery/d/assets/cards?keyword=...`，通过真实测试传输调用 `/v2/fa/fa_asset_card/getList`，默认组织编码为 `ryhk.test`；展示卡片编号、资产编码、名称、原值、组织、单据状态及数量。
  - 固定资产审批字段校验：对真实资产审批调用 `/api/delivery/common/approvals/{instanceId}/preview`，显示 D 模块解析出的申请类型（领用/转移/处置）、明细行数、字段校验阶段和说明。
  - 资产可见范围：`POST /api/delivery/d/assets/visible`，调用 `AssetCardQueryService.findVisible`，只返回本部门资产 + 在库且未分配责任人的资产。当前使用 Mock 资产，页面明确标注“演示数据”。
- **预算管理页签**
  - 预算余额目录：`GET /api/delivery/d/budget/balances`，返回 `BudgetBalanceCatalog` 中全部预算维度、预算数/已占用/已发生/可用余额和币种，并返回 `mock` 标记。
  - 预算余额查询：`POST /api/delivery/d/budget/query`，按组织、部门、年度、期间、费用项目、项目编码查询。
  - 预算校验：`POST /api/delivery/d/budget/check`，返回 `allowed`、`availableAmount`、`shortfall`、`message`。
  - 预算同步：`POST /api/delivery/d/budget/sync`，调用 `BudgetBalanceSyncService.sync`；当前在 Mock 模式下写入内存中的飞书预算选项，返回同步条数和时间。
  - 页面会显示 **“当前为 Mock 模拟预算（真实金蝶预算未接入）”**，不把模拟余额伪装成真实余额。
- 新增 `DModuleApiTest`、`DModuleApiHttpTest`、`RealAssetCardLookupTest`、`DModuleMarkupTest` 四个测试类，覆盖预算目录/查询/校验/同步、资产可见范围、真实卡片响应解析/分页请求参数、关键词过滤，以及 D 面板的 `data-view` 切换属性。D 模块测试数增至 38，全量 Java 测试 94 项。
- 真实资产卡片 `getList` 请求按金蝶列表接口约定同时传 `pageNo=1`、`pageSize=100`，避免只传组织过滤条件时返回 502。平台合并后曾丢失三个 D 面板的 `data-view` 属性，现已恢复，并由 `DModuleMarkupTest` 做回归保护。

平台当前仍不伪造尚未获得的金蝶写入结果：资产申请单、资产变更单、清理申请单的真实建单仍需对应接口开放；真实预算方案与余额数据尚未接入，因此预算页面保持明显的 Mock 标识。

## D03 资产变更接口联调进展（2026-12-28）

### 已配置并授权的接口

- 在测试账套新建并保存了零代码操作 API：
  - `ap_assetchange_save`（资产变更单保存，对象 `fa_change_dept`）；
  - `ap_assetchange_query`（资产变更单查询，按 `billno` 等于请求参数查询）。
- 两个接口已授权给第三方应用 `fk_integration_test`（飞书金蝶联调测试）。
- `ap_assetchange_query` 已用不存在单号实测 HTTP 200、`status=true`、`totalCount=0`。
- `ap_assetchange_save` 的请求参数已配置：单头 `billno`、`billstatus`、`changedate`、`remark`、`changeitem`（含 `number` 子项）、`org_number`、`appliantid_number`；分录 `main_changebillentry` 下含 `m_aft_headusedept_number`、`m_bef_headusedept_number`、`m_realcardview_number`、`m_isadjustdepre`、`m_assetnumber`。候选键设置为单头 `billno` 与分录 `m_realcardview_number`。请求模板的 `data` 为数组。
- 19:27 之前多次零代码探测没有保存成功；**标准 add 后来已经成功生成一张 A 暂存单（使用人变更），见本节末尾的突破记录**。D03 尚未接入 `RealBusinessDispatch`。

### 零代码保存接口当前阻塞

- 多次最小请求（单号 `AC-PROBE-20261228-01`）均返回 HTTP 200 / `status=false`：
  `引入文件的“变更详情”分录字段为空，请检查。`
  查询 API 回查同单号 `totalCount=0`，确认未创建草稿。
- 已排除：`data` 数组/对象包装（按“参数示例”确认应为数组）；分录不是数组（金蝶明确提示“类型为分录，应传入数组类型数据”）；记账日期（已用测试账套允许的 2026-09-30）；卡片状态（改用 READY 的旧卡 `ryhk.tes0DZSB_000004`）；前后部门相同（已用真实不同的 `Org-00002` → `Org-00004`）；`changeitem.number=headusedept`（金蝶公开资料和“可变更项目”均确认编码为 `headusedept`）。
- 剩余原因已确认：2026-12-28 在 `ap_assetchange_save` → 请求参数 → 添加属性 → 左侧“变更详情 [分录]”下，把右侧字段表从第 1 行滚到最后第 42 行，**整表没有 `m_realcard`（“资产编码（隐藏）”）**。该字段在实体定义中标为必填，但零代码字段选择器不展示、不可配；这解释了保存时的“变更详情分录字段为空”。需要换实现路径（标准 add 定制参数/自定义 API/脚本），或向金蝶确认如何在零代码操作 API 中给隐藏必填字段赋值。
- `fa_change_dept/getList` 仍返回 `DubboServiceLookup / Duplicate key org.number`；`fa_change_item/getList`、`/query`、`/list` 均 404 / 2530，无法用列表接口拿到模板值。

### 标准新增接口探测结果

- `POST /kapi/v2/fa/fa_change_dept/add` 可到达业务校验：
  - 不带 `fieldentry` 时返回 `参数 [fieldentry] 必填。`；
  - 补 `fieldentry`（`realcard1_number`、`field`、`beforevalue`、`aftervalue`、`bizdate1`、`reason`）及 `main_changebillentry` 后返回 `DubboServiceLookup / java.lang.NullPointerException`；
  - 仅带 `fieldentry` 不带 `main_changebillentry` 仍为同一 NPE，说明 NPE 发生在 `fieldentry` 或更早的业务校验，而不是主分录缺失。
- 进一步试验均未脱离 NPE：`fieldentry.field` 用 `headusedept` 或“使用部门”、前后值用名称或编码；`main_changebillentry` 补 `m_realcard_id/number/masterid` 及嵌套 `m_realcard`；把变更项目换成已手工成功的“使用人”`headuseperson`（000004 原使用人为空，目标为小汪 `ID-000010`）。NPE 下不再继续盲试写请求，等界面可用后对照成功单据或向金蝶侧确认。
- `POST /kapi/v2/fa/fa_change_dept/save` 返回 404 / 2530。
- 该路径随后已成功，见本节末尾的突破记录。

### 19:27 突破：标准 add 成功生成 A 暂存单并可回查

- **更正成功手工单号**：从金蝶列表按“过去三个月 + 已审核”及导出模板核实，正确单号是 `ryhk.tes0BG026120000001`（此前记录少了一个 0）。用正确单号调 `ap_assetchange_query` 返回 `totalCount=1`、`id=2640102772174752768`、`billstatus=C`。标准 `/kapi/v2/fa/fa_change_dept/query` 用该 id 可读完整单。
- 成功单的 `fieldentry` 真实样例（解释此前多次 NPE）：`field="fa_card_real.headuseperson"`（必须带 `fa_card_real.` 对象前缀）、`beforevalue="0"`、`aftervalue=人员内码`（做 add 时应传人员编号或姓名，例如 `ID-000010`）、`bizdate1="2026-09-01 00:00:00"`、`isadjustdepre1=true`、`assetnumber=资产编码`、`policyfield.number=001`。
- 通过金蝶“更多 → 导出数据（按引入模板）”导出并保存了成功手工单 Excel（下载目录 `导出数据_资产变更单导入模版_1228192202.xlsx`）。模板列含 `field`、`assetnumber`、`policyfield.number`、`aftervalue`、`reason`、`isadjustdepre1`、`m_isadjustdepre`，没有 `m_realcard` 列，印证零代码字段选择器缺的隐藏字段不在此路径上。
- **首个真实成功 add**：`POST /kapi/v2/fa/fa_change_dept/add`，用标准 `data` 数组 envelope；成功返回 `successCount=1`、`failCount=0`、`billStatus=true`、`id=2644569264752743424`、`number=ryhk.tes0BG026120000002`。请求中传入的 `billno=AC-PROBE-20261228-03` 只是请求键，系统生成的 `number` 才是用于 query 的单号。
- 首个成功请求是卡 `ryhk.tes0DZSB_000004` 的“使用人”变更：`changeitem=[{number:"headuseperson",name:"使用人"}]`，`fieldentry=[{assetnumber:"...000004",field:"fa_card_real.headuseperson",beforevalue:"0",aftervalue:"ID-000010",reason:"D03接口联调验证单，仅测试",isadjustdepre1:true,bizdate1:"2026-09-01 00:00:00",policyfield_number:"001"}]`，单头 `billstatus:"A"`、`changedate:"2026-09-30"`、`org_number:"ryhk.test"`、`appliantid_number:"ID-000010"`。**没有传 `main_changebillentry`**。曾把 aftervalue 填人员内码，服务端明确说找不到“人员”基础资料；改成编号 `ID-000010` 后成功。
- 回查：标准 `/query` 按 id 查到 `billstatus=A`、`auditdate=null`；`ap_assetchange_query` 按系统单号 `ryhk.tes0BG026120000002` 返回 `totalCount=1`、`rows=[{id:2644569264752743424,billno:"ryhk.tes0BG026120000002",billstatus:"A"}]`。**暂无审批，未提交审核。**
- 部门转移尝试：对 `000005` 卡发 `fa_card_real.headusedept`、before `Org-00002`、after `Org-00004`，标准 add 返回业务错误 `资产卡片“ryhk.tes0DZSB_000005”的使用部门不在当前资产组织的可用范围内`，未建单。说明部门字段格式已被接受，但 Org-00004 可能不在该资产组织可选范围，需界面确认可用部门/资产组织范围；不盲目换值。
- 后续确认：行政组织（部门）列表共 3 条，`Org-00002` 运营管理中心、`Org-00004` 实施部均为公司 `Org-00003` 的下级部门；把 before/after 改成界面名称“运营管理中心/实施部”后仍是同一范围校验错误。金蝶社区排查说明：资产卡片使用部门默认取货主组织的【业务单元分配部门】范围；开固定资产系统参数【部门共享】后可选择全集团行政组织，关闭时需在业务单元分配部门中分配，或仅取资产组织自身及下级部门。参考：https://vip.kingdee.com/questions/743423499930455552?lang=zh-CN&productLineId=1 和 https://club.kdcloud.com/knowledge/825174053001182464?productLineId=2&isKnowledge=2&lang=zh-CN 。
- **20:09 用户授权后已开启【部门共享】**：系统参数 → 应用 → 资产管理 → 固定资产 → 资产卡片 → 部门共享（组织 `ryhk.test`）由关变开，点击保存后页面显示绿色“保存成功”，保存状态“已保存”。
- 开启后使用部门变更通过：卡 `000005`，`field="fa_card_real.headusedept"`，`beforevalue=Org-00002`、`aftervalue=Org-00004`，标准 add 返回 `successCount=1`、`id=2644590621125275648`、`number=ryhk.tes0BG026120000003`。标准 query 回查 `billstatus=A`、`auditdate=null`，fieldentry 前后值已被金蝶解析为真实部门内码；`ap_assetchange_query` 按系统单号返回 `totalCount=1`、A。
- 开启后**部门+使用人联合转移**一次建单通过：卡 `000006`，两条 fieldentry（`fa_card_real.headusedept` 和 `fa_card_real.headuseperson`），changeitem `headusedept`+`headuseperson`；返回 `successCount=1`、`id=2644590787974664192`、`number=ryhk.tes0BG026120000004`。标准 query 回查 `billstatus=A`、`auditdate=null`，两条 fieldentry 都保留；`ap_assetchange_query` 回查 `totalCount=1`、A。至此共 3 张 A 暂存验证单：`...0002` 使用人、`...0003` 使用部门、`...0004` 部门+使用人联合转移。存放地点变更契约尚未验证。
- 代码：`RealAssetChangeDocuments` 在标准 add 使用人变更基础上新增 `buildTransferChange`（一张资产生成两条 fieldentry：使用部门+使用人），通过新增单元测试；**尚未接入 `RealBusinessDispatch`，还需将飞书转移审批的新责任人/转入部门/存放地点解析到金蝶编码并接线。**
- 代码：`RealAssetChangeDocuments` 已改为“标准 add 使用人变更 + 按 add 返回的 number 用 `ap_assetchange_query` 回查 A”；旧零代码保存请求构造已移除。新增/更新 9 个单测通过（JDK21 用 `D:\IntelliJ IDEA 2025.3.3\jbr`）。**尚未接入 `RealBusinessDispatch`，需要先解决转移的新责任人/转入部门/存放地点到金蝶编码的解析。**

### 已核实的资产与组织值

- 行政组织（部门）列表：
  - `Org-00003` 是 **广东茹翼航空科技有限公司（公司）**，不是部门；
  - 运营管理中心 = `Org-00002`；
  - 实施部 = `Org-00004`。
- 当前基础目录把内部部门「测试部门」映射到 `Org-00003`；该值实际是公司组织码，**不能当作使用部门码使用，需后续纠正映射**。
- 资产卡：
  - `000003`：`bizstatus=CLEARAPPLYING`，正在清理申请，不能用于本次变更；
  - `000004`/`000005`/`000006`：已审核 C、`bizstatus=READY`，使用部门运营管理中心（`Org-00002`），入账日期 2026-08-01；
  - `000007`：已审核 C、READY、在库，但入账日期 2026-12-21（未用于变更保存）；
  - `000001`：已被手工变更使用（使用人小汪），不建议作为首次自动测试样本。
- 存放地点“办公室”在 `fa_storeplace` 列表中的编码为 `1`（2026-12-28 实测）。

### 代码状态

- 已新增尚未接线的 `RealAssetChangeDocuments` 与 `RealAssetChangeDocumentsTest`：覆盖稳定单号（`FC` 前缀）、使用部门变更请求构造、数组包装、查询结果解析、先查后写、回查为 A 才确认成功、已有单据不重写。
- 本地新增测试类通过；该适配类**没有接入发布/自动调度**，线上转移仍保持原“待金蝶接口”状态，避免在契约未确认时误标已核对。

### 20:44 真实飞书转移审批已捕获，开始接 dispatch

- 用户提交并审批通过测试转移单：实例 `781559C1-DE96-4D49-9891-875A460C194E`、序号 `202612280015`、`approval_code=E111E742-A4C4-43AB-907D-75857CE6A925`。刷新捕获后 ASSET 从 5 条变 6 条；旧版代码 preview 为 `AWAITING_ERP / 资产转移需真实资产卡片及资产变更单接口`，说明已进入 `RealBusinessDispatch` 的 CHANGE 分支但尚未写金蝶。
- 这条真实审批的飞书原始字段：`转入部门=[{"name":"试飞工程中心","open_id":"od-dff39362b0fde34fb70f9463848aa4c2"}]`；`新责任人.value=["58922bdd"]`（另有 `open_ids=["ou_0b56fded898f484a2e05bf3196af0952"]`）；`存放地点="办公室"`；明细 `资产编码=ryhk.tes0DZSB_000002`、`使用部门=运营管理中心`、`责任人=58922bdd`。飞书控件的部门用数组对象的 `open_id`，人员 value 是字符串数组，与旧合成样例的 `open_department_id` 不同，接线必须兼容。
- 用户授权做临时测试映射后，经 `PUT /api/delivery/foundation`（revision 7 → 8）添加：`试飞工程中心`，code/feishuId=`od-dff39362b0fde34fb70f9463848aa4c2`，金蝶部门 `Org-00004`。原“测试部门→Org-00003”与人员映射未动。`/foundation/resolve` 确认部门→Org-00004、人员 `58922bdd`→ID-000010（found=true）。**此映射是联调用临时映射，不是正式组织关系。**
- 代码：`RealBusinessDispatch.dispatch` 已新增 `CHANGE` 分支（仅单资产）；解析转入部门/新责任人、校验卡片 `bizstatus=READY`、从金蝶卡片回查 `headusedept_name/headuseperson_name/storeplace_name` 作为 before、存放地点与当前不同则返回 `NEEDS_MAPPING`（不写未经验证的字段）；满足时调用 `buildTransferChange` → `addAndReadback`（标准 add + `ap_assetchange_query` 回查 A），成功写 `document_relation` 并返回 VERIFIED。**尚未部署，需更新虚拟机后调用 approvals/refresh 触发该审批的 dispatch 端到端验证。**
- 21:11 部署 `8833128` 后调用 approvals/refresh，首次自动 dispatch 进入真正写单但返回 FAILED：`金蝶资产变更单保存失败：金蝶接口失败: 603 - 记账日期不在会计政策“中国准则会计政策”当前期间范围内。` 说明字段映射通过，错误是我传了 `LocalDate.now`（2026-12-28），而测试账套当前会计期间是 2026-09（手动成功单用 2026-09-30/业务日期 2026-09-01）；这次失败没有建单或 document_relation。已把转账记账日期/业务日期改成 real-test 配置 `integration.real-test.asset-change-date`（默认 2026-09-30）和 `asset-change-biz-date`（默认 2026-09-01），待下一次部署重试。

### 21:19 端到端成功：飞书转移审批自动生成金蝶 A 暂存单并回查核对

- 更新并加载 `00dc9f7` 后调用 `POST /api/delivery/common/approvals/refresh`（21:19:04Z），审批 `781559C1-DE96-4D49-9891-875A460C194E` 自动从 `FAILED` 变为 **`sync_status=VERIFIED`**，`last_error`（原因字段）为“金蝶资产变更单已保存并回查核对（使用部门+使用人）”。`module-status`：ASSET `approvals=6, linked=6, waiting=0, failed=0`。
- 回查到的自动生成单：系统单号 **`ryhk.tes0BG026120000005`**、id **`2644625669870366720`**、`billstatus=A`、`auditdate=null`、`createtime=2026-12-28 21:19:07`、`changedate=2026-09-30`。标准 query 显示两条 fieldentry：
  - `fa_card_real.headusedept`，beforevalue 解析为运营管理中心内码 `2556023799606690816`，aftervalue 解析为实施部内码 `2616786136437114880`，bizdate1=`2026-09-01`。
  - `fa_card_real.headuseperson`，beforevalue=`""`，aftervalue 小汪内码 `2634833135786806272`，bizdate1=`2026-09-01`。
  - remark 为审批变更原因 `D03接口联调测试：从运营管理中心转入试飞工程中心，临时映射金蝶实施部`；`changeitem` 回查得到“使用人/使用部门”。卡 `000002` 的业务状态由 READY 变为 `CHG`，无审核。 
- 修复展示：`CommonDeliveryApi.preview` 原来仅在 action 为 DISPOSAL/REQUISITION 时回填 VERIFIED 和 documentNo；已把 CHANGE 加入。这样审批详情/预览能显示 VERIFIED、单号和 A 状态，而不是回显调度前的 AWAITING_ERP。
