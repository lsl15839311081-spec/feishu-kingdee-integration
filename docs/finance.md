# B 财务模块联调说明

费用报销分为差旅、会议／培训和综合类，支付申请走独立业务类型。B 模块基于 A 的 `e15da47` 开发。公共 Mock 入口把财务审批交给 B 映射和登记发票，单号查询、状态记录和重复事件处理沿用 A 的同步服务。

## 模拟接口

| 操作 | 路径 | 入参或返回 |
| --- | --- | --- |
| 审批事件 | POST /mock/sync/events | 使用 examples/approvals.json 的 EXPENSE 或 PAYMENT 对象。通过后返回 SAVED 和模拟单号。 |
| 查询结果 | GET /mock/sync/{instanceId} | 查询同步状态和单号。 |
| 查询单据 | GET /mock/documents/{documentNo} | `source.fields` 为表头，`source.lines` 为明细。 |
| 校验票号 | POST /mock/finance/invoices/check | 接收 instanceId 和字符串数组 invoiceNumbers，成功返回 available。 |
| 从文本提取并校验 | POST /mock/finance/invoices/extract-and-check | 接收 instanceId 和 text，成功返回 invoiceNumber、available。每次传一张发票的识别文本。 |

发票预检查询当前台账，建单事务通过数据库唯一约束登记票号。报销与支付共用台账。相同审批重投复用已有单号，跨审批重复票号及同一请求内重复票号返回 HTTP 409。审批通过建单后收到撤销或拒绝时进入 REVIEW_REQUIRED，模拟台账保留已登记票号。当前文本识别接受有标签的 8 位或 20 位数字，票号作为字符串保留前导零。此接口供模拟上传环节调用，真实附件下载、OCR、历史台账和撤销后票号处理需在正式规则确定后接入。

## 模拟字段

字段名属于本模块的模拟契约。A 的两组原样例仍可提交。输入中的 `fields.details` 会转换为 A 新契约的 `DocumentRequest.lines`，并按明细合计校验申请总金额。目标单据标识 `target` 暂留空，正式映射需以飞书审批控件 ID 和金蝶 AI 星空测试账套的接口字段为准。

| 业务 | 甲方截图中的明细 | 本次模拟支持 |
| --- | --- | --- |
| 差旅报销 | 交通费、住宿费、其他费用、行程，以及表头补助 | `expenseType=TRAVEL`，保留行程和人数，以及 `mealAllowance`、`localTransportAllowance`、`additionalExpenseAmount` 等单独金额 |
| 会议／培训报销 | 费用类型、金额 | `expenseType=MEETING_TRAINING`，明细用 `expenseCategory`、`amount` |
| 综合报销 | 费用项目、事由、发生日期、金额 | `expenseType=GENERAL`，明细用 `expenseItem`、`amount`，可保留 `expenseDate`、`businessPurpose` |
| 支付申请 | 费用项目、付款事由、付款金额、银行账户、付款日期和付款控制 | 明细用 `expenseItem`、`paymentReason`、`amount`。顶层接受演示账户引用 `bankAccountRef`，兼容旧样例的 `supplierCode`，并可保留 `paymentDate` 和归一化后的 `paymentControl` 文本 |

报销和支付可保留关联审批引用 `relatedApprovalRefs`，表头与明细均可保留附件引用 `attachmentRefs`。演示使用合成标识。差旅有单列的正数补助或额外费用时，模拟请求须用 `includedTravelExtras` 列出计入申请总额的字段。全部单列金额均不计入时传空数组。比如明细合计 1200 元，仅将 100 元伙食补助计入时，申请总额应为 1300 元，并传 `["mealAllowance"]`。程序会核对总额，口径缺失或金额不一致时拒绝建模拟单。正式使用哪些单列金额，由甲方确认后接入。

飞书桌面端已打开差旅、会议／培训、综合和支付四套金蝶测试模板，其中会议与培训共用一套。现有《审批数据表》提供报销和支付费用项目名称，真实金蝶编码仍需对照。飞书审批实例的控件 ID、实际返回结构、账户与收款方关联、附件读取方式和金蝶目标字段，以脱敏审批详情及测试账套接口样例为准。

### 会议／培训报销页面字段

| 位置 | 页面上核对到的字段 | B 模拟数据中的字段 |
| --- | --- | --- |
| 表头 | 提交人、提交后生成的流水号、关联审批、报销事由（必填）、是否需要相关领导审批（必填）、附件、是否为他人代提交（必填） | `applicantId`、`approvalSerialNo`、`relatedApprovalRefs`、`expenseReason`、`requiresLeaderApproval`、`attachmentRefs`、`submittedOnBehalf` |
| 费用明细 | 费用类型（必填）、金额（必填，页面为人民币）、备注、附件，可添加多行 | `details[].expenseCategory`、`details[].amount`、`details[].remark`、`details[].attachmentRefs` |
| 合计 | 总金额 | `fields.amount`，有明细时模拟版校验合计 |

费用类型下拉显示住宿费、伙食费、场地租赁费、资料杂费费、专家评审费、专家往返交通费、其它。两个审批相关的下拉均显示「是」和「否」。模拟版将这两个显示值转换为布尔值，也接受已转换的布尔值。旧模拟样例仍可省略新字段。费用类型显示名称可直接用于模拟，金蝶费用项目编码待真实样单确认。

以上清单覆盖空白表单可见区域。流水号、选项值、代提交人和条件字段的实际接口结构，仍需用已提交的脱敏审批详情核对。

### 金蝶测试服报销表单核对

费用报销单和差旅报销单都已能打开空白表单。以下为界面可见信息，保存 API 的必填字段和基础资料编码以测试接口为准。

| 单据 | 页面标星字段与结构 |
| --- | --- |
| 费用报销单 | 表头标星为申请日期、费用承担部门、费用承担公司、事由。费用明细标星为费用项目、报销金额、不含税金额，另显示费用发生日期、税率、税额和备注。收款信息中收款人标星，可见支付方式、银行账号、账户名称、开户银行和收款金额。 |
| 差旅报销单 | 表头标星为申请日期、费用承担部门、费用承担公司、出差类型、事由。可见行程信息、费用合计、关联申请、收款信息及附件，收款人标星。出差类型选择器可见「一般出差」（编码 `001`），该值仅为测试账套观察结果。 |

会议／培训报销联调优先确认费用类型如何对应金蝶费用项目、费用承担部门和公司从何处取、收款人如何确定，以及报销金额与不含税金额的取值。差旅行程及补助的金蝶明细请用已完成样单验证。真实保存、来源编号查单、单据状态及 API 字段编码仍需测试接口样例。

模拟报销可保留申请日期 `applicationDate`、费用承担公司和部门编码 `expenseCompanyCode`、`expenseDepartmentCode`，以及收款明细 `payees`。收款明细里每行使用合成标识 `payeeRef`，可带支付方式和金额。会议／培训与综合报销明细可携带费用项目编码、费用发生日期、税率、税额及不含税金额。差旅可保留 `travelTypeCode`。这些字段在模拟接口中可选，保留调用方提供的值。税额和不含税金额的正式计算和必填规则待金蝶接口样例核验。

以下为合成的支付申请。运行 `mvn package` 并启动 `target/integration-0.1.0.jar` 后，可将样例提交到审批事件接口。运行 `python examples/verify_sync.py` 也会依次测试四种财务场景。

```json
{
  "instanceId": "FS-PAYMENT-FINANCE-DEMO",
  "businessType": "PAYMENT",
  "status": "APPROVED",
  "applicantId": "DEMO_USER",
  "fields": {
    "amount": 800,
    "currency": "CNY",
    "bankAccountRef": "DEMO-BANK-ACCOUNT",
    "paymentDate": "2026-12-16",
    "invoiceNumbers": ["01234567890123456789"],
    "details": [
      {"expenseItem": "DEMO_SERVICE", "paymentReason": "联调演示", "amount": 800}
    ]
  }
}
```

## 真实联调所需资料

| 提供方 | 资料及需确认事项 |
| --- | --- |
| 甲方飞书管理员 | 提供已找到的四套模板的审批定义与脱敏实例 JSON，含明细、选项值、附件、人员部门数据及通过／撤销等状态样例。请在普通版租户验证原生审批上传附件时能否触发外部校验并及时拦截。如需其他填单入口，由甲方确认。 |
| 甲方金蝶管理员或实施方 | 金蝶 AI 星空测试账套的开通模块和接口权限，费用报销和支付目标单据的 `formId`、单据子类型编码、保存／查询 API 及脱敏成功样例。请确认支付是采购付款申请、其他应付类还是按场景分流，飞书审批通过后金蝶处理到保存、提交还是审核。提供费用项目、供应商、人员、部门、组织及收款账户的编码对照。 |
| 甲方财务 | 同一发票能否关联多单、跨业务或账套的查重范围、历史来源、撤销释放时点、识别失败及无票是否允许提交。提供脱敏的发票文件、典型重复样单和真实金蝶目标样单。 |
| A | 转交团队已取得的 B 相关脱敏字段和测试结果。请明确真实审批事件分发、字段归一化、附件下载、提交前校验入口和金蝶调用的公共契约。密钥通过部署环境配置。 |
| A、D | D 的开发分支已经有 `BudgetService.check(BudgetQuery, requestedAmount, currency)`。请确认合入时间、飞书提交前的调用入口，以及报销按哪些维度和金额口径校验。预算占用、撤销释放及接口不可用时的动作需由甲方确认。 |
| C | 如甲方确认付款申请须关联采购订单或其他采购单，提供关联单据编号的来源与查询约定。 |

## 真实审批只读校验

将 [配置示例](../examples/finance-preview.example.json) 复制到 A 管理的测试凭证目录，命名为 `finance-preview.json`。按真实审批定义填写模板编号和控件 ID。模板类型支持 `MEETING_TRAINING`、`GENERAL`、`TRAVEL`、`PAYMENT`。表头和明细配置以 B 模拟字段名为键，配置项应对应样单中有值的控件。差旅可按财务确认的口径在模板规则中填写 `includedTravelExtras` 数组。

在测试环境原有真实模式启动参数中增加 `--integration.real-test.finance-preview=true` 和 `--integration.real-test.finance-instance=<已通过的审批实例 ID>`，每次启动校验一笔。校验读取飞书详情，按模板控件 ID 提取表头和明细，复用 B 的金额校验。当前支持 `form` 为数组或数组的 JSON 字符串，明细为逐行的控件数组。选项值、收款账户和组织编码的转换需用真实样单逐项确认。通过日志只列业务类型、报销类别和明细条数。校验入口没有金蝶写入或发票台账写入。

金蝶目标 FormId、子类型、暂存与查单契约、人员和费用项目编码，以及附件下载与 OCR 权限仍需实测确认。

### 离线查看飞书审批样例

收到脱敏飞书审批 JSON 后，可运行 `python scripts/preview_finance_approval.py --approval-json "审批样例.json"`，在本地核对控件 ID、控件类型和明细行数。支持审批详情本身，也支持带 `data` 的飞书接口响应。这个模式无需飞书账号、应用密钥或金蝶连接，输出省略审批实例编号和控件填写内容。

### 发票附件下载校验

在对应模板规则内配置 `invoiceAttachmentControlIds`，填需要读取的飞书发票附件或图片控件 ID。另配置 `invoiceAttachmentHosts`，填测试样单实际返回且由 A 核对的下载域名，使用小写完整主机名。两项均为字符串数组，例如 `["widget_invoice"]` 和 `["files.example"]`。只有配置附件控件后才会发起下载。

校验使用当次审批详情返回的临时 HTTPS 地址，检查下载结果并记录文件数量。下载不带应用令牌，不跟随跳转，不保存文件或记录签名链接。HTTP 错误会报告状态码。附件和图片控件结构见[飞书审批实例详情文档](https://open.feishu.cn/document/uAjLw4CM/ukTMukTMukTM/reference/approval-v4/instance/get)。图片识别可用下面的本地工具完成，下载权限仍需用真实审批验证。

### 在测试机上识别发票图片

在测试机安装 Tesseract 和简体中文、英文识别数据。保留附件控件配置，再加启动参数 `--integration.real-test.finance-ocr-executable=/usr/bin/tesseract`。第一轮使用 PNG 或 JPG。程序识别图片中的票号，同一笔审批内两个文件识别出相同票号时提示重复。读不清或发现多个可能的票号时提示人工确认。识别通过后，票号进入准备好的财务数据，前导零保留。如果审批表单也提供了票号，两个来源必须完全一致。识别用的临时文件在处理结束后删除，日志只记录文件数量。扫描版 PDF 和真实历史发票台账尚未接入。

### 金蝶只读查询联调

模板规则可以配置 `kingdeeReadback`。其中 `expenseItems` 使用审批明细的费用类型或项目名称查编码，`payees` 使用其同级的 `testPayeeName` 查询测试收款方，`documents` 查是否已有对应飞书审批的单据并校验状态。各查询独立启用。已确认历史发票查询契约后，可配置 `invoiceHistory`，把 `inputFields.invoiceNumber` 指向查询请求中的票号字段，把 `invoiceNumberPointer` 指向返回的票号。若可返回原飞书审批编号，可配置 `sourcePointer` 允许同一审批重跑。该查询需要已识别或已确认的票号，只读查重。

交付页在已通过的费用报销记录旁提供「核对金额」。它只读取飞书审批和金蝶测试账套，并要求金蝶返回的来源编号与该审批一致。查询契约可直接按来源编号过滤，也可配置 `inputFields.billNumber`，按飞书实例 UUID 转成的固定 27 位单号过滤。后者的暂存契约通过 `headerFields.billNumber` 写入 `/data/0/billno`，通过 `headerFields.source` 写入 `/data/0/trdbizno`。查询需返回 `billno`、`trdbizno`、`billstatus` 和 `reimburseamount`，并校验结果总数。用金蝶内置测试面板已验证同格式的一元草稿可保存，回查返回唯一记录、原始来源编号和暂存状态。

每项查询配置 `path`、`request`、`inputFields` 和 `rowsPointer`。`inputFields.name` 或 `inputFields.source` 用 JSON Pointer 指向请求中已有的对应字段，例如 `/data/name`。基础资料还需要 `namePointer` 和 `codePointer`，单据需要 `sourcePointer`、`numberPointer`、`statusPointer` 和 `amountPointer`。指针是相对于结果或单行的 JSON Pointer。仅在测试确认查询按指定条件精确过滤且返回完整结果时设置 `completeExactQuery=true`。未核实的路径和字段应继续留空，测试收款方名称由测试账套提供。只读联调默认只查询。对带分页信息的查询，同时填写 `lastPagePointer` 和 `totalCountPointer`，例如 `/data/lastPage` 和 `/data/totalCount`。只有末页且总条数等于当前结果条数时，程序才使用这些结果。

### 综合报销首笔测试的字段核对

下面记录综合报销在飞书和金蝶页面可见的字段，以及 B 内部使用的字段名。金蝶保存接口里的字段名仍需用测试账套的接口说明和结果确认。

| 飞书页面 | B 内部字段 | 金蝶费用报销单页面 |
| --- | --- | --- |
| 报销事由 | expenseReason | 表头「事由」 |
| 费用明细中的费用项目 | details[].expenseItem | 明细「费用项目」，先查询对应编码 |
| 费用明细中的日期 | details[].expenseDate | 明细「费用发生日期」 |
| 费用明细中的金额 | details[].amount | 明细「报销金额」，与表头总金额核对 |
| 商业目的／费用产生原因说明 | details[].businessPurpose | 候选位置为明细「备注」，待财务确认 |

空白金蝶表单还标出申请日期、费用承担部门、费用承担公司、明细不含税金额和收款人。申请日期的来源、组织与收款人编码、不含税金额的计算口径需要逐项确认。页面随登录人带出的默认值仅用于界面操作，程序建单需使用测试账套验证后的值。

配置保存在测试环境，仓库中的示例仅用占位值。综合报销的详情响应没有独立总额控件，使用 `totalFromDetails` 将数值明细相加。会议／培训审批含公式总额，继续把公式总额和明细相加的结果比较。综合报销的日期以飞书返回时间自带的时区取当天日期。

### 会议／培训费用项目

真实查询契约确认后，可在会议／培训模板的 `kingdeeReadback.expenseItems` 加 `"sourceNameToCode": {"其它": "REPLACE_WITH_VERIFIED_EXPENSE_CODE"}`，并添加 `inputFields.code` 指向金蝶查询请求的编码字段。程序会按编码回查，确认唯一匹配后才把 `expenseItemCode` 写进准备好的明细，并保留原费用名称。配置了映射时，未列出的费用名称会停止处理。金蝶查询仍需在测试环境验证。

金蝶单据查询现在会校验来源审批、单号、状态和金额。暂存流程已实现并用模拟金蝶响应测试，仍未启用实际写入。接入实际写入前，要在测试账套确认目标单据、完整保存字段、来源编号的唯一性，以及保存接口只做暂存。已存在且核对通过的单据直接复用。保存超时后先回查，查不到时返回「未确认」。同一次处理只发起一次保存。

### 首笔会议／培训暂存联调

只读预览默认保持开启条件不变。确认测试账套已发布普通费用报销单暂存和查询接口后，才能为首笔 1 元人民币会议／培训样单配置 `kingdeeDraft`。该配置要包含 `allowedInstance`、实际暂存 `path`、已验证的 `draftStatus`、`sourcePointer`，以及 `draftOnlyConfirmed` 和 `uniqueSourceConfirmed`。还需配置 `request` 保存请求模板、`headerFields` 表头映射、`linesPointer` 明细数组位置、`lineTemplate` 单行模板和 `lineFields` 明细映射。映射键是 B 字段名，值是指向模板内已有字段的 JSON Pointer。表头必须绑定 `source`，明细必须绑定 `expenseItemCode` 和 `amount`。模板中的测试部门、收款人和税额按金蝶确认值配置。

同时保留 `kingdeeReadback.expenseItems`、`kingdeeReadback.documents`，并仅在单次联调启动时传入 `--integration.real-test.finance-save-draft=true`。程序限制目标为金蝶测试域名，限制为配置的单笔 1 元人民币会议／培训审批，保存前后回查并核对来源。保存配置留在测试环境。内置测试面板的暂存与回查已经验证，项目测试应用使用真实飞书样单的完整运行需要单独验证。

要从审批采集触发暂存，在测试环境的凭据目录配置 `finance-preview.json`，并给应用增加 `--integration.real-test.finance-auto-save-draft=true`。采集到已通过的费用报销审批后，程序对配置允许的会议／培训样单执行同一套校验、暂存和回查。手动刷新与定时采集共用该流程。交付页的「核对金额」继续执行只读回查。

合入公共分发服务后，finance-auto-save-draft 开关与单笔配置 dispatchEnabled 均由 RealBusinessDispatch 处理，避免审批接收服务重复触发写入。需同时配置 allowedInstance、organizationCode、formId、已核实的费用项目映射、建单及查单契约。测试默认关闭自动写入，回查与支付字段校验支持只读使用。
