# P0 业务管理与人工记录

本次补齐身份与范围、告警来源、基础规则、默认 Owner 路由、手动升级、Incident 独立备注和工单实际处置历史。数据库通过新增 V26–V31 迁移升级，不修改已存在的迁移。

- 管理员在工作台“业务管理”中维护用户、来源、规则和 Owner 路由。用户密码使用 BCrypt 保存，接口不返回密码或哈希。初次启动仅在账号不存在时从环境配置创建 admin/operator，后续重启保留管理修改；修改 bootstrap 环境密码不会覆盖已有账号密码。
- 每个用户维护服务集合和环境集合，范围为两个集合的组合；管理员可读取普通 Incident，工单、恢复及托管复盘仍要求显式范围。停用账号和修改范围在后续请求及后台操作重新检查。角色为 ADMIN / ONCALL / VIEWER，支持按账号覆盖操作权限；组织树仍未包含。
- 来源支持 GENERIC / SKYWALKING，按来源配置选择协议。停用来源拒绝新接入；已有事件的来源不能变更协议。Webhook 继续使用现有全局 HMAC 密钥，本次未引入每来源独立密钥。
- 规则按 priority 升序、相同优先级按 id 排序；条件全部满足才匹配。支持 EQ、IN（逗号分隔枚举）、EXISTS、GT/GTE/LT/LTE。可选数值 value 和 labels.<key> 用于阈值与标签条件。匹配后替换严重级别，stopOnMatch=true 停止，否则继续后续规则。事件保存输入与匹配规则版本快照；重投校验原始正文指纹，不重新应用新配置。
- Owner 路由按服务/环境唯一匹配，验证账号有效性与目标范围，保存负责人及团队快照，并写入 Timeline。Owner 不代表已确认或已开始处置；ACK 仍由用户完成。失效负责人不自动分配，会记录路由不可用。
- 手动升级只允许提升严重级别，必须填写原因并提交 expectedVersion；状态已恢复或关闭时拒绝升级。记录前后级别与登录用户，severitySource=MANUAL，并创建独立通知任务，和首次通知分别去重。后续告警提高级别时来源变回 ALERT。通知仍通过现有配置渠道投递，不包含个人通讯录路由。
- Incident 备注独立保存、分页读取，只能追加。更正时指定 correctionOf 和 reason，旧正文保留。POST 要求 Idempotency-Key，同用户同 Incident 同键相同正文返回原记录，不同正文返回冲突。
- 每次提交实际处置都保存完整版本，包括实际操作、结果、证据、执行时间、提交人及原因。工单当前正文用于展示最新版，历史接口可读取每次完整正文。迁移为已有实际处置生成 baseline，无法恢复此前已经覆盖丢失的版本；baseline 作者标记 migration，不推测原作者。

## 接口

所有接口位于 `/api/v1`，使用现有 Basic 认证；写入需 `X-OnCall-Client: web`。

| 路径 | 方法 | 约定 |
|---|---|---|
| /auth/me | GET | 当前用户名、角色、服务和环境范围 |
| /admin/users | GET | 管理员读取用户列表 |
| /admin/users/{username} | PUT | 新建 expectedVersion=-1；更新当前 version；密码留空保留原密码 |
| /admin/sources | GET | 来源列表 |
| /admin/sources/{code} | PUT | 新建 expectedVersion=-1；更新当前 version；通过 enabled 停用 |
| /admin/rules | GET | 规则列表 |
| /admin/rules/{id} | PUT | 新建 expectedVersion=-1；更新当前 version；通过 enabled 停用 |
| /admin/routes | GET | 默认 Owner 路由列表 |
| /admin/routes/{id} | PUT | 新建 expectedVersion=0，返回 version=1；更新提交当前 version |
| /incidents/{id}/owner | GET | ownerId、ownerTeam、severitySource |
| /incidents/{id}/escalations | POST | severity、reason、expectedVersion；旧版本重放返回409，不重复通知 |
| /incidents/{id}/notes | GET / POST | 分页或追加备注；POST 必须有 Idempotency-Key |
| /work-orders/{id}/dispositions | GET | 实际处置完整版本分页，按工单权限读取 |

列表分页使用 page/size，返回 items/total/page/size；管理配置列表与路由列表直接返回数组。更改用户/来源/规则保留 management_audit；路由保留 owner_route_history。

## 验证边界

开发验证使用 H2 MySQL 模式和浏览器模拟 API，验证记录见 `verification/p0-business-management-development.json`。这不代表生产 MySQL 迁移、外部企业微信实际送达或真实告警源已经验收。

验证结果（2026-11-16）：后端全量 503 项，495 通过、8 项环境条件跳过，零失败；JaCoCo 行覆盖率 89.79%，80%门禁通过。前端构建/lint通过，106项单元测试和39项浏览器模拟API测试通过。


## 2026-11-16 账号权限与管理补全

- `POST /auth/login` 接收 username/password，返回 accessToken/tokenType/expiresAt；令牌有效期 30 分钟，仅保存在浏览器内存，数据库只保存 SHA256 摘要。
- `POST /auth/logout` 撤销当前令牌；管理员可通过 `POST /auth/users/{name}/revoke` 撤销该账号全部会话。修改密码、角色、操作权限或服务/环境范围会提高用户版本，使旧令牌失效。
- 连续失败 5 次锁定 15 分钟；令牌和 Basic 均检查锁定状态。管理员通过 `POST /auth/users/{name}/unlock`，提交 expectedVersion 解锁并撤销旧会话。用户列表返回 lockedUntil/failedLoginCount；认证事件写入 auth_audit，不记录密码或令牌。
- 角色 ADMIN 为全部操作；ONCALL 默认可处置、备注、诊断、工具/知识维护、申请及执行工单；VIEWER 默认只读。`permissions=null` 使用角色默认，`permissions=[]` 显式撤销全部写操作；非空数组覆盖角色默认。管理员固定全部操作权限。`permissionOverrides` 返回原配置，`permissions` 返回当前有效权限。
- `GET /admin/permissions` 返回权限目录：incident:write、note:write、diagnosis:run、tool:run、knowledge:write、ticket:request、ticket:approve、ticket:execute、ticket:assign。HTTP 写入口统一检查权限；工单及诊断后台执行重新检查当前权限。授权不能替代原有服务/环境范围、审批人与申请人分离及恢复验证守卫。
- Owner 必须具有当前 incident:write 权限；只读、停用、锁定或失去目标服务/环境范围的用户不参与路由，保留旧事件快照。
- `POST /admin/rules/preview` 接收 `{source, alert}`，alert 为标准 GenericAlert；使用当前已保存且启用的规则返回 severity/snapshotJson，不写入告警或事件。预览与配置审计目前以 API 提供。
- `GET /admin/audits?kind=USER|SOURCE|RULE&id=...&page=1&size=20` 分页查询配置历史，只有管理员可读取；快照保留权限与配置版本，不包含密码哈希。
- 新增 V32 操作权限列及 V34 认证会话/审计迁移，既有迁移不改写。Webhook 仍使用全局 HMAC；每来源独立密钥/轮换、组织树和排班系统不在本轮实现范围。

新增回归覆盖规则预览不落事件、审计访问控制、只读写入拒绝、显式授权与撤销、Owner 失效、备注更正/分页/幂等隔离，以及登录/退出/过期/撤销/锁定。最终验证结果见本轮补全报告。

最终补全验证：后端 verify 通过，516 项中 508 通过、8 跳过、无失败，行覆盖率 90.04%；前端 109 单测、构建、类型与 lint 通过，完整浏览器43项及追加解锁后的管理11项通过。详见 [补全验证记录](verification/business-management-completion.json)。组织团队和每源独立密钥等剩余边界仍保留。
