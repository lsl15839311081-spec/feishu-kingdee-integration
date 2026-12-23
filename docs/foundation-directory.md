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

## 真实业务统一编码查询

采购、报销、支付和固定资产公共分发复用 FoundationMappings.resolveApproval。该方法按飞书 user_id/open_id 查已启用的人员映射，按明确目标组织或已核实人员所属组织限定范围。部门优先使用明确的飞书 department_id，缺失时可使用已核实目录中的人员所属部门。TEST 数据不会用于真实建单；同名人员不会自动匹配。

返回字段 kingdeeOrganizationCode、kingdeeApplicantCode、kingdeeDepartmentCode，以及缺失类型。财务的 kingdeeDraft.headerFields 可通过已核实的 JSON Pointer 绑定这些字段；采购按实例配置 foundationFields，将这些字段绑定到已核实的金蝶请求字段名。缺少绑定必需的编码时停止写入。固定资产预览返回映射状态，待实际资产写入契约确定后使用同一编码服务。资产使用部门和责任人属于单据明细，须按已核实的控件 ID 单独解析，再调用 resolveVerified。

金蝶真实查询仍使用 EnterpriseApiClient.queryKingdee；保存及回查使用 RealKingdeeDocuments.saveAndReadback，财务使用相同的一次写入及回查方法。submitAndReadback 提供已有单据的身份、提交状态判断、单次提交及回查。调用方必须先核实真实提交接口路径、字段及状态；当前未启用真实财务和资产自动提交。调用方应继续使用已有任务幂等键、日志和重试机制。

## 自定义目录自动映射测试

在基础数据管理或采购、费用报销、支付、固定资产页面点击「重新测试」，使用保存的 TEST 目录中的每名人员，按真实业务使用的同一组织与部门解析逻辑查询公共映射表中的禁用测试记录。系统显示飞书源 ID、金蝶目标编码、匹配结果和目录版本。四个业务按每名人员分别展示，默认 12 条映射测试。模拟测试仅查询数据库，不进入真实建单、审批事件或业务同步记录。导入 VERIFIED 数据后停止模拟测试。

真实人员与组织已核实而部门尚缺编码时，VERIFIED 目录允许人员 departmentCode 暂空，部门列表可为空。人员与组织映射仍可查询，部门保持待核实，真实单据字段要求部门时须补齐。
