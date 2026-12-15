# 飞书金蝶联通项目

本项目为茹翼航空对接飞书通用版和金蝶 AI 星空。员工在飞书填写和审批业务申请。集成服务获取审批结果，将数据交给对应模块校验和转换，再调用金蝶并记录处理结果。网页管理端计划提供同步记录查询、单据核对和异常排查。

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

## 企业环境联调

甲方已提供产品版本、测试账号和字段参考。首轮验证一条真实飞书审批通知能否到达中间服务并在金蝶测试环境查回单号，同时验证一条金蝶测试物料能否经多维表格更新到飞书审批选项。各模块再依据测试结果确认字段映射、单据状态和异常规则。项目按源码交付，Linux 作为优先部署环境。
