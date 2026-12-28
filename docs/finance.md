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

模板规则可以配置 `kingdeeReadback`。其中 `payees` 使用其同级的 `testPayeeName` 查询测试收款方，`documents` 查是否已有对应飞书审批的单据并校验状态。各查询独立启用。已确认历史发票查询契约后，可配置 `invoiceHistory`，把 `inputFields.invoiceNumber` 指向查询请求中的票号字段，把 `invoiceNumberPointer` 指向返回的票号。若可返回原飞书审批编号，可配置 `sourcePointer` 允许同一审批重跑。该查询需要已识别或已确认的票号，只读查重。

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

在各费用报销模板的 `kingdeeReadback.expenseItems.sourceNameToCode` 中，将飞书费用类型或项目名称映射到财务核实过的金蝶编码。程序使用精确的名称映射填充 `expenseItemCode`，缺少映射时拒绝暂存。

金蝶测试账套的费用报销回查使用 `b_finance_test_bill_query_trd`，以飞书审批编号作为 `trdbizno`，并核对单号、状态和金额。旧审批数据缺少审批编号时使用实例 ID。已存在且核对通过的单据直接复用。保存超时后先回查，查不到时返回「未确认」。该流程每次最多发起一次保存。

### 费用报销自动暂存联调

仓库默认配置已包含综合报销和会议／培训的测试账套暂存参数与费用项目映射。测试环境的 `finance-preview.json` 只需填写要覆盖的字段。对象按键递归合并，数组和其他值整体覆盖。差旅仍需配置自己的模板规则。

在测试环境的 `finance-preview.json` 中，为允许暂存的差旅、会议／培训或综合报销模板添加 `kingdeeDraft`。填写 `draftStatus: "A"`、`draftOnlyConfirmed: true`、`uniqueSourceConfirmed: true` 及已核实的 `applier_number` 和 `costcompany_number`。申请人和公司取模板配置，应与该模板实际覆盖的审批一致。业务日期取映射后的 `applicationDate`，也可在本地配置填写 `bizdate`。摘要与报销金额取自审批，费用项目编码来自 `kingdeeReadback.expenseItems.sourceNameToCode`。不含税金额取明细的 `amountExcludingTax`。确认报销明细不含税时，可在本地配置启用 `noTaxConfirmed`。费用承担部门由金蝶按申请人带出。


```json
{
  "kingdeeDraft": {
    "path": "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_save",
    "draftStatus": "A",
    "sourcePointer": "/data/trdbizno",
    "applier_number": "",
    "costcompany_number": "",
    "bizdate": "",
    "noTaxConfirmed": false,
    "uniqueSourceConfirmed": true,
    "draftOnlyConfirmed": true
  },
  "kingdeeReadback": {
    "expenseItems": {
      "sourceNameToCode": {
        "<飞书费用名称>": "<已核实的金蝶费用项目编码>"
      }
    }
  },
  "invoiceNumberControlIds": ["<发票号码文本控件 ID>"]
}
```


配置 `invoiceAttachmentControlIds` 和允许的附件域名以启用 OCR，或通过 `invoiceNumberControlIds` 配置发票号码文本控件。已填写的票号总是检查本地登记表，跨审批复用同一票号会阻止暂存。配置 `kingdeeReadback.invoiceHistory` 后追加金蝶历史查询。未上传发票且未填写票号时，建单后显示「无发票号，已跳过查重」。上传了发票但无法识别票号时，暂存会被拦截。飞书填单界面的提交拦截还需要接入提交前校验。

启用 `--integration.real-test.finance-auto-save-draft=true` 后，定时采集和「读取审批」会自动推送。交付页「检查并推送」可以手动触发，同一实例在 60 秒内复用上次结果。单次启动联调需要显式传入 `--integration.real-test.finance-save-draft=true` 才会暂存。已通过且配置了暂存的人民币报销先按来源编号查询，已存在且金额匹配则复用。新单通过发票和字段校验后，调用 `b_finance_test_bill_save` 暂存，再按来源编号回查。交付页显示后台保存的状态和单号。


### 飞书表单改造方案

本方案适用于 B 模块飞书支付申请到金蝶应付款管理的付款申请单（`ap_payapply`）。以下是待实施的正式方案，沿用支付专用测试连接。当前中间件原型仍有人员和账户对照配置，正式实现须移除支付对这些配置的依赖。C 模块、资产、预算和费用报销均在本节范围之外。

#### 飞书新增或调整的字段

金蝶建单必填而飞书缺少的业务字段由支付审批表单采集。基础资料选择按甲方主数据返回名称和编码，中间件校验后透传编码。表中 `counterpartyType`、`counterpartyCode`、`payeeType`、`payeeCode`、`paymentPurposeCode` 和 `paymentTermsCode` 是中间件逻辑字段。金蝶实体属性与 API 请求 JSON 路径需分别确认。

| 字段名 | 控件类型 | 是否必填 | 对应金蝶实体属性 |
| --- | --- | --- | --- |
| 收款方类型 | 单选（个人／单位） | 是 | `counterpartyType` 承接枚举。人员 `bos_user`，供应商单位 `bd_supplier`，均来自保存向导「实体属性选择」的枚举选项，未接口验证。收款单位类型 `entry.e_rectunittype` 与往来单位类型 `entry.e_asstacttype` 分别按业务绑定 |
| 收款方名称 | 文本，由选择项带出 | 是，选项自带 | 收款单位引用的展示名称。保存时使用该资料的编码，名称单独落点以契约为准 |
| 收款方编码 | 文本，支持联动时由选择项带出 | 是 | 透传金蝶人员或供应商 code 到收款单位引用（`payeeCode`）。需要往来单位时，单独采集其编码（`counterpartyCode`），引用属性及传参结构待契约确认 |
| 来源编号 | 系统来源，飞书表头可配置流水号控件作展示；支持自动回填时可用隐藏文本 | 是，由系统提供 | 选定表头 `trdbillno`（第三方业务编码）承载 `instance_code`，写入、精确回查和唯一性待接口实测 |
| 期望付款日 | 日期，复用现有「付款日期」并确认语义，按行有差异时移入明细 | 是 | `entry.e_expaydate` |
| 结算方式或付款条件 | 单选，选项从金蝶基础资料读取；两者均要求时各设一个控件 | 是，按适用业务 | 选项回带的金蝶付款条件编码直接进入 `paymentTermsCode`。结算方式同样透传对应编码，实际实体属性待接口契约确认 |
| 费用明细行 | 明细，含费用项目单选、付款事由文本、付款金额 | 是，至少一行，三项逐行必填 | 申请金额 `entry.e_appseleamount`。费用项目经 `paymentPurposeCode` 对应付款用途，核准金额及事由按确认后的契约和业务口径绑定 |
| 申请人、申请组织、结算组织、付款组织 | 基础资料选择，按已核对的资料回带编码 | 组织必填，申请人按接口要求 | 申请人和三个组织引用分别绑定实体属性，保存 API 的实际编码路径待确认 |
| 对方银行资料 | 银行账户选择，按接口要求带出账户引用、账号、户名和开户行 | 按单据类型及接口要求 | 明细账号 `entry.e_assacct`、账户名称 `entry.e_assacctname`，开户行及账户引用属性待确认 |

飞书官方支持表头流水号控件，也提供系统生成的审批实例 `instance_code`。当前租户的控件可用性及隐藏文本自动回填能力需由甲方模板管理员确认。若控件不可用或隐藏文本不能自动回填，中间件从已审批的飞书详情读取系统 `instance_code` 并原值透传。页面申请编号或流水号可继续展示给财务。只有确认流水号在同步范围内唯一、不可改写，且金蝶可精确查回后，才由甲方确认是否以流水号作为替代主键。 [飞书流水号控件](https://www.feishu.cn/hc/zh-CN/articles/321041478512-%E7%AE%A1%E7%90%86%E5%91%98%E4%BD%BF%E7%94%A8%E6%B5%81%E6%B0%B4%E5%8F%B7%E6%8E%A7%E4%BB%B6) · [飞书审批实例说明](https://open.feishu.cn/document/server-docs/approval-v4/instance/overview-approval-instance)

#### 资料与枚举映射

**基础资料由表单带出。** 人员、供应商、账户及组织均使用甲方维护的有效主数据编码。正式人员编码采用甲方编码规则或 HR 同步，中间件不生成编码，也不维护逐人、逐账户或逐供应商的映射表。建单前按编码校验资料存在、有效，并核对类型及适用组织。编码缺失或不一致时退回补正。

**值域枚举由中间件配置。** 键使用实际飞书选项值，配置按支付模板及适用单据类型管理。未核实的枚举值留待确认。

| 飞书选项 | 转换结果 | 确认状态 |
| --- | --- | --- |
| 收款方类型「个人」 | `bos_user`，单据收款单位为人员 | 向导选项，未接口验证。飞书新控件选项值待确认 |
| 收款方类型「单位」 | `bd_supplier`，适用于供应商档案 | 向导选项，未接口验证。单位适用范围和飞书新控件选项值待确认 |
| 费用项目「办公费」 | `paymentPurposeCode` | 本次页面样单使用「其他付款」。正式映射规则及对应编码待财务确认 |
| 支付模板的其余费用项目 | 每个选项分别配置 `paymentPurposeCode` | 须取得实际动态选项清单和金蝶付款用途编码 |

付款条件和结算方式与基础资料采用同一取值方式。飞书从金蝶加载当前组织可用的名称和编码，提交时带出编码，中间件按编码校验并透传。现有飞书付款控制的文案无需逐条配置映射。动态选项接不上时，沿用必填文本编码及建单前查验的备用方案。

必填项缺失、基础资料校验失败、未经配置的枚举值或查询结果不唯一时，拒绝建单。错误应定位到控件或明细行，并说明缺失或无效的原因。禁止按名称模糊匹配和用默认值补齐。

#### 正式来源回查与幂等

请款事由 `applycause` 保留业务文本。正式方案选用表头 `trdbillno`（第三方业务编码），将飞书 `instance_code` 原样写入，查询按 `trdbillno = instance_code` 精确匹配，同时校验账套和单据类型。该字段已于 2026-12-23 在测试账套实测通过：可写入、可由查询接口返回、可按等值条件精确过滤，并作为表头候选键使同一来源重复推送返回 `Update` 复用原单，详见「接口实测记录」。如果该字段无法满足要求，使用经确认的专用扩展字段，或建立带唯一约束的来源编号与金蝶单号关联，禁止回退到 `applycause`。

金蝶官方文档对标准「保存操作 API」的说明是新增／更新。未传候选键时新增，命中相同候选键时更新。因此不能把向导的「保存」视作仅新增，也不能直接把候选键更新当成幂等校验。付款对象的实际操作参数和新增、更新结果仍须分别测试，测试时关闭自动提交及审核。 [金蝶保存操作 API](https://vip.kingdee.com/knowledge/264036069979704064)

1. 确认飞书审批已通过，读取来源编号、业务字段和明细，校验全部必填项与基础资料。
2. 推送前按来源编号精确查询。查询失败、结果不完整或多于一条时停止处理并报警，禁止保存。
3. 命中一条且数据一致时跳过建单并复用金蝶单号。若数据变化，只有专用接口已验证支持更新、甲方允许且原单仍为暂存时，才用已验证的候选键更新同一张单。若接口仅新增或更新能力未验证，转人工。确需撤回重建时，由财务确认旧单已撤回或作废，并核对同一来源没有有效单据后，才允许重建。
4. 未命中才调用暂存。以账套、单据类型和来源编号为范围，依赖金蝶端已验证的唯一约束，并对同一来源串行处理。并发或重试命中同一来源时均复用原单，禁止重复建单。
5. 保存后按同一来源编号再次精确回查，核对唯一记录的来源、`billno`、`billstatus` 和申请金额。保存超时或结果不明时只做回查。查不到时标为「未确认」并人工核对，禁止立即重发保存。验证只到暂存，提交和审核均不执行。

已有页面测试单 `FKSQ-00000004` 的来源标记只在请款事由中。查询和保存接口可用后，先按 `billno` 查原单，确认 `trdbillno` 可持久化且能按等值条件查询，再为原单补录来源并核对唯一性。完成前暂停该实例的 API 建单。

#### OpenAPI 向导核对与验证结果

下表是 `ap_payapply` 保存操作向导「请求体 → 添加属性」中已看到的字符串属性。可在向导中选入请求体，实际能否写入及写入后的行为仍需接口实测。这份清单不包含引用对象的子属性，也不代表已验证了所有可写字段。

| 层级 | 向导可见字符串属性 | 用途判断 |
| --- | --- | --- |
| 表头，专用来源 | `trdbillno`（第三方业务编码） | 选作飞书实例来源编号，待验证可写、长度、等值查询及唯一性 |
| 表头，业务内容 | `billno`、`applycause`、`imageno`、`closereason` | 金蝶单据号、请款事由、影像编号和关闭原因各有独立用途 |
| 表头，类型、状态及来源信息 | `billstatus`、`pretaxpayer`、`paystatus`、`sourcebilltype`、`freezestate`、`quotation`、`billsrctype`、`approver`、`sourcemigratedata`、`suretybiztype`、`schestatus`、`paychangestatus` | 按原业务语义使用。含系统状态字段，不能仅凭可选就认定可写 |
| 明细，业务文本及编码 | `entry.e_corebilltype`、`entry.e_corebillno`、`entry.e_remark`、`entry.e_asstacttype`、`entry.e_assacct`、`entry.e_freezestate`、`entry.e_spectype`、`entry.e_contract`、`entry.e_conbillnumber`、`entry.e_conbillrownum`、`entry.e_rectunittype`、`entry.e_assacctname`、`entry.e_paymentchannel`、`entry.e_usage`、`entry.e_sourcebillnumber` | 明细的源单和核心单据字段用于关联业务单据。整笔审批的唯一来源标识放在表头 |

在测试账套 OpenAPI 开发列表搜索 `payapply`，唯一已注册匹配为「付款申请单支付信息变更」。它用于变更已有单据，不能用来新增或读取暂存单。据此用「操作API」零代码发布保存、查询接口，发布后按下表顺序实测。

| # | 动作 | 结果 |
| --- | --- | --- |
| 1 | 保存接口首次调用，请求体沿用契约示例值 | HTTP 200、`errorCode 603`：申请组织编码 `0dSP4` 当前用户无该组织权限。证明请求已进入业务校验层，示例值不可直接使用 |
| 2 | `data` 按契约示例写成数组 | `errorCode 500`：JSONArray cannot be cast to Map。该保存服务只接受 `data` 为单张单据对象 |
| 3 | 数组形式外层补 `pageSize`/`pageNo` | `errorCode 400`：页大小 pageSize 不能为空 |
| 4 | `data` 改为对象、外层带分页参数 | 进入业务层，`errorCode 400`：30 个基础资料与单据头字段「必填」，明细 `e_approvedseleamt` 必填 |
| 5 | 基础资料按完整套（id、masterid、number、name、simplename）传入后重试 | `errorCode 400`：`billno`、六个 `_number`、三个 `_simplename` 必填。确认空字符串按「未填」处理 |
| 6 | 补齐上述字段（来源编号 `202612230001`） | 成功：`successCount 1`、`billStatus true`、`type Add`，单号 `FKSQ-API-20261223-01`，单据 id `2640645883154138112`，分录 id `2640645882852147200` |
| 7 | 同一请求体再次发送 | 成功：`type Update`，`id`、`number`、分录 id 均不变，未产生第二张单 |
| 8 | `ap_payapply_query` 按 `billno = FKSQ-API-20261223-01` 查询 | `totalCount 1`，`billstatus A`（暂存）、`paystatus Unpaid`、`trdbillno 202612230001`，明细 1 行 1.00 元 |
| 9 | 新发布的 `ap_payapply_query_trd` 按 `trdbillno = 202612230001` 查询 | `totalCount 1`，命中同一 id 与同一单号，证明可按来源编号精确回查 |
| 10 | 保存请求补 `approvalamount`、`aprseleamount` 后重推 | `type Update`（同一 id、同一单号）；回查 `approvalamount`、`aprseleamount` 由 0 变为 1，`settlecurrency_*` 字段齐全 |
| 11 | 用全新来源编号 `202612230002`、单号 `FKSQ-API-20261223-02` 从零复验，再重推，再回查 | `type Add`（id `2640954596310152192`、分录 id `2640954596083658752`）→ `type Update`（id、单号、分录 id 均不变）→ `ap_payapply_query_trd` 按来源编号回查 `totalCount 1`，`billstatus A`、`approvalamount 1`、`trdbillno 202612230002`。证明新建与幂等可重复，不依赖首笔样单 |

- 保存接口的系统保存参数已删除 `forcedSubmit`、`multiOps` 两行，实测单据停留在「暂存」，未提交、未审核。
- 查询返回的 `filter` 中可见系统自动追加的数据权限条件 `applyorg in (100000)`，调用方不应自行拼接。
- `FKSQ-API-20261223-01` 是接口验证样单，金额 1.00 元，来源编号 `202612230001`；`FKSQ-API-20261223-02` 是第二笔复验样单，来源编号 `202612230002`，用于确认新建与幂等可重复。页面老单 `FKSQ-00000004` 保留作页面验证对照。
- 首轮与后续各轮的配置修正（候选键、请求体、必填口径）已按实测结论更新到本节与「接口实测记录」。

#### 1 元样单页面必填清单

以下「是」表示在本次「其他付款申请」页面看到必填红标。页面原值、自动带出和自动计算项均列在示例值里。此表用于核对接口请求，页面必填项和实体属性不能直接替代 OpenAPI 契约。

| 字段名 | 是否必填（页面红标） | 示例值 |
| --- | --- | --- |
| 申请组织 | 是 | 测试账套组织，页面带出 |
| 单据编号 | 是 | `FKSQ-00000004`，系统生成，实体属性 `billno` |
| 单据类型 | 是 | 其他付款申请，手工选择 |
| 申请日期 | 是 | `2026-12-21`，按样单填写 |
| 单据状态 | 是 | 暂存，系统设置，实体属性 `billstatus` |
| 申请人 | 否 | 测试登录人员，页面带出 |
| 请款事由 | 否 | 「测试」及页面验证标记，实体属性 `applycause` |
| 结算组织 | 是 | 测试账套组织，页面带出 |
| 付款组织 | 是 | 测试账套组织，页面带出 |
| 明细付款用途 | 是 | 其他付款，随单据类型带出 |
| 明细往来单位类型及往来单位 | 否 | 类型显示默认「供应商」，往来单位留空 |
| 明细收款单位类型 | 是 | 人员，手工选择，对应 `entry.e_rectunittype` |
| 明细收款单位 | 是 | 测试人员「测试」，按工号 `BTEST202612210011` 选入 |
| 明细申请金额 | 是 | 1.00 元，手工填写，对应 `entry.e_appseleamount` |
| 明细核准金额 | 是 | 1.00 元，由页面随申请金额带出 |
| 明细预计付款金额 | 否 | 1.00 元，页面计算 |
| 结算币种、付款币种 | 当前页未见红标 | 回查页面均为人民币 |
| 期望付款日、付款条件、对方银行资料及核心单据 | 本次未核验接口必填性 | 本次页面保存未录入 |

#### 页面验证，非接口验证

- 已建测试人员「测试」，在「人员」收款方选择器中按工号 `BTEST202612210011` 查回并选入，登录账号保持禁用。工号内含样单编号仅便于识别测试数据，**测试值不代表正式编码规则**，工号也不作为来源查询键。
- 已通过的飞书编号 `202612210011` 对应人民币 1.00 元的页面样单。这次在金蝶请款事由追加 `[飞书来源编号:202612210011]`，列表以「请款事由包含该编号」回查到唯一记录。**这是页面验证方案，正式方案改为 `instance_code` 精确匹配**。请款事由可能被编辑或复制，包含匹配可能误命中。
- 回查单号 `FKSQ-00000004`，单据状态「暂存」，付款状态「未付款」，排款状态「未排款」。该单未提交或审核。该单的 `trdbillno` 为空，按来源编号查询查不到它，仅可按 `billno` 回查。OpenAPI 保存与查询的请求结构、返回字段和实际响应已于 2026-12-23 实测，见「OpenAPI 向导核对与验证结果」与「接口实测记录」。

#### 接口实测记录

测试账套 `https://ryhk.test.kdgalaxy.com`，租户「广东茹翼航空科技有限责任公司」，以下接口均由「操作API」零代码发布，API 状态为「内测」，第三方应用授权已开启。

| 接口 | API 编码 | 操作方式 | 地址 |
| --- | --- | --- | --- |
| 付款申请单保存 | `ap_payapply_save` | 保存 | `/kapi/v2/bo13/ap/ap_payapply/ap_payapply_save` |
| 付款申请单查询 | `ap_payapply_query` | 查询 | `/kapi/v2/bo13/ap/ap_payapply/ap_payapply_query` |
| 付款申请单按来源编号查询 | `ap_payapply_query_trd` | 查询 | `/kapi/v2/bo13/ap/ap_payapply/ap_payapply_query_trd` |

通用地址模板 `https://ryhk.test.kdgalaxy.com/kapi/v2/bo13/{appId}/{formId}/{servicename}`，本组 `appId = ap`、`formId = ap_payapply`。

**保存请求（实测通过的原样报文）**

`data` 为单张单据对象，分页参数在外层。空字符串按「未填」处理，基础资料必须成套传入。

```json
{"data":{
 "billno":"FKSQ-API-20261223-01",
 "billstatus":"A",
 "applyorg_id":"100000","applyorg_masterid":"100000","applyorg_number":"ryhk.test",
 "applyorg_name":"广东茹翼航空科技有限责任公司","applyorg_simplename":"茹翼航空",
 "settleorg_id":"100000","settleorg_masterid":"100000","settleorg_number":"ryhk.test",
 "settleorg_name":"广东茹翼航空科技有限责任公司","settleorg_simplename":"茹翼航空",
 "payorg_id":"100000","payorg_masterid":"100000","payorg_number":"ryhk.test",
 "payorg_name":"广东茹翼航空科技有限责任公司","payorg_simplename":"茹翼航空",
 "billtype_id":"668016814621498368","billtype_masterid":"668016814621498368",
 "billtype_number":"ap_payapply_oth_BT_S","billtype_name":"其他付款申请",
 "paycurrency_id":"1","paycurrency_masterid":"1","paycurrency_number":"CNY","paycurrency_name":"人民币",
 "paycurrency_sign":"￥","paycurrency_isshowsign":true,"paycurrency_priceprecision":2,"paycurrency_amtprecision":2,
 "settlecurrency_id":"1","settlecurrency_masterid":"1","settlecurrency_number":"CNY","settlecurrency_name":"人民币",
 "settlecurrency_sign":"￥","settlecurrency_isshowsign":true,"settlecurrency_priceprecision":2,"settlecurrency_amtprecision":2,
 "applydate":"2026-12-23","exchangerate":"1",
 "applyamount":"1","appseleamount":"1","approvalamount":"1","aprseleamount":"1",
 "applycause":"飞书联调测试 [飞书来源编号:202612230001]","trdbillno":"202612230001",
 "entry":[{
   "e_rectunittype":"bos_user","e_asstacttype":"bd_supplier",
   "e_applyamount":"1","e_appseleamount":"1","e_approvedamt":"1","e_approvedseleamt":"1",
   "e_duedate":"2026-12-23","e_payamount":"0","e_pretaxamt":"0","e_paidamt":"0",
   "e_remark":"","e_corebillno":"","e_settlerate":"1","e_settleratedate":"2026-12-23",
   "e_freezestate":"unfreeze","e_paymentchannel":"notbei"
 }]
},"pageSize":10,"pageNo":1}
```

**保存响应**

```json
{"data":{"failCount":"0","result":[{"billIndex":0,"billStatus":true,
 "entryIds":{"entry":["2640645882852147200"]},"errors":[],
 "id":"2640645883154138112","keys":{"trdbillno":"202612230001"},
 "number":"FKSQ-API-20261223-01","type":"Add"}],"successCount":"1"},
 "errorCode":"0","message":null,"status":true}
```

同一请求体第二次发送时，仅 `type` 变为 `Update`，`id`、`number`、分录 id 全部不变。

**查询请求**

```json
{"data":{"trdbillno":"202612230001"},"pageSize":10,"pageNo":1}
```

`ap_payapply_query` 用 `{"data":{"billno":"FKSQ-API-20261223-01"}}`，其余相同。两个查询接口各自只有一个等值条件，条件为「与」关系，同一接口内多条件任一留空即查不到，调用方只传需要的那一个条件键。

**响应结构**

```json
{"data":{"filter":"[applyorg in (100000) AND 1 = 1 AND trdbillno = '202612230001']",
 "lastPage":true,"pageNo":1,"pageSize":10,"rows":[{...}],"totalCount":1},
 "errorCode":"0","message":null,"status":true}
```

**判定口径**

| 场景 | 成功判据 | 失败含义 |
| --- | --- | --- |
| 保存 | `errorCode = "0"` 且 `status = true` 且 `data.successCount = "1"` 且 `data.result[0].billStatus = true` | `400` 平台参数必填缺失；`603` 业务校验失败（组织权限、基础资料校验等）。错误详情在 `data.result[0].errors[].rowMsg`。HTTP 200 不代表成功 |
| 查询 | `errorCode = "0"` 且 `totalCount = 1` | `totalCount = 0` 未命中；`> 1` 视为来源编号重复，须报警转人工 |

**实测得到的行为约束**

1. 基础资料字段全部成套必填：`_id`、`_masterid`、`_number`、`_name`、`_simplename`（币种另有 `_sign`、精度、`_isshowsign`）。只传 `_number` 会被判缺参。组织编码为 `ryhk.test`，`id` 与 `masterid` 为 `100000`，与编码不同名。
2. `billno` 在接口层为必填非空。中间件需自行生成单据编号（本次用 `FKSQ-API-` 前缀临时编号），或后续把该参数的必填改「否」后交系统按编码规则生成。
3. `approvalamount`、`aprseleamount` 不会由 `applyamount` 自动带出。不传时为 0，需显式传值，否则单据核准金额为 0。
4. 明细「收款单位」的值字段名尚未确定：返回中只有 `e_rectunittype`、`e_assacct`、`e_assacctname`，本次未传收款方仍可保存成功，页面样单的收款单位是人员「测试」。需另行确认业务上是否由收款方类型或付款用途带出。
5. 候选键：表头 `trdbillno` 加分录 `e_corebillno`。分录 `e_corebillno` 在无核心单据时为空，多条明细可能候选键重复，尚未用「一条有值一条为空」验证，多明细场景须先补测。
6. 接口层的「必填」指键必须存在且非空，字符串 `""` 与 `null` 均判为未填。

#### 支付申请银行账户字段取值修复（2026-12-24）

- **现象**：已通过支付申请 `202612210011`（模板 `FE4B99C5-D682-4197-B689-3B3089E81F91`）在交付页校验报 `bankAccountRef must be nonblank text`，界面状态「飞书字段缺失或格式不符」。其余字段（费用项目、付款事由、付款金额、付款控制、付款日期）均通过，仅银行账户一项卡住。
- **根因**：飞书账户控件（`widget16510493228640001`，type=account）接口返回的 `value` 是 JSON 对象而非文本；校验环节按非空字符串读取，类型不符即抛错。
- **真实账户对象子键（脱敏）**：
  - 纯字符串：`widgetAccountName`（户名）、`widgetAccountNumber`（账号）、`widgetAccountRemark`（备注）；
  - 嵌套对象 `{value, text}`：`widgetAccountBankArea`（地区）、`widgetAccountBankBranch`（支行）、`widgetAccountBankName`（开户行）、`widgetAccountType`（类型）。
- **修复方式**：支付模板规则增加 `fieldValuePointers`，`bankAccountRef` 经 JSON Pointer 取 `/widgetAccountNumber`（账号）纯文本；指针只指向纯字符串子键，不直接指向 `{value,text}` 嵌套对象。
- **改动文件**：
  - `examples/finance-preview.example.json`：兜底规则支付模板加上述指针；
  - `examples/simulated-approval-samples/finance-preview.mock.json`：mock 规则同步同一指针；
  - `examples/simulated-approval-samples/payment.json`：夹具账户值由字符串改为对象，账号演示值仍为 `MOCK-BANK-ACCOUNT-001`。
- **验证**：全量 `mvn test` 105 项通过；提交 `a882e72`，分支 `dev/finance-real-preview`。
- **测试机实测（2026-12-24 15:05:39）**：测试机拉取更新后，支付单 `202612210011`（汪晓琴 / ID-000010，测试部门，已通过）状态由「飞书字段缺失或格式不符」变为「飞书字段已核验 · 待接金蝶付款申请接口」；人员自动映射结果 1/1 匹配通过（组织 `1905925e0a959c9a → ryhk.test`、员工 `58922bdd → ID-000010`、部门 `2026001 → Org-00003`，真实目录版本 7）。字段校验环节闭环；下一步为真实建单与回查，收款方字段名等缺口见「支付链路字段对照与静态缺口」。
- **边界**：该指针仅用于只读字段校验取账号占位，不写入金蝶保存报文；户名、开户行、支行、账户类型本次暂未映射。

#### 交付页支付推送

已通过的支付审批可在交付页选择「核验字段」或「检查并推送」。核验使用 GET，推送使用 POST。推送按飞书实例编号 `trdbillno` 查单，新建暂存单后按同一编号回查确认。重复推送沿用已验证的 `Update` 路径并复用原单号。金额不一致时返回 `AMOUNT_MISMATCH`。推送结果和单号写入 `finance_push_status`。

部署时在凭证目录放置 `payment-kingdee.json`，参考 `examples/payment-kingdee.example.json`。交付页从 `defaultOrgCode` 取组织；已有配置只包含一个组织时可沿用该组织。收款方类型取 `defaultPayeeType`，缺省为 `bos_user`，收款方编码和银行资料留空。飞书实例编号完整写入来源字段，超长时只缩短生成的金蝶单号，保存前仍会检查单号冲突。

**连接凭证（2026-12-25 起）**：Web/Spring 路径已复用全局 `EnterpriseApiClient` 连接（与报销同一套全局凭证、同一测试主体 `ryhk.test`），支付 json 不再读取 `baseUrl`、`credentialsDirectory`、`clientId`、`username`、`accountId` 五项连接凭证；这五项仅独立 CLI 运行时需要。测试机支付 json 只填业务字段：组织、单据类型、币种、单号前缀、事由、收款方绑定、默认收款方类型。当前已核对的业务取值（凭证目录下 `payment-kingdee.json`，不含真实凭证）：

```json
{
  "billNumberPrefix": "FKSQ-API-",
  "applyCause": "飞书联调测试",
  "defaultOrgCode": "ryhk.test",
  "defaultPayeeType": "bos_user",
  "organizations": {
    "ryhk.test": {
      "id": "100000", "masterid": "100000", "number": "ryhk.test",
      "name": "广东茹翼航空科技有限责任公司", "simplename": "茹翼航空"
    }
  },
  "billType": {
    "id": "668016814621498368", "masterid": "668016814621498368",
    "number": "ap_payapply_oth_BT_S", "name": "其他付款申请", "simplename": ""
  },
  "currency": {
    "id": "1", "masterid": "1", "number": "CNY", "name": "人民币", "simplename": "",
    "sign": "￥", "isshowsign": true, "priceprecision": 2, "amtprecision": 2
  },
  "payeeBindings": {
    "bos_user": { "codeField": "" },
    "bd_supplier": { "codeField": "" }
  }
}
```

后续待确认的范围包括收款方与银行资料落点、付款事由／日期／费用项目映射、源单关联、提交和审核、支付发票查重及多明细候选键。当前交付页仅保存单明细暂存单。

#### 支付链路字段对照与静态缺口（2026-12-24，本机静态核对）

说明：以下按「飞书支付模板控件 → 归一化字段 → 金蝶付款申请报文」逐行核对，仅读代码与配置，未连真实系统。状态：✅ 取值已进报文；🟡 归一化有值但报文未使用（金蝶对应字段待确认，暂不判为漏填）；🔴 字段名或口径未确认；⚙️ 配置注入或固定默认值，非飞书取值。

**表头字段**

| 飞书控件（控件 ID / 类型） | 归一化字段 | 金蝶报文落点 | 编码 / 默认值 | 状态 |
| --- | --- | --- | --- | --- |
| 明细金额合计（`deriveAmountFromLines`） | `amount` | `applyamount`/`appseleamount`/`approvalamount`/`aprseleamount` | 明细行金额合计 | ✅ 已通 |
| 银行账户 `widget16510493228640001`（account） | `bankAccountRef`（pointer `/widgetAccountNumber` 账号） | 收款方往来单位成套引用 `e_asstact_id`/`e_asstact_masterid`/`e_asstact_number`/`e_asstact_name`；户名/开户行/账号落点待定 | 收款方编码当前传空 | 🟡 字段名已核到；飞书收款方编码来源与银行资料是否进报文待确认 |
| 付款控制 `widget17920542851380001`（radioV2） | `paymentControl` | 报文未见对应字段 | — | 🟡 归一化有值，金蝶落点待确认 |
| 付款日期 `widget16510493109960001`（date） | `paymentDate` | `applydate` 取服务当天日期，未用飞书付款日期 | 服务当天 | 🟡 日期口径待确认（提单日 vs 付款日期） |
| 币种（配置 `currency=CNY`） | `currency` | `paycurrency`/`settlecurrency` 配置注入 | `CNY` / id `1` / ￥ / 精度 2 | 🟡 已配置，未走实时查询 |
| 申请人 / 组织（人员映射 1/1 通过） | `applicantId` | `applyorg`/`settleorg`/`payorg` 组织成套引用 | `ryhk.test` / `100000` / 广东茹翼航空 | ✅ 组织已注入 |
| 关联审批 `widget17920540716250001`（connect，非必填） | `relatedApprovalRefs` | 报文未见 | — | 🟡 未使用 |
| 备注 `widget17942747398020001`（input，非必填） | `remark` | 分录 `e_remark` 固定为空 | 空串 | 🟡 未取飞书备注 |
| 是否需相关人员审批 `widget17921294228160001`（radioV2） | 未归一化（支付 `fields` 未配） | 报文无 | — | 🔴 未映射 |
| 附件 `widget16510493307470001`（attachmentV2，非必填） | `attachmentRefs` | 报文无 | — | 🟡 未使用 |

**明细字段（`lineFields`）**

| 飞书控件（控件 ID / 类型） | 归一化行字段 | 金蝶分录落点 | 编码 / 默认值 | 状态 |
| --- | --- | --- | --- | --- |
| 费用项目 `widget17924595150330001`（radioV2） | `expenseItem` | 分录费用项目字段未见 | — | 🟡 归一化有值，金蝶字段待确认 |
| 付款事由 `widget16510492382000001`（textarea） | `paymentReason` | `applycause` 当前取配置 `applyCause`，未取飞书事由 | 配置「飞书联调测试」 | 🟡 事由落点待确认（表头 `applycause` / 分录 `e_remark`） |
| 付款金额 `widget16510492513760001`（amount） | `amount` | `e_applyamount`/`e_appseleamount`/`e_approvedamt`/`e_approvedseleamt` | 明细金额 | ✅ 已通 |

**配置 / 固定值（非飞书取值）**

- 组织 `applyorg`/`settleorg`/`payorg`、单据类型 `billtype`、币种由 `payment-kingdee.json` 配置注入；
- 单据类型 `billtype`：`ap_payapply_oth_BT_S` / id `668016814621498368` / 其他付款申请；
- 收款方类型 `e_rectunittype`：`bos_user`（个人，默认）/ `bd_supplier`（单位），取自配置 `defaultPayeeType`；
- 往来单位类型 `e_asstacttype`：当前固定 `bd_supplier`，⚠️ 待确认是否应随收款单位类型变化；
- 账期 `e_duedate`/`e_settleratedate` 取当天；结算率 `e_settlerate=1`；付款渠道 `e_paymentchannel=notbei`；冻结状态 `e_freezestate=unfreeze`；`e_payamount`/`e_pretaxamt`/`e_paidamt=0`；
- 单号 `billno`：前缀 `FKSQ-API-` + 飞书实例号；单据状态 `billstatus=A`（暂存）；来源号 `trdbillno` = 飞书实例号；
- 收款方编码 `payeeCode` 当前传空；编码字段待 `e_asstact.number`（成套 `e_asstact_id/masterid/number/name`）。

**金蝶界面必填字段核对（2026-12-25 付款申请单截图，测试账套 `ryhk.test`）**

表头红星必填：申请组织、单据编号、单据类型、申请日期、单据状态、结算组织、付款组织；申请人、请款事由不带红星、可空。

明细（分录）红星必填：付款用途、往来单位类型、往来单位、收款单位类型、收款单位、申请金额、核准金额；对方银行账号、核心单据号等不带红星。

- 付款用途字典（弹窗可选）：`201` 采购付款、`202` 预付款；对应飞书 `expenseItem`，分录落点待确认。
- 收款单位类型下拉：供应商、人员、公司、客户、其他往来单位；代码当前只覆盖 `bos_user`（人员）/ `bd_supplier`（供应商）两类。
- 单据类型下拉：销售退款申请、采购付款申请、其他退款申请、其他付款申请；当前配置为「其他付款申请」，历史手工单为「采购付款申请」，演示落哪个类型待确认。

**静态核对出的缺口（待外部确认后再动代码）**

1. **收款方（往来单位）编码字段已核对（2026-12-24，付款申请单 `ap_payapply_save` 实体属性）**：往来单位基础资料对象前缀 `e_asstact`，成套子属性为 `e_asstact.id`（往来单位.id，Long）、`e_asstact.number`（往来单位编码，String）、`e_asstact.name`（往来单位名称）、`e_asstact.masterid`（主数据编码，Long）；报文按成套引用写 `e_asstact_id`/`e_asstact_masterid`/`e_asstact_number`/`e_asstact_name`。往来单位类型 `e_asstacttype` 区分供应商/人员。注意 `e_assacct` 是「对方银行账号」文本，不是收款方编码。**待确认**：人员（`bos_user`）与供应商（`bd_supplier`）是否都挂在 `e_asstact` 同一对象下、仅靠 `e_asstacttype` 区分；飞书侧收款方编码来源（表单控件或按户名/账号反查）尚未确定。
2. 收款方类型（人员/供应商）来源控件未映射：建单路径从明细取 `payeeType`，但支付 `lineFields` 无对应控件，需确认由哪个飞书控件判定。
3. 账户户名/开户行/支行/类型是否随报文传入待定。
4. 付款事由、付款日期、费用项目归一化有值但报文未使用，落点待金蝶字段清单确认。
5. 组织/供应商/人员/币种基础资料查询接口是否发布未验证，当前配置注入。
6. 是否关联合同、采购源单或应付单据；保存后是暂存还是继续提交/审核，待甲方确认。
7. 多明细候选键 `e_corebillno` 重复风险待双明细样单补测。
8. **供应商管控策略卡点（金蝶管理员后台权限项，2026-12-25 确认）**：付款申请单点「往来单位」报红条「当前基础资料没有配置控制策略，请联系管理员在【基础服务云】→【企业建模】→【管控策略】→【管控策略设置】中增加供应商的管控策略和创建组织」。进到该页选到 基础服务云 → 供应商（`bd_supplier`）后，「新增创建组织」按钮灰置，点左上角「新增」提示「只有管理员有操作权限，请联系管理员」。当前操作员账号无权限，代码与飞书表单均无法绕过；需金蝶管理员账号在创建组织表新增当前主体「广东茹翼航空 / 100000」并保存。另需确认供应商基础资料列表中是否已有启用的供应商档案——策略放开后下拉也得有已建档数据才能选。
9. **收款单位类型覆盖不全**：金蝶下拉有公司、客户、其他往来单位等类型，代码当前仅人员/供应商两类，待确认测试场景是否只用到这两类。

以上缺口在字段名和口径确认前不改代码；确认后由 Codex 按提示词改映射。

#### 待甲方确认

1. **改模板的权限与安排。** 由甲方指定有权编辑该支付模板的飞书审批管理员，在约定窗口先发布并验证测试模板。改完通知财务提单负责人和 B 模块联调负责人，同步模板版本、控件 ID、选项值和生效时间。若当前账号无权限，由甲方管理员操作或通过正式授权处理。
2. **存量与提单流程。** 确认新必填项对存量未完结、重提、历史回补及其他入口发起的支付申请有何影响。飞书后台改动对修改后提交的审批生效，旧实例可能缺少新字段。存量缺字段时暂停同步，按甲方确认的补录或重提流程处理。上线前验证桌面端、移动端和现有自动发起入口。 [飞书审批常见问题](https://www.feishu.cn/hc/zh-CN/articles/360045410394-%E5%AE%A1%E6%89%B9%E5%B8%B8%E8%A7%81%E9%97%AE%E9%A2%98)
3. **金蝶选项动态读取。** 验证当前飞书租户能否用外部选项按类型读取金蝶现有资料，并在审批详情稳定带回名称和编码。若不支持动态读取或编码回带，保留必填文本编码字段，由提单人根据甲方提供的资料填写，在建单前按编码核验金蝶资料是否存在且有效。 [飞书审批外部选项相关说明](https://www.feishu.cn/hc/zh-CN/articles/360049067392-%E9%A3%9E%E4%B9%A6%E5%AE%A1%E6%89%B9%E5%8A%9F%E8%83%BD%E6%9B%B4%E6%96%B0%E6%97%A5%E5%BF%97)
4. **收款方口径与编码字段（支付）。** 编码字段已核到往来单位 `e_asstact.number`（成套 `e_asstact.id/number/name/masterid`）。待确认：收款方走人员还是供应商；人员与供应商是否共用 `e_asstact` 对象、仅靠 `e_asstacttype` 区分；飞书侧收款方编码从哪个控件取。当前保存报文未传收款方编码仍可暂存，单据业务上不完整。
5. **银行账户资料是否进报文（支付）。** 确认户名、开户行、支行、账号是由收款方基础资料带出，还是需要随付款申请单报文传入；据此决定是否把账户对象其余子字段映射到单据。
6. **基础资料查询接口（支付）。** 确认金蝶侧组织、供应商、人员、币种的查询接口是否已发布；当前组织与币种由配置注入，未走实时查询校验。
7. **多明细候选键复测（支付）。** 分录 `e_corebillno` 在无核心单据时为空，多条明细可能候选键重复；需用「一条有值、一条为空」的双明细样单补测幂等与唯一性。
8. **付款事由/日期/费用项目落点（支付）。** 确认飞书付款事由写进表头 `applycause` 还是分录 `e_remark`；付款日期取提单日还是飞书填的付款日期；费用项目编码写入分录哪个字段。
9. **源单关联（支付）。** 确认付款申请是否需要关联合同、采购申请单或应付单据；需关联时注明编号来源。
10. **建单后状态（支付）。** 确认保存后是仅暂存，还是需要继续提交、审核；对应提交/审核接口是否已发布。
