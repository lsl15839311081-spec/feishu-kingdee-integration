# 供应链后端提交说明

提交目标为团队仓库 dev/supply 分支。本包按仓库相对路径组织，把 src、examples 和本说明放到仓库根目录。包内为本轮新增或修改的文件，需要结合原团队仓库构建。

基准提交为 `6f1ff9caddea394e8d9087d3f61e29dcfe33825e`。如果远端公共文件已有新改动，请合并差异后再提交。

## 分工

甲方负责提供 API 接口及预算系统搭建。供应链模块负责飞书采购数据解析、业务字段转换、调用甲方供应链接口及联调。预算侧涉及的查询、校验、扣减和接口参数以甲方提供的业务规则与接口为准，目前此包未实现预算系统。

## 当前已完成

- 飞书采购审批完整实例 JSON 转换，支持 form 数组和 JSON 字符串。
- 按控件 ID 解析采购表头与费用明细，保留物料编码、数量、名称、规格、费用项目。
- 期望交付时间转换成交货日期。
- 模拟价格客户端提供单价，自动计算明细和整单金额。
- 接入公共审批分发和模拟金蝶建单，复用防重、审批变更识别和持久化。
- 原始表单预估价格和提交金额单独保留，供联调核对。

## 文件清单

- `src/main/java/cn/team/integration/business/supply/SupplyService.java`
- `src/main/java/cn/team/integration/business/supply/PurchasePriceClient.java`
- `src/main/java/cn/team/integration/business/supply/MockPurchasePriceClient.java`
- `src/main/java/cn/team/integration/business/supply/FeishuProcurementAdapter.java`
- `src/main/java/cn/team/integration/ApprovalSync.java`
- `src/main/java/cn/team/integration/MockApi.java`
- `examples/approvals.json`
- `examples/feishu_procurement.json`
- `examples/verify_sync.py`
- `examples/verify_feishu_procurement.py`

`ApprovalSync.java` 和 `MockApi.java` 属于公共层改动，需要 A 在合并时审查。供应链业务代码位于 business/supply。本包提供后端提交代码，团队演示网页不在本次提交清单中。

## 构建和验证

仓库需要 Java 21、Maven，命令在仓库根目录执行。

```powershell
mvn package
python examples/verify_sync.py
python examples/verify_feishu_procurement.py
```

验证脚本使用临时数据库。`examples/feishu_procurement.json` 为脱敏虚构样例，可用于提交和团队联调。

新增本地模拟接口：

- POST /mock/feishu/procurement/preview 预览转换结果。
- POST /mock/feishu/procurement/sync 转换后进入公共采购流程。

当前仍为 mock 模式。甲方接口就绪后，需按文档实现真实建单、查询及价格客户端。团队版出入库和物料库存查询尚待接入。当前数据里的具体金蝶字段编码仍需按甲方接口确认。

本包从共享资料提取字段结构，未包含共享脚本、认证配置、账号密码、运行数据库或原始业务记录。

## 建议提交信息

feat(supply): parse Feishu procurement forms and integrate mock approval flow

提交到 dev/supply 后，通过 Pull Request 交由 A 合并至 main。
