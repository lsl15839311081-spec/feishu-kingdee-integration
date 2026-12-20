# C 供应链模块

本模块在团队公共流程上处理采购申请及出入库模拟。甲方负责 API 接口和预算系统；当前不会连接或修改真实飞书、金蝶环境。真实接口的请求地址、鉴权、价格与金蝶单据字段，以甲方接口文档为准。

## 已实现

- 采购：飞书采购实例解析、表头/多行明细映射、交货日期、模拟单价及金额自动计算。
- 出入库：审批通过后建单，出库扣可用量、入库加可用量，按组织、仓库和物料隔离。
- 同物料多行合计校验；库存不足整单回滚；拒绝/撤销不建单；已建单后的变更/撤销转人工核实，不自动反向冲销。
- 库存写入、流水、单据同一数据库事务。并发审批锁定库存行；重复审批不重复扣减，响应丢失后查单恢复。
- 复用 A 的审批、单据关联、同步任务与调用日志。失败后重新投递同一审批可重试，已经失败的尝试保留日志。
- 库存和流水持久化，重启不重置。采购申请不增加库存；实际入库必须使用独立出入库审批编号。

## 运行与验收

Java 21、Maven，在仓库根目录执行：

```powershell
mvn package
python examples/verify_sync.py
python examples/verify_feishu_procurement.py
python examples/verify_inventory.py
java -jar target/integration-0.1.0.jar
```

Java 测试覆盖出入库、并发竞争、幂等、库存不足回滚与重试、非法数量、组织隔离和采购不改库存。HTTP 脚本另验证重启、流水查询和错误码。GitHub Actions 配置分别运行 H2 与 MySQL 8.4 的库存验证。

## 模拟接口

| 接口 | 用途 |
| --- | --- |
| POST /mock/feishu/procurement/preview | 飞书采购实例转换预览 |
| POST /mock/feishu/procurement/sync | 转换并进入公共采购流程 |
| POST /mock/sync/events | 统一采购/出入库审批处理，失败后使用相同 instanceId 重投 |
| GET /mock/sync/{instanceId} | 同步结果 |
| GET /mock/inventory?organizationCode=TEST_ORG&warehouseCode=MAIN&materialCode=MAT001 | 当前可用量 |
| GET /mock/inventory/movements/{instanceId} | 本次库存变更前后值与对应单号 |
| GET /mock/materials/MAT001/price | 明确标识 mock 的模拟价格 |

`examples/inventory_out.json`、`examples/inventory_in.json` 为虚构出入库样例。direction 为 OUT（领料出库）或 IN（退料/入库）。organizationCode、warehouseCode、items 中的物料及正数数量必填；数量最多 6 位小数。同物料多行合计处理。入库不会自动创建未知物料/仓库。

测试初始数据：TEST_ORG / MAIN 下 MAT001、MAT002 各 20 可用量。初始化仅在库存行不存在时写入，不覆盖重启前的库存。查询及流水均返回 `mock: true`，库存口径为 `AVAILABLE_QUANTITY`。库存不足返回 HTTP 409 / INSUFFICIENT_STOCK，输入错误返回 400，不存在的库存或流水返回 404。

## 仍待甲方接口联调

- 真实物料价格：PurchasePriceClient 已分离；目前实现仅提供虚构单价，不能作为真实采购报价。待确认组织、币种、计价单位、含税口径和有效期等参数后接甲方价格 API。
- 真实出入库：目前库存变更仅落本地模拟数据库。正式环境由甲方金蝶 API 实际过账，本模块查单确认结果并查询可用量，不能同时本地扣库存和 ERP 扣库存。
- 飞书出入库模板控件 ID 和金蝶表单/单据类型，以已确认的映射及接口契约接入；当前出入库入口接收规范化的虚构 JSON，不宣称真实审批已联通。
- 模拟仓库不实现跨单位换算、批次/序列号、预留量、跨仓调拨、反审核冲销。若实际单据需要这些字段，按原项目范围和甲方接口补充，不扩展到预算系统搭建。

公共层修改请 A 审查后合并。提交仅含源码、虚构样例与测试，不包含账号、认证配置、运行数据库或原始业务资料。

## A 集成联调补充（2026-12-20）

C 最新模拟出入库及库存事务已合入 A 的测试分支，保留 B/D 模块和原采购真实联调。金蝶真实物料批量查询已接入公共 EnterpriseApiClient 与物料基础资料同步，金蝶实际测试账套当前查到 2 条物料，首次同步至飞书测试多维表格写入 2 条，重复同步无新增。真实库存过账和价格 API 仍待核验。
