# C 模块本地补充代码

这些适配代码复用 A 的 EnterpriseApiClient。当前未接入网页、任务或实际 API 字段配置，未调用真实测试服；需要按本说明完成配置和联调后启用。

## 两个业务文件

1. RealSupplyQueryAdapter.java：真实价格和可用库存查询适配。复用 A 的鉴权和 HTTP 调用；价格携带组织、物料、单位、币种、有效日期；库存携带组织、仓库、物料和单位。缺失数值报错，不当作零。
2. RealInventoryDocumentAdapter.java：入库/出库的建单前查重、状态判断、单据回查与超时处理。单据来源、组织、仓库、方向、物料、单位和数量全部参与重复/变更判断；出库保存前校验真实可用量。查询不完整或失败时停止保存；建单成功后仍须回查。无法确认时返回 UNKNOWN，不在同次处理内再次建单。

State.SAVED 表示已查回并匹配单据，不表示金蝶已经审核或过账。实际金蝶状态保留在 Existing.status。入库与出库由 Direction.IN / OUT 区分，应分别传入对应单据 API 的 Paths 和 Mapping。

## 如何接到现有项目

将两个 Java 文件放入 src/main/java/cn/team/integration/business/supply。配套两个测试文件放入 src/test/java/cn/team/integration/business/supply。

这些类没有自动注册 Bean、网页入口或定时任务。接入时，由业务服务注入 A 的 EnterpriseApiClient，并构建适配器。先按实际文档配置查询契约，再按已确认的出入库单据字段实现 Mapping。示意调用：

```java
var adapter = new RealInventoryDocumentAdapter(api, confirmedPaths, confirmedMapping,
    (org, warehouse, material, unit) -> queries.available(stockContract,
        new RealSupplyQueryAdapter.StockQuery(org, warehouse, material, unit)).availableQuantity());
var result = adapter.receive(command, approvalStatus);
```

以上 confirmedPaths、confirmedMapping、stockContract 是必须由实际接口文档和回包确定的配置/实现，不是已经接好的默认值。不得把测试用 /v2/TEST/... 路径用于真实环境。

Mapping.lookupRequest 构建按审批来源编号及组织精确查询的请求；readLookup 解析完整分页结果，并返回含内部 ID、单号、状态及规范化业务字段的 Existing；saveRequest 构建已核对的金蝶单据字段。它们没有虚构实际字段编码或默认为某一种金蝶出入库单。

sourceReferenceIsUnique 只有在确认 ERP 按来源编号、组织和单据类型唯一约束后才能返回 true。仅设置 Idempotency-Key 请求头不算已确认。没有该保障时适配器停止保存，需由 A 的公共层与甲方补上服务端防重能力。调用方同时需要使用 A 的持久化任务、审批锁和日志记录结果，UNKNOWN 优先回查。真实 API 返回的可用量检查是预检查，并发场景最终必须由 ERP 在过账时校验库存。

真实单据仅由 ERP 更新库存，这些类不修改本地模拟库存表。采购真实建单沿用现有 PurchaseApprovalPoll；此次不重复另建采购链路，也没有替换其金额/日期映射。正式采购日期、价格/税额写入仍需按原差距清单补齐。

## 尚未完成的实际接入

甲方价格/可用库存 API 的地址、请求包装、返回字段和多行/分页口径；真实入库/出库保存与查询接口的字段映射；飞书出入库模板控件转换；A 公共任务/日志对接；真实环境联调与页面对账仍待完成。当前代码不能宣称已完成真实出入库联通。

查询适配器当前只支持已确认的平面请求和单值响应。若实际接口使用嵌套 data、分页库存或多价选择，应按文档实现专用请求与响应解析，不可直接取列表第一条。入库与出库的来源单、批次等必填字段也须在 Mapping 中依据实际接口处理。

## 测试

```powershell
mvn "-Dtest=RealSupplyQueryAdapterTest,RealInventoryDocumentAdapterTest" test
```

测试使用 Mockito 模拟公共客户端，不访问飞书、金蝶，不读取凭证。真实验收需要另外开展。
