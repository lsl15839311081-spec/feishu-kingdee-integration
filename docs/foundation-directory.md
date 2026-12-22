# 基础数据管理及整体更换

预置 1 个自定义组织、2 个部门、3 名虚构测试员工。姓名、工号、部门及飞书和金蝶编码均为自定义测试资料。物料映射后续处理。

## 在管理平台修改

进入「基础数据管理」，可以编辑名称、工号、部门关系和两端编码，新增或删除部门和人员。保存时整套目录在同一数据库事务中替换并登记审计记录。其他已有的公共映射记录不会被覆盖。如果另一个管理员在编辑期间更新过目录，系统要求重新读取最新版本。

## 整体替换文件

导出当前 JSON 文件，或参考 [完整示例](../examples/foundation-directory.example.json)，以 UTF-8 编码保存。上传后先检查表格预览，再点击保存并整体替换。

| 字段 | 内容 |
| --- | --- |
| mode | TEST 为自定义测试，VERIFIED 为已人工核实的两端真实编码 |
| organization.name | 组织名称 |
| organization.feishuId | 飞书组织 ID（租户对应标识） |
| organization.kingdeeCode | 金蝶业务组织编码 |
| departments[].name / code | 部门名称、唯一内部部门编号 |
| departments[].feishuId / kingdeeCode | 飞书部门 ID、金蝶部门编码 |
| people[].name / employeeNo | 员工姓名、唯一工号 |
| people[].departmentCode | 对应 departments[].code |
| people[].feishuId / kingdeeCode | 飞书用户 ID、金蝶员工编码 |

每个组织/部门/人员映射类别内部，两端 ID/编码分别唯一；人员必须引用文件内存在的部门。已核实数据禁止使用 MOCK- 编码。实际替换时应统一使用应用接口读取的飞书用户 ID 类型。保存不会向飞书或金蝶创建、修改组织或员工，只有项目公共映射表更新。

## 公共调用

- 表 foundation_directory 保存当前目录与版本，organization_mapping 保存三类共享映射；TEST 记录 enabled=false。
- Java 业务模块使用 FoundationMappings.resolveVerified(Type, feishuId, organizationCode) 查询启用的真实映射，返回 Optional<String>。模拟流程可显式调用 resolveTest。
- HTTP 查询 GET /api/delivery/foundation/resolve?type=PERSON&feishuId=MOCK-FS-USER-001&organizationCode=MOCK-KD-ORG-001&test=true。默认 test=false，仅查询已启用映射。当前真实采购、财务和资产建单仍使用各自已验证的契约，接入公共查询时需传入实际组织和飞书 ID。
- GET /api/delivery/foundation 获取目录和 revision；PUT 同一地址提交 {"revision":当前版本,"data":完整目录} 实现整体替换。
