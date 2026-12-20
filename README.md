# 飞书金蝶联通项目

本项目为茹翼航空对接飞书通用版和金蝶 AI 星空。员工在飞书填写和审批业务申请。集成服务获取审批结果，将数据交给对应模块校验和转换，再调用金蝶并记录处理结果。网页管理端计划提供同步记录查询、单据核对和异常排查。

## BCD 联合可视化测试分支

本分支基于公共同步服务，整合 B 财务、C 采购、D 固定资产与预算的当前模拟代码。通过 Spring Boot 静态页面访问测试台（默认 `http://127.0.0.1:8080/`）。虚拟机部署时由 Nginx 反向代理到本地 8080 端口，使用项目 MySQL 测试库。

- 可测试差旅报销、支付申请、发票查重、采购申请、固定资产领用/转移/处置及预算余额校验。库存场景目前显示等待模块。
- 联调台支持修改样例、模拟响应丢失、重复提交、查看目标单据及同步历史；预算和发票校验为独立查询，不会自动生成审批建单任务。
- 财务票号查重、采购价格和预算余额使用模拟数据，实际金蝶目标编码、正式查重范围、预算口径及出入库仍待联调。
- 验证方式：`mvn package`、`python examples/verify_sync.py`、`python examples/verify_feishu_procurement.py`。联合测试覆盖 B/C 的重复请求、发票冲突、采购控件解析、D 的资产及预算规则，以及 A 的任务关联和异常回放。H2 和 MySQL 8.4 均可运行。


## 系统结构

| 链路 | 目标 | 当前状态 |
|---|---|---|
| 飞书审批 → 飞书机器人应用 → 中间服务 → 金蝶 | 审批通过后按业务规则创建或处理金蝶单据，记录审批编号、单号和状态 | 已验证费用报销的模拟审批到模拟建单。公共同步服务与 Mock 登记分开，真实事件接收及金蝶调用需在测试环境接通 |
| 金蝶物料 → 中间服务 → 飞书多维表格 → 审批选项 | 在飞书填单时提供来自金蝶的物料选项 | 已定义物料读取和多维表格更新接口。真实查询、写表、更新频率及审批选项联动待验证 |
| 同步记录 → 网页管理端 | 按审批编号查询结果，在异常时定位问题 | 后端已支持按审批编号查询。网页列表、详情及角色权限待开发 |

部署按甲方提供的无需公网入站方案验证。事件接收方式以参考代码和测试环境为准。金蝶的物料同步与库存、预算余额查询是不同的需求。余额展示及提交前校验需分别验证。

## 分工与协作

| 负责人 | 范围 | 分支 |
|---|---|---|
| A · 公共集成 | 飞书和金蝶公共接入、事件分发、物料同步接口、状态记录、重复推送防护、网页管理端和两端联调 | `main` 为集成分支 |
| B · 财务 | 费用报销、支付申请、发票查重与财务字段映射 | `dev/finance` |
| C · 采购与库存 | 采购申请、物料与库存查询口径、领料及退料出入库和字段映射 | `dev/supply` |
| D · 资产与预算 | 固定资产领用、变更和处置，以及预算查询、联动校验和字段映射 | `dev/assets-budget` |

B、C、D 分别收集并核对本模块的脱敏样单、字段编码、业务规则和预期结果。开发前同步最新 `main`，在各自分支开发和自测，然后向 `main` 提交 Pull Request。需要公共接口支持时，请在 PR 中注明调用时点、输入、预期输出和异常样例。

## 公共接口

- `FeishuClient` 读取审批详情。实际事件入口取得审批后，可将审批对象和业务映射交给 `ApprovalSync.receive`。当前 HTTP 入口 `/mock/sync/events` 专用于模拟测试。
- `KingdeeClient` 提供单据保存和查询。建单请求可携带目标表单标识、单据子类型和明细行。已有模拟样例继续支持原有字段结构。真实标识、明细结构及提交或变更操作以实际账套为准。
- `KingdeeMaterialReader` 按组织分页读取物料，`FeishuMaterialOptions` 按组织和物料编码新增或更新选项。两个都是适配器契约，定时任务和真实调用待接入。

## 本地模拟与自动验收

使用 JDK 21 和 Maven，从仓库根目录运行：

```powershell
mvn package
java -jar target/integration-0.1.0.jar
```

默认使用 H2 文件数据库 `data/mock`。在另一个 PowerShell 窗口提交一笔模拟报销并查询结果：

```powershell
$sample = (Get-Content -Raw -Encoding utf8 examples/approvals.json | ConvertFrom-Json).EXPENSE
$body = [Text.Encoding]::UTF8.GetBytes(($sample | ConvertTo-Json -Depth 10))
Invoke-RestMethod http://127.0.0.1:8080/mock/sync/events -Method Post -ContentType application/json -Body $body
Invoke-RestMethod "http://127.0.0.1:8080/mock/sync/$($sample.instanceId)"
```

| 同步状态 | 含义 |
|---|---|
| `SAVED` | 模拟单据已创建或已查回 |
| `SKIPPED` | 审批拒绝或撤销，未生成单据 |
| `REVIEW_REQUIRED` | 已有单据，但审批状态或待写入内容发生变化，需要核实 |
| `UNKNOWN` | 模拟保存响应丢失，重放同一审批时先查单 |
| `AWAITING_MODULE` | 已分发，等待业务模块提供单据映射 |

其他模拟样例见 [审批数据](examples/approvals.json)。构建后运行 `python examples/verify_sync.py` 可验证六类分发、并发重复事件、拒绝、撤销、响应丢失和重启查询。

若使用独立 MySQL 8 测试库，请设置 `MYSQL_URL`、`MYSQL_USER`、`MYSQL_PASSWORD` 环境变量，并以 `--spring.profiles.active=mysql` 启动。表结构见 [schema.sql](src/main/resources/schema.sql)。GitHub Actions 也会在 MySQL 中运行相同的模拟验收。数据库切换只涉及项目本身的记录存储。

## 数据库结构

MySQL 8.4 使用独立数据库 `integration_mock`，字符集为 `utf8mb4`，排序规则建议使用 `utf8mb4_0900_bin`，以保留飞书和金蝶外部标识的大小写区别。应用启动时会依次执行 [schema.sql](src/main/resources/schema.sql) 和 [schema-base.sql](src/main/resources/schema-base.sql)，两个脚本均可重复执行。

| 公共数据表 | 用途 |
|---|---|
| `approval_record` | 按飞书审批实例 ID 保存审批类型、申请人、状态和审批详情 |
| `document_relation` | 保存审批与金蝶目标组织、表单、单号和单据状态的对应关系，支持一份审批关联多张单据 |
| `field_mapping` | 按业务、同步方向、审批模板、金蝶表单及子类型保存字段路径和转换规则 |
| `organization_mapping` | 保存飞书人员、部门或组织标识与金蝶对应组织内编码 |
| `material_mapping` | 保存金蝶组织及物料编码与飞书多维表格记录标识，用于重复同步时定位记录 |
| `sync_task` | 保存任务幂等键、来源、目标、状态、重试次数和计划重试时间 |
| `sync_log` | 保存每次任务调用的结果、错误、耗时和发生时间 |
| `audit_log` | 保存网页管理端查询、重试及配置修改等操作记录 |

在空 MySQL 测试库中，也可从仓库根目录按顺序执行：

```bash
mysql -u integration -p integration_mock < src/main/resources/schema.sql
mysql -u integration -p integration_mock < src/main/resources/schema-base.sql
```

协作约定：

- A 维护公共表结构；B、C、D 在确认实际接口字段、业务规则后提供映射配置及本模块新增表的脚本。B 的发票台账 `finance_invoice` 已在财务分支定义，随财务模块合入。
- 字段映射方向采用 `FEISHU_TO_KINGDEE` 或 `KINGDEE_TO_FEISHU`。字段路径应引用实际接口标识，明细行可用数组路径表示。单据子类型未使用时填空字符串。
- 组织映射类型采用 `PERSON`、`DEPARTMENT` 或 `ORGANIZATION`。物料映射以金蝶组织、物料编码与目标飞书表格共同确定。
- 审批和任务关联通过外键维护；任务幂等键按具体事件或物料同步操作生成。更新记录时由应用同时写入 `updated_at`。日志记录错误摘要和必要的业务标识，避免存储访问令牌、密钥等凭证。
- 审批同步服务同时维护公共记录与原有模拟表。获取审批详情后保存 `approval_record`，先查询已关联金蝶单据，确认建单或查回结果后写入 `document_relation`，并在 `sync_task`、`sync_log` 中记录任务状态和各次调用。接口只返回审批归一化对象时，`raw_payload` 保存该对象的 JSON；缺少的审批模板编码、单据内部 ID 留空，模拟单据缺少的组织或表单编码使用空字符串。
- 同一审批实例使用 `APPROVAL:<instanceId>` 作为任务幂等键。每次重新处理累计一次重试次数并生成新的日志尝试号；模拟保存响应丢失后，任务进入 `UNKNOWN`，待重放查回单号后确认关联。业务异常时回滚本次业务写入，独立记录失败尝试；已有已提交状态继续保留。
- 原有 `sync_record` 查询接口保留，历史模拟记录在再次同步时补写相应公共记录。字段及组织映射由各业务模块接入，物料映射用于物料同步链路，操作日志待网页管理端有明确操作人与权限后接入。自动重试调度和真实接口适配仍待开发。

## 企业环境联调

甲方已提供产品版本、测试账号和字段参考。首轮验证一条真实飞书审批通知能否到达中间服务并在金蝶测试环境查回单号，同时验证一条金蝶测试物料能否经多维表格更新到飞书审批选项。各模块再依据测试结果确认字段映射、单据状态和异常规则。项目按源码交付，Linux 作为优先部署环境。
## 真实采购联调与交付初版

- 交付首页位于 /delivery.html，模拟联调页仍位于 /。
- 真实采购记录使用 sync_task 的 REAL_PURCHASE_TEST 类型与 document_relation 关联。
- 真实查询端点通过本地测试凭证访问飞书和金蝶，仅查询已登记的真实测试记录。金蝶接口使用采购申请单 getList 验证单号、内部 ID 和明细。
- 开启真实查询需配置 integration.real-test.enabled、credentials、feishu-app-id、client-id、username、account-id、kingdee。credentials 指向服务器上仅服务账号可读取的目录，目录内保存 feishu-app-secret、kingdee-test-secret、kingdee-test-identity。正式交付时需配置对应环境参数、登录和数据权限。
- 首轮采购联调使用真实已通过审批、经核对的测试物料替换、金蝶暂存建单及回查；真实物料和组织映射规则仍需业务确认，自动审批事件接收与其他业务真实建单待接入。


## 采购真实同步（交付测试环境）

- 交付页 /delivery.html 提供金蝶采购目录、飞书审批、测试映射、关联单据明细、同步日志、立即同步和筛选。手工新增的金蝶单据也进入目录；仅已确认的审批关联显示飞书审批编号。
- 金蝶采购 getList 分页查询，按内部单据 ID 更新 kingdee_purchase_snapshot；同时更新 document_relation 的状态。默认每 120 秒轮询，可配置 integration.real-test.catalog-interval-ms。同步失败保留最近一次成功数据，在同步日志中记录结果。
- 飞书采购审批使用 instances 列表及详情 API，每 120 秒查询配置模板最近 30 天的审批，既有已发现实例持续查询。可配置 integration.real-test.purchase-template、integration.real-test.approval-interval-ms、purchase-rules.json 的 lookbackDays（1 至 90）。审批通过且具有明确测试映射时，才生成金蝶暂存单。未通过审批等待，未配置映射进入 NEEDS_MAPPING。
- 测试映射可由管理员在网页选择目录中已出现的测试物料及单位，保存后自动轮询处理，也可在凭证目录使用 purchase-rules.json 设置指定审批规则。映射仅适用于指定审批实例；已有金蝶关联的审批不可再次配置。正式物料主数据、人员部门映射以及金额字段仍需扩展。测试映射的备选来源为金蝶采购单明细。
- 示例配置见 examples/purchase-rules.example.json。测试环境默认组织、指定物料与单位以真实测试账套有效编码为准，申请人及部门的正式映射仍待接入。金额暂不写入金蝶单据。
- 建单用确定性单号 FKTEST- + 审批 UUID 去掉连字符后的前 16 位。提交前查询该单号，重试复用幂等键，回查成功后登记关联；金蝶提交、审核由业务人员在金蝶办理。
- 飞书多维表格目标通过凭证目录 purchase-bitable.json 配置 app_token、table_id、url。表中需有文本字段：金蝶单据ID、单据编号、单据状态、组织编码、业务日期、飞书审批编号、物料明细。按金蝶内部 ID 查询表格，新增或更新记录，单据状态随轮询更新；重复同步复用已有记录。将测试表格配置在服务账号私有目录。
- 新增采购快照和审批映射表由 schema-base.sql 自动初始化。真实采购同步使用独立任务类型 PURCHASE_CATALOG、REAL_PURCHASE_APPROVAL，保留模拟联调服务。接口和日志均不返回访问令牌。
- 本版本是测试环境的采购联通功能。正式上线前需接入用户登录、数据权限、正式业务账号和正式映射，并完成 B、C、D 其他业务模块真实接口验收；通知推送、ERP 业务字段价格及完整历史同步仍需扩展。

### 采购验收步骤

1. 在金蝶测试账套手工新增采购申请，等待自动同步或点击立即同步金蝶，按金蝶单号检索。
2. 飞书测试采购审批通过后，在网页同步审批，检查待配置映射提示；选择测试物料、单位及组织保存，下一次同步审批自动暂存建单。
3. 重新同步同一审批，核对不会生成第二张采购申请；查看金蝶审批关联、日志及回查结果。
4. 在金蝶测试账套提交或审核，重新同步金蝶，核对目录、关联单据及飞书多维表格的状态更新。

### 当前测试结果

- 真实飞书采购审批列表读取 15 条，其中 2 条已关联真实金蝶测试采购申请，13 条尚待配置测试映射。
- 金蝶采购目录读取 7 张单据，包含手动新增单据、原联调单据和新增自动建单。重复同步后仍为 7 张。
- 第二张采购单由已通过的飞书审批自动生成并回查成功，使用专门配置的测试物料及单位；第一张联调单状态读取为已审核，第二张为暂存。
- 测试多维表格首次写入 7 条采购记录，重复同步无新增记录。状态、单号、关联审批和物料明细均由金蝶目录同步。
- Maven 19 项测试通过，前端 JavaScript 语法检查通过，Ubuntu 测试服务与 Nginx 页面已经部署并验证。

## A 联调集成（2026-12-20）

BCD 最新提交已合并至集成测试分支，B 财务校验、C 出入库事务及 D 资产卡片/预算余额 Mock 服务均已接入。合并时保留财务与资产分发、采购字段解析以及库存重放保护。完整 H2 Java 测试 48 项通过；三套 HTTP 验收脚本（verify_sync、verify_feishu_procurement、verify_inventory）通过。

### 真实接口公共服务

- EnterpriseApiClient 提供真实飞书审批详情、金蝶统一鉴权、查询及幂等保存调用。B/C/D 可通过该组件接入经实际账套验证的表单 API。保存前必须按业务来源编号查单，回查匹配后再登记关系。
- 采购的真实建单及回查继续沿用现有实现。其他模块先由 RealApprovalCapture 保存真实详情和状态，待对应模块适配实际字段及金蝶 API 后接入真实建单。Mock 业务分发维持独立。
- examples/approval-templates.example.json 是测试模板配置样例，复制至服务器凭证目录 approval-templates.json。两套采购、固定资产、综合报销、会议/培训报销、差旅报销和支付申请共七套模板已验证定义及事件订阅。
- scripts/feishu_approval_receiver.py 依赖 lark-oapi，使用飞书长连接接收已配置模板的事件；查询审批详情后在私有目录 approval-events 保存事件和解析得到的 form。Java 定时任务根据实例 ID 再次查询飞书原始详情并保存 approval_record。轮询作为补偿。
- 固定资产模板已获取完整真实定义，脱敏控件 ID、控件类型及固定选项见 examples/asset-template-fields.json。D 已据此完成控件字段适配，并用真实脱敏领用回调/实例详情样例验证；转移/处置真实样例及金蝶目标 API 仍待联调。该模板此前无历史实例，测试创建时部门控件要求实际 open_department_id，应用通讯录权限仍需补齐。审批中心的网页入口打开桌面客户端。禁止将原始业务明细、凭证或人员信息提交 GitHub。
- 指定模板的定义、实例查询和事件订阅可用。综合报销及会议/培训报销已取得真实审批回调及完整表单；脱敏样例和五套新增模板的字段定义在 examples/real-approval-samples/。差旅需要可关联的出差申请，支付需要测试银行账户，第二套采购需要通过多维表格联动控件校验。跨模板审批列表及通讯录权限仍待审批；库存模板尚未取得。

- examples/finance-preview.example.json 包含已验证的综合报销和会议/培训报销控件映射；综合报销按实际明细金额合计，会议/培训校验表单总金额。真实财务预览为只读字段校验，需要目标金蝶单据 API 合同及编码映射才能开启真实建单。

### 真实公共基础资料

金蝶物料 batchQuery 已验证，按组织物料编码同步基本单位及有效状态到 integration_material_catalog。默认每 10 分钟同步；测试多维表格配置 material-bitable.json，字段为物料标识、组织编码、物料编码、物料名称、基本单位、状态。首次同步实际账套 2 条物料，重复同步更新 0 条。当前飞书审批控件与该新物料表的正式关联仍待配置。人员、部门映射需要应用通讯录读取权限并核对两端真实编码。

### 部署和验收

最新版仍部署于测试虚拟机，交付页 /delivery.html 增加真实物料目录和跨模块审批记录入口，模拟联调台增加入库与出库场景。飞书长连接由 feishu-approval-receiver.service 运行，凭证与原始数据仅存测试虚拟机私有目录。预算真实数据等甲方需求初稿及月底数据。财务、库存、固定资产真实建单和最终验收待真实样例、实际目标表单及字段映射完成后开展。
