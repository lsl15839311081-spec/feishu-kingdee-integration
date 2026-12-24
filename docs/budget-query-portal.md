# 预算查询门户（按部门范围）— 第一阶段

## 目标与当前实现

“飞书工作台 → 预算查询”统一入口。普通用户按基础目录映射到自己的部门，
只能看到部门编码相同的预算；预算管理员按显式白名单查看全部预算。

- 页面：`/budget-query.html`
- 接口前缀：`/api/delivery/d/budget-portal`
  - `GET /home?viewerId=...`：当前身份、可用演示身份、本人范围预算余额
  - `POST /query`：带身份的范围查询
  - `POST /check`：带身份的范围校验
- 数据源仍是 `BudgetBalanceCatalog` / `BudgetService`（当前为 Mock 预算）。
- 页面顶部明确标注“Mock 模拟数据”和“演示身份”；演示身份不是飞书登录。
- 已实现飞书网页应用免登代码路径（默认关闭，见下文配置）。

## 范围和角色

- `DEPARTMENT_USER`：预算行 `departmentCode` 必须等于基础目录中该用户的部门 `code`。
  即使请求里不传部门，后端也会强制补上自己的部门；传其他部门返回 403。
- `BUDGET_ADMIN`：来自 `integration.budget.portal.admin-viewer-ids` 显式白名单，可查全量及项目预算。
- 未知用户、未配置部门、部门没有匹配预算时返回明确空态（不会回退到全量）。
- “部门负责人看下级”“项目负责人看自己项目”因当前无组织层级/项目归属数据而未启用。
- 组织维度目前未参与范围过滤：基础目录的组织编码与 Mock 预算组织编码尚无可靠对应关系，不能拿它做假约束。

## 配置

`application.properties` 当前是测试阶段配置：

```properties
integration.budget.portal.demo=true
integration.budget.portal.admin-viewer-ids=58922bdd
```

- `demo=true` 时页面显示基础目录中的身份供切换，并允许请求传 `viewerId`；
  这**不是生产认证**，不能直接把这个页面暴露给最终用户后当成权限控制。
- 管理员白名单是逗号分隔的基础目录人员 `feishuId`；目前暂把唯一已配置的测试用户设为管理员。
- 上线前要接入飞书网页应用免登（用飞书身份标识解析用户），然后把 `demo` 关闭。
- 现有 `/api/delivery/d/budget/balances|query|check` 仍是管理页使用的全量接口，没有登录保护；
  对外提供预算查询前必须隔离/保护这些管理接口，不能只靠新页面隐藏按钮。

## 飞书网页应用免登配置

以下配置默认关闭，未开启前页面走演示身份：

```properties
integration.budget.portal.demo=false
integration.budget.portal.feishu-login.enabled=true
integration.budget.portal.feishu-login.app-id=cli_xxx
integration.budget.portal.feishu-login.app-secret-file=/path/to/feishu-app-secret
integration.budget.portal.feishu-login.redirect-uri=https://你的域名/api/delivery/d/budget-portal/oauth/callback
```

- `app-secret-file` 是纯文本应用密钥文件，建议权限只允许服务账号读取。
- 飞书开发者后台的网页应用需要配置同一个重定向地址；默认授权地址使用
  `accounts.feishu.cn`，API 使用 `open.feishu.cn`，可用
  `integration.budget.portal.feishu-login.authorize-base` / `api-base` 覆盖。
- 可选 `integration.budget.portal.feishu-login.scope`。
- 开启后：访问 `/budget-query.html` → 未登录时跳 `/api/delivery/d/budget-portal/oauth/login`
  → 飞书授权回调 → 用 `code` 换 `user_access_token` → `/authen/v1/user_info` 取
  `user_id/open_id` → 与基础目录人员的 `feishuId` 匹配 → 写入服务端会话。
- 登录开启时 `home/query/check` 只用会话中的 identity，**忽略**前端传的 `viewerId`；
  访客/伪造请求拿不到任何预算。回调没有匹配到基础目录人员时显示“未匹配到人员”，不授予全量。
- 会话超时或登录失败会重新跳授权；`loginError=UNMAPPED|STATE|NO_CODE|FAILED` 会显示提示。

## 当前部门数据不全时的行为

线上基础目录目前只有 1 个测试部门和 1 个人员，部门 `code=2026001`；
Mock 预算的部门维度是 `DEPT001`，还没有确认的编码对应关系。

因此普通测试用户打开页面会看到：

> 已识别您的部门「测试部门」，但暂无可查看的预算余额；可能尚未配置该部门的预算编码或预算数据。

这是有意的安全降级：**宁可不显示，也不把他人预算当成本部门预算。**
等补齐部门资料和真实预算接口后，按基础目录部门 `code` 与预算部门编码对齐即可。

## 飞书工作台接入

1. 先把本页面部署到飞书工作台可访问的 HTTPS 地址（当前本地地址仅用于验证）。
2. 在飞书开放平台创建/配置企业自建应用的“网页应用”，主页地址指向 `/budget-query.html`，
   重定向地址指向 `/api/delivery/d/budget-portal/oauth/callback`。
3. 按上节配置飞书免登，关闭 `integration.budget.portal.demo`。
4. 配置管理员白名单。

免登代码路径已实现并有本地假飞书 HTTP 测试；**尚未在真实飞书应用上验证**，
因为还需管理员配置网页应用与回调地址。真实接口与部门编码补齐前，这个入口仍只能作为内部演示。
