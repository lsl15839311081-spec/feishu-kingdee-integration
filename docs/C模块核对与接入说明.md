# C 模块核对与本地补充

范围为采购与供应链，按本次七项清单核对。物料按名称/型号自动匹配继续暂缓，只使用已确认的组织、物料、单位编码。本次补充通过采购分支 `dev/supply` 集成到 `main`，未部署或创建真实单据。代码合并不代表线上环境已经启用。

## 飞书演示与线上状态

- 已在采购测试表单连接独立演示多维表格：型号 A 带出物料编码 DEMO-MAT001、名称、规格、单位、单价和可用余量 8；切换型号 B 后编码变为 DEMO-MAT002，可用余量变为 15。
- 此配置保存在飞书，不属于 Java 源码；当前引用区位于采购表单底部，尚未整合到原费用明细的每一行。演示数字不等于真实金蝶库存。
- 提交时占用、驳回或撤回时释放、出库成功后回写飞书余量均未接通。引用多维表格本身不会自动扣减库存；采购申请本身也不应扣减现有库存。
- 线上平台当前物料页可读取两条金蝶物料；本次新增的库存查询和任务入口仍需部署后验证。未获得服务器部署目录及部署方式，不能将本地测试作为线上验收。
- 本次本地 Maven 测试共 143 项，失败 0、错误 0。覆盖接口适配与任务处理，不包含真实飞书回写或金蝶完整联调验收。

## 金蝶出入库单据目录同步（2026-12-23）

- 平台原「其他出库 / 其他入库记录」只查询飞书触发的后台任务，看不到金蝶手工新增或修改的单据。本次新增只读目录同步，把金蝶其他入库单、其他出库单列表写入 `kingdee_inventory_snapshot`，并在交付页「金蝶出入库单据目录」显示。
- 已确认的列表接口为 `POST /v2/im/im_otherinbill/getList` 和 `POST /v2/im/im_otheroutbill/getList`。请求体必须包含 `data.start_biztime`、`data.end_biztime`，可选 `billstatus`、`org_number`（数组）、`billno`；分页使用 `pageNo`、`pageSize`。默认回溯 30 天，可在 `supply-inventory-catalog.json` 的 `lookbackDays` 中设置 1 至 90 天。
- 列表返回 `data.rows`，其中 `billentry` 已带物料编码/名称、数量、单位名称、仓库名称等。缺少组织编码、单位编码或仓库编码时，按单号调用 `POST /v2/im/im_otherinbill/query` 或 `POST /v2/im/im_otheroutbill/query` 补充；这只读查询，不写回金蝶。
- 有 `document_relation` 关联的单据显示飞书审批来源，其余显示为金蝶手工；同步目录只读，不新增飞书审批关联，也不改变库存。
- 新增入口：`GET /api/delivery/c/inventory/catalog`、`POST /api/delivery/c/inventory/catalog/refresh`。示例配置为 `examples/supply-inventory-catalog.example.json`，复制到私有目录后可覆盖路径、组织、过滤条件和回溯天数。
- 该功能尚未部署到测试服务器或执行真实调用。部署后点击「同步金蝶出入库单据」，应能查到 `QTRK-261223-000001`；随后用相同组织、材料仓、物料和单位查询金蝶可用量。

## 合并后的部署注意

采购建单默认使用 BASIC 映射：审批通过且已配置组织和物料映射后，只向金蝶发送已确认的标准字段（物料、单位、数量和需求日期），价格、金额、规格由金蝶按自身规则处理。审批中源物料编码若在金蝶物料目录中**精确匹配且仅属于一个组织**，系统会自动生成并保存 BASIC 映射，不再需要逐条点击配置；编码为空、近似匹配或跨组织多义时继续要求人工映射。只有显式设置 `lineMappingMode=STRICT` 且补齐已确认的金额规则、真实价格查询契约和字段规则时，才启用严格逐行金额校验；资料缺失时停止严格模式建单。不要猜测或添加标准 API 不支持的字段。新增出入库调度继续默认关闭。

## 七项结论

| 清单 | 现状与本次补充 | 尚需完成 |
| --- | --- | --- |
| 原版采购审批映射及建单 | 保留原版模板解析及真实保存入口；补充采购明细校验和完整业务值回查 | 确认字段契约、价格来源、部门/项目映射，真实保存及异常验收 |
| 金额、规格、数量、单位 | 新增数量与单位检查、真实价格查询入口、逐行金额计算与合计；不采用申请人手填金额作为计算结果；保存映射时保留其他规则 | 标准新增 API 未列出规格、金额、交货日期字段，不能编造字段名；需确认金蝶带出/计算规则或甲方扩展接口；含税、精度及价格有效日需确认 |
| 真实物料在飞书引用 | 已有真实物料目录同步及发布逻辑；本次未扩大为自动匹配物料 | 在飞书采购表单配置正式物料表引用，并验证选择后编码/名称/单位 |
| 真实可用量查询及飞书展示 | 本次按官方文档实现 getInventorySum、avbqty、分组/单位/分页核对；增加本地管理页面查询 | 认证调用测试账套并比对页面；飞书引用、余量字段、刷新时机和提交前重查仍待接通 |
| 其他出库真实建单 | 新增模板解析、可配置契约、持久化任务、库存不足拦截、查重/保存/回查、重试及详情页 | 确认领料模板控件、真实查询返回映射和 ERP 来源唯一性后启用并真实验收 |
| 其他入库真实建单 | 共用上述任务流程，IN/OUT 分开处理；标准新增路径和必填字段已在登录后的文档核对 | 确认退料模板、业务日期/来源规则、回查映射、库存生效状态并真实验收 |
| 出入库完整联调 | 新增自动化测试覆盖不足库存、重复处理、审批变更/撤销、超时待确认、未完成分页及库存生效区分 | 飞书通过审批 → 金蝶建单 → 提交/审核/生效 → 库存变化 → 飞书余量更新；需要一套真实测试证据 |

本地测试使用合成审批、模拟 API 返回和 H2 数据库，不等于真实 API 验收。当前没有任何一项因为本次单元测试通过就自动认定完成真实闭环。

## 已在文档确认的库存接口

用户提供的三个库存地址均在测试账套 API 文档中找到，方法为 POST：

| 路径 | 文档名称 | 用途 |
| --- | --- | --- |
| `/v2/im/getInvAccSn` | 即时库存序列号查询接口 API | 序列号维度；不是当前余量查询首选 |
| `/v2/im/getInventorySum` | 即时库存查询汇总接口 API | 当前按组织/仓库/物料/库存单位查询可用量 |
| `/v2/im/getInventoryDetail` | 即时库存明细查询接口 API | 后续批号/仓位等维度核对 |

汇总接口使用说明：[金蝶官方文档](https://vip.kingdee.com/knowledge/754341710154625792)。认证由既有 `EnterpriseApiClient` 处理，本模块不保存密钥。

请求为 `params` 包装，包含 `org`、`material`、`warehouse` 和 `group=org,material,warehouse,unit`，外围包含 `pageNo`、`pageSize`。返回读取 `data.rows`，核对带点号的字段 `org.number`、`material.number`、`warehouse.number`、`unit.number`，读取 `avbqty`。`qty` 是库存数量，`avbbaseqty` 是可用基本单位数量，均不得直接代替 `avbqty`。

查询不会混加不同单位；要求返回页码、lastPage 完整，拒绝重复分组和不匹配的组织/物料/仓库。无匹配行、缺少可用量、接口错误均返回失败，只有真实返回的 0 才显示 0。实际负可用量保留。

## 已在文档确认的出入库字段

| 业务 | 新增路径 | 单据类型 | 业务类型 / 库存事务 |
| --- | --- | --- | --- |
| 标准其他出库 | `/v2/im/im_otheroutbill/batchAdd` | `im_OtherOutBill_STD_BT_S` | `355` / `355` |
| 标准其他入库 | `/v2/im/im_otherinbill/batchAdd` | `im_OtherInBill_STD_BT_S` | `354` / `354` |

均采用 `{data:[单据]}`。必填表头包括 `org_number`、`billtype_number`、`biztype_number`、`invscheme_number`、`biztime`、`billentry`；明细必填 `linetype_number=010`、`material_number`、`qty`、`warehouse_number`，本模块同时要求确认 `unit_number`。

此表仅代表文档确认。业务日期、来源关联、批号/仓位等业务必填要求、查回字段以及库存生效时点，仍需以实际物料和测试账套规则验证。文档未证明来源唯一约束，因此示例的 `sourceReferenceUnique=false`，不会进行写入。单独发送 Idempotency-Key 请求头不等于已经证明 ERP 防重。

## 采购字段差异

已核对标准新增 `/v2/pm/pm_purapplybill/add`：数量 `applyqty`、单位 `unit_number`、单价 `price`、含税单价 `priceandtax`；`reqdate` 的含义是“需求日期”。标准新增字段清单没有独立列出规格、金额或交货日期。

默认 BASIC 映射已在测试环境中验证过可生成金蝶采购申请暂存单，请求明细使用 `entryreqorg_number`、`linetype_number`、`material_number`、`unit_number`、`applyqty`、`entrypurog_number`，并把飞书期望交付日期写入 `reqdate`。它不发送 `price`、`amount` 或规格字段，避免把未确认的字段写入金蝶。若审批没有人工映射，系统会按源物料编码在 `integration_material_catalog` 中查唯一精确匹配，命中后自动保存映射并继续建单；不按名称、型号或手工猜测物料。

严格模式需要显式设置 `lineMappingMode=STRICT`，并配置 `lineFields`、`amountRule` 及真实价格查询契约。示例 `purchase-rules-strict.example.json` 中的空字段和 `confirmed=false` 是有意保留的阻塞项，不能把随意猜测的名称填进去。历史规则如未设置 `lineMappingMode`，会按 BASIC 运行；需要严格校验的规则必须主动配置。

金额函数支持逐行 `数量 × 已确认真实单价`，两位小数 HALF_UP 后汇总；该规则必须人工确认后启用。价格查询使用的含税口径必须与采购规则一致。价格按期望交付日生效的规则也仅为当前支持选项，业务未确认时保持停用。若最终由金蝶计算金额、规格由物料自动带出，应按验证后的回查字段调整契约和核对方式，不要向标准 API 添加不支持的字段。

严格模式采购查回要求来源编号、组织、单号以及完整明细匹配；BASIC 模式按确定性单号、组织及来源编号核对，并确认单据 ID 存在。若列表 API 不返回所需字段，应接入已确认的详情接口。已建采购单的审批撤销、状态变化、明细变化或缺少基线会进入 REVIEW_REQUIRED 并保留日志；重复轮询同一异常不重复记日志，恢复原字段也不会自动清除人工复核状态。冲销或业务变更仍需按实际规则处理，不会自动覆盖已执行单据。

出入库响应配置新增必填 `lineWarehouse`，填写相对于每条明细的仓库 JSON Pointer。所有明细仓库均需与命令仓库一致，不能只检查表头或第一行仓库。

## 本地入口和配置

- `/delivery.html` → 库存管理：新增可用量查询与出入库任务、查看详情、重新核对按钮。本地页面不是飞书审批表单。
- `POST /api/delivery/c/available`：`organization`、`warehouse`、`material`、`unit` 四个编码；返回实际可用量、查询上下文、来源、时间。
- `POST /api/delivery/c/price`：已确认的价格契约查询。
- `GET /api/delivery/c/inventory`：最近 100 条飞书触发出入库任务。
- `GET /api/delivery/c/inventory/catalog`：金蝶其他入库/其他出库单据目录，包含手工新增单据。
- `POST /api/delivery/c/inventory/catalog/refresh`：立即同步金蝶出入库单据目录。
- `POST /api/delivery/c/inventory/{飞书实例ID}/retry`：重新读取真实审批并查单，满足条件后处理。
- `POST /api/delivery/catalog/approvals/{飞书实例ID}/outbound`：对已生成采购申请单的审批手动生成并审核领料出库单。

入口沿用现有 real-test 服务及部署访问边界，不能直接公开到无认证的互联网环境。凭证仍使用公共客户端的私有目录，示例配置放在 `examples/`，复制到私有目录时去掉 `.example`。

出入库默认关闭，只有 `integration.real-test.enabled=true`、`integration.real-test.supply-inventory-enabled=true` 且目标为测试账套才可运行；默认每 120 秒查询配置模板最近 30 天审批及数据库已知实例。先完成配置，再开启调度。`verified` 和来源唯一性必须对应真实验证结果。

出入库契约为精确 JSON 模板：lookupTemplate 必须包括 `${approvalId}`、`${organization}`；saveTemplate 还要包括 `${warehouse}`、`${lines}`；lineTemplate 包括 `${material}`、`${unit}`、`${quantity}`。只替换完整字符串变量，保留数量数值类型。响应字段是 JSON Pointer，查询需要明确的分页结束布尔值；接口实际包装不满足时，需要专门适配，不能硬写 true 或只取第一页。

`SAVED_AWAITING_STOCK` 表示已查回单据但未证实库存生效；只有已确认的 `stockEffectiveStatuses` 命中后才回查可用量，成功记录为 `SAVED_STOCK_READBACK`。该状态不代表飞书余量已回写，也不能仅凭一次读数声称所有库存差额已经验收。

## 采购领料出库（2026-12-23 补充）

- 飞书采购审批的「是否涉及仓库」决定库存方向：**是**表示从仓库现有库存领用，生成采购申请单后还要自动生成金蝶**其他出库单**并审核，库存减少；**否**表示需要对外采购，只生成采购申请单，库存不变，等实际到货后再走采购入库。
- 已确认使用金蝶库存管理中的「其他出库单」，不使用「生产领料单」，也不经过采购订单。系统标准接口为 `POST /v2/im/im_otheroutbill/batchAdd`（批量新增）、`POST /v2/im/im_otheroutbill/billbatchAudit`（批量审核）和 `POST /v2/im/im_otheroutbill/query`（详情查询）；金蝶文档中没有其他出库单批量提交接口。标准 `batchAdd` 属于系统开发商 kingdee，当前账号不能修改其操作参数；因此在测试账套复制并发布当前开发商的自定义 API `batchAddAuto`（`POST /v2/bo13/im/im_otheroutbill/batchAddAuto`），在操作参数中配置 `forcedSubmit=submit`，平台新增调用改用该地址，新增后自动提交，再由平台调用 `billbatchAudit` 审核。
- 出库单仓库固定为 `CK-001`，可通过 `integration.real-test.purchase-outbound-warehouse` 修改；组织使用采购申请单关联的金蝶组织；明细使用采购审批物料映射后的金蝶物料、单位和数量。生成前先查询金蝶可用量，库存不足或库存查询失败时不新建出库单、不审核。明细显式填写 `outinvtype_number=110`（普通）和 `outinvstatus_number=110`（可用）；测试账套要求这两个字段不能为空。提交校验还要求领用部门或客户不能为空，表头通过基础资料映射写入审批对应领用部门 `bizdept_number`（本审批为 `Org-00003`）；每条明细写入 `outownertype=bos_org`、`outowner_number=<库存组织>`、`outkeepertype=bos_org`、`outkeeper_number=<库存组织>`，以满足库存事务 355 的出库货主/保管者校验。
- 新增后台任务 `REAL_PURCHASE_OUTBOUND`，任务键为 `REAL_PURCHASE_OUTBOUND:<飞书实例ID>`。新审批：采购申请单生成成功后，如果是「涉及仓库=是」就自动排队创建并审核其他出库单；历史已建采购申请单的审批在采购审批轮询时也会被扫描，满足审批已通过、涉及仓库=是且未建出库单时自动补排任务。页面「生成领料出库单」按钮保留用于手动重试。出库单采用确定性单号 `FKCK-` 加实例 ID 前 16 位，先查单后新增，避免重复建单。
- 新入口：`POST /api/delivery/catalog/approvals/{飞书实例ID}/outbound`。页面审批列表会显示其他出库单号和出库状态；自动任务由后台定时处理，按钮用于立即重试。
- 金蝶要求 `Idempotency-Key` 长度范围为 1 至 48；同一键在防重时间窗内重复使用会被金蝶以 604 拒绝。统一传输层现在每次 HTTP 写请求生成新的 36 位 UUID，不复用旧键。重复单据由业务层先查单、确定性单号或来源字段防重，不依赖 Idempotency-Key。此前自动出库先后出现的 603（幂等键过长）和 604（重复请求）均由此调整处理。
- 当前还没有在真实金蝶测试账套验证新增后直接调用批量审核是否能通过；如果金蝶要求先提交但又没有该接口，需要另行确认处理方式。该流程的本地测试使用模拟接口，不代表真实库存已发生扣减。

## 剩余验收顺序

1. 部署本次目录同步，点击「同步金蝶出入库单据」，核对 `QTRK-261223-000001` 是否显示，以及组织、仓库、物料、数量和来源是否正确。
2. 复用公共客户端在测试环境调用汇总接口，分别验证有库存、零可用量、不同单位和无记录，保留脱敏证据；并用与手工入库单相同的组织、材料仓、物料和单位核对最新可用量。
3. 配置飞书真实物料引用及可用余量展示，确认同一物料跨仓库的显示范围和刷新方式。
4. 确认采购规格/金额/交货日期的处理方式、真实价格契约，并补正式字段规则。
5. 确认领料/退料真实模板与出入库查询/明细契约、来源唯一性、业务日期和库存生效状态。
6. 以其他入库补充可用量，再执行其他出库；验证重复事件、库存不足、超时但实际成功、撤销/变更和服务重启。查回最终金蝶状态并刷新飞书余量后，才勾选完整联调。

预算 API 和系统搭建由甲方承担；独立资产由 D 负责，本次不把这两部分扩到 C。
