# 飞书金蝶联通项目

当前版本采用 Java 21 和 Spring Boot。Mock 默认写入工作目录的 data/mock 文件数据库，重启时请使用相同工作目录。真实接口适配器已预留，企业联调前使用默认的 `mock` 配置。

## 团队开发入口

|人员|负责范围|代码入口|开发分支|
|---|---|---|---|
|A|应用启动、接口契约、公共 DTO、两端 Mock、真实接口预留|[公共集成层](src/main/java/cn/team/integration)|main（集成）|
|B|费用报销、支付申请、发票查重|[FinanceService](src/main/java/cn/team/integration/business/finance/FinanceService.java)|dev/finance|
|C|采购、物料及出入库|[SupplyService](src/main/java/cn/team/integration/business/supply/SupplyService.java)|dev/supply|
|D|固定资产申请、预算查询与校验|[AssetsService](src/main/java/cn/team/integration/business/assets/AssetsService.java)|dev/assets-budget|

三个业务入口均已接入 `FeishuClient`。调用 `loadApproval(instanceId)` 可读取所属模块的审批。使用 [模拟数据](examples/approvals.json) 中的业务字段编写校验和映射。需要建单时注入 `KingdeeClient`，由业务模块决定何时调用 `save`。缺少公共接口时在 Pull Request 中说明所需字段和返回样例，由 A 统一调整。

## 在 GitHub 上协作

1. 接受仓库协作者邀请，打开 Code，在分支下拉框选择自己对应的开发分支。
2. 进入自己的代码目录，点击铅笔编辑，或用 Add file 新建 Java 文件，提交到当前开发分支。
3. 从 Pull requests → New pull request 发起合并，base 选 `main`，compare 选自己的分支。写明业务场景、修改内容和测试结果。
4. A 审查并合并。下一轮开发前，将最新 `main` 合并到自己的开发分支。

## 本地运行

在安装 JDK 21 和 Maven 的环境，从仓库根目录运行：

```powershell
mvn package
java -jar target/integration-0.1.0.jar
```

再打开一个 PowerShell 窗口，运行对应样例：

```powershell
.\examples\demo.ps1 EXPENSE
.\examples\demo.ps1 PROCUREMENT
.\examples\demo.ps1 ASSET
```

脚本依次调用四个公共模拟接口，返回 `SAVED` 和模拟单号。业务入口由各负责人继续扩展。请求格式、其他三组样例及错误码见 [BCD 联调交接说明](BCD联调交接说明.docx)。


## 单次事件联调（人员 A）

启动服务后，在仓库根目录的 PowerShell 运行：

```powershell
$sample = (Get-Content -Raw -Encoding utf8 examples/approvals.json | ConvertFrom-Json).EXPENSE
$body = [Text.Encoding]::UTF8.GetBytes(($sample | ConvertTo-Json -Depth 10))
Invoke-RestMethod http://127.0.0.1:8080/mock/sync/events -Method Post -ContentType application/json -Body $body
Invoke-RestMethod "http://127.0.0.1:8080/mock/sync/$($sample.instanceId)"
```

单次 POST 自动登记、按类型路由并记录结果。费用报销使用样例字段创建模拟单据，正式费用校验和金蝶字段映射由 B 补充。其他业务接入相应服务后返回 AWAITING_MODULE，待负责人完成业务规则。原 /mock/events 和 /mock/documents 仍可单独调试，手动建单与自动联调是两个独立入口。Word 文档描述的是早期单接口演示，当前版本的运行方式与持久化以本页为准。

|syncStatus|含义|
|---|---|
|SAVED|已创建或按审批编号确认已有单据|
|SKIPPED|拒绝或撤销，未创建单据|
|REVIEW_REQUIRED|已有单据后收到拒绝、撤销或变更字段，需要人工核实|
|UNKNOWN|模拟建单成功但响应丢失，重新提交同一审批将先查单|
|AWAITING_MODULE|已路由，等待业务模块补充规则|

在新审批的 POST URL 末尾加上 `?simulateLostResponse=true` 可模拟响应丢失。使用普通 POST 重放同一请求，即可查回单号。重复投递使用相同 instanceId，不同审批使用不同编号。

## 使用 MySQL 测试库

准备一个独立的 MySQL 8 测试数据库及具有该库建表、查询和写入权限的账号。设置 MYSQL_URL、MYSQL_USER、MYSQL_PASSWORD 环境变量，再运行：

```powershell
java -jar target/integration-0.1.0.jar --spring.profiles.active=mysql
```

MYSQL_URL 示例为 `jdbc:mysql://localhost:3306/integration_mock`。表结构在 src/main/resources/schema.sql。配置文件只读取环境变量。使用 MySQL 也仍然调用模拟飞书和金蝶。

构建后运行 `python examples/verify_sync.py` 可验证六类分发、并发重复事件、拒绝、撤销、丢失响应及重启查询。默认使用临时文件库。GitHub Actions 使用独立 MySQL 服务运行相同验收脚本。
