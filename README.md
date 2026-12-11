# 飞书金蝶联通项目

当前版本采用 Java 21、Spring Boot 和内存模拟接口。模拟记录随服务退出清空。真实接口适配器已预留，企业联调前使用默认的 `mock` 配置。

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
