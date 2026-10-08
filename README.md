# flyfish_prd

前后端分离系统。后端 Spring Boot + Maven + H2（文件模式）；前端 Vue 3 + Vite。

> **当前状态：表结构已就绪（22 张表），后端开始写业务代码**——身份链路（注册 / 登录 / 当前用户）已跑通；
> 其余模块逐张推进中。
> 已落地的是「表结构设计 → H2 建表脚本 → 后端启动建库」这条可验证的链路。

**从哪读起**：业务规则与待确认问题 → [`docs/业务规则契约.md`](docs/业务规则契约.md)；
表结构 → [`docs/表设计总览.md`](docs/表设计总览.md)；还没做的事 → [`docs/待办事项.md`](docs/待办事项.md)。

---

## 目录结构

```
flyfish_prd/
├── backend/                         Spring Boot 后端（Maven）
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/flyfish/prd/
│       │   ├── FlyfishPrdApplication.java
│       │   ├── common/                        统一响应 / 错误码 / 业务异常 / 全局异常出口
│       │   ├── security/                      JWT 签发校验 / 角色常量 / 当前用户 / 安全配置
│       │   ├── user/                          用户实体·仓储·服务·接口
│       │   ├── config/WebCorsConfig.java      前后端分离的 CORS 白名单
│       │   └── web/HealthController.java      GET /api/health
│       ├── main/resources/
│       │   ├── application.yml
│       │   └── schema.sql           ← 生成物，勿手工编辑
│       └── test/java/com/flyfish/prd/
│           ├── SchemaInitTest.java  设计→建库链路的可执行一致性检查
│           └── AuthFlowTest.java    身份链路的端到端检查（真实 HTTP）
├── tools/schema/                    ctdutil 接入点
│   ├── designs/*.json               表结构设计源（唯一真源）
│   ├── relations.json               ER 图的关系与基数声明（只生成文档，不产 DDL）
│   ├── manual/constraints.sql       逃生口：ctdutil 表达不了的约束（当前为空）
│   ├── seeds/dict.json              字典初始码值
│   ├── generate.mjs                 生成器（含 --check 漂移检查）
│   ├── ctdutil.lock.json            版本锚定
│   └── README.md                    ★ 改表结构看这里
├── docs/
│   ├── 业务规则契约.md               ★ 这个系统有谁、做什么、什么规则（待确认问题在这里）
│   ├── 表设计总览.md                 ★ 有哪些表、什么关系、为什么这么设计
│   ├── 接口契约.md                   ★ 提供哪些接口、怎么调、错了长什么样
│   ├── 待办事项.md                   ★ 还没做的事的唯一清单
│   └── 环境约束清单.md               本机环境实测报告
├── .sandbox/settings.xml            本机沙箱构建用（其他机器不需要）
└── .gitignore
```

## 技术栈（均为本机实测版本）

| 层 | 选型 | 版本 |
|---|---|---|
| JDK | Oracle OpenJDK | 26.0.2.1（Spring Boot 4.1.1 官方支持 17–26） |
| 构建 | Maven | 3.9.16 |
| 后端 | Spring Boot / Hibernate | 4.1.1 / 7.4.5 |
| 数据库 | H2 文件模式 | 2.4.240 |
| 建表脚本生成 | ctdutil | 2.2.0（H2 分支） |
| 前端（待建） | Vue 3 + TS + Vite + Element Plus | 见 `docs/环境约束清单.md` |

## 快速开始（后端）

```bash
cd backend
mvn spring-boot:run
```

- 服务：http://127.0.0.1:8080
- 健康检查：http://127.0.0.1:8080/api/health
- H2 控制台：http://127.0.0.1:8080/h2-console（JDBC URL `jdbc:h2:file:./data/flyfish`，用户 `sa`，空密码）

跑测试：

```bash
cd backend
mvn test
```

> 本机沙箱内构建需带 `-s`：`mvn -s ../.sandbox/settings.xml test`
> （原因见 `docs/环境约束清单.md` 第 4 节；你自己的机器上直接用 `mvn test` 即可）

## 改表结构

**不要直接改 `schema.sql`**（它是生成物）。走设计源：

```bash
# 1) 改 tools/schema/designs/*.json
# 2) 重新生成
node tools/schema/generate.mjs
# 3) 补/改 backend/src/test/.../SchemaInitTest.java 的结构断言
# 4) 验证
cd backend && mvn test
```

详见 [`tools/schema/README.md`](tools/schema/README.md)。

⚠️ 改字段后，**已有的 H2 文件库不会自动变更**（幂等脚本对已存在的表会跳过）。开发期请删掉 `backend/data/` 下的库文件重建。

## 已验证 / 未验证

**已实测通过：**

- `mvn clean test` → 90/90，退出码 0（69 条表结构检查 + 21 条身份链路端到端）
- 22 张表 / **263 个字段**（字典 / 用户 / 剧本 / 章节 / 角色卡 / 种族 / 职业 / 职业等级经验 / 物品 /
  天赋 / 技能 / 角色持有物品 / 角色天赋 / 角色技能 / 战役角色卡 / 书架 / 书架剧本 / 战役 / 战役成员 /
  场次 / 出勤 / 剧本分享）
  由 `designs/*.json` 经 ctdutil 2.2.0 生成，在 H2 2.4.240 上落地：列类型/长度/精度全对，中文注释逐字一致
  （其中角色卡 `T_CHARACTER` **31 列**）
- **ctdutil 升级 2.1.0 → 2.2.0 已复核**：版本锚定触发 → 自测 520/520 → 对已有 6 张表的输出**逐字节未变**
  （只多出战役表段落）→ `unique: true` 在 H2 2.4.240 上实测生效 → 才更新锚定
- 字典种子 63 条按「不存在才插入」落库；并已反向验证——改成覆盖式写入时该测试立刻变红
- 战役「进度」按口径**只从最新场次推导**：战役表里已无 `current_chapter_id`（有守卫断言其不存在，
  实测把它加回去测试立刻变红）；查进度走「场次号最大的那一场」
- 战役名单可用：成员表 join 用户表能读出玩家昵称
- 唯一约束写进设计源后**新路径也验过**：把 `"unique": true` 改成 false → 生成的变普通索引 → 重复加入测试立刻变红
- **唯一约束真的拦得住**，且每条都做过反向验证（抽掉约束 → 对应测试变红）：
  - 字典 `(类型, 代码)`、用户 `登录账号`、章节 `(剧本, 章节序号)`、书架 `(书架, 剧本)`
  - 角色持有物品 `(角色, 装备槽)`、角色天赋 `(角色, 天赋)`、角色技能 `(角色, 技能)`
- **同时防「约束加过头」**，五条反向守卫都验证过：不同剧本同章节序号、不同书架同剧本、
  同一店家多个书架、同一手机号多账号、同一份天赋/技能被不同角色分别拥有 —— 偷加约束它们会变红
- 章节内容长度受控：正好 20000 字能存，20001 字被库拦下（**不会静默截断**）
- 脚本幂等：连续执行两次不报错；并已反向验证——拆掉 `if not exists` 后测试确实变红
- **角色卡 `T_CHARACTER` 是「卡主名下的全局资产」（明确口径：可跨战役复用）**，三条守卫都反向验证过：
  把 `campaign_id` 列加回设计源 / 给 `user_id` 加唯一约束 / 把 `backpack_item_id` 或 `exp_to_next`
  加回卡上，对应测试**立刻变红**（详见 `docs/表设计总览.md` 跨表决策第 11、12、15 条）
- **六个装备位置走关联表 + 字典槽位**（不是卡上的六列），且「背包里可以散放任意多件」这条设计所依赖的
  H2 语义**已实测**：唯一索引里多行 NULL 互不相等（`manyLooseItemsCanSitInBackpack`）
- **生命值 / 精神值各有「当前 + 上限」两个字段**（业务规则契约 Q-07 口径）：把 `max_health_point`
  故意改成字符型，`characterColumnTypesMatchDesign` 立刻变红（退出码 1）
- **「战役 × 角色卡」关联表 `T_CAMPAIGN_CHARACTER` 已落地**：玩家的卡与 NPC 共用一张表。
  两条被否掉的设计都有守卫——关联表上不该有卡主快照、`T_CAMPAIGN_MEMBER` 上不该有 `active_character_id`；
  实测各加一条回去，测试立刻变红（**两条断言分别独立验过**：一次注入只红到第一条就停了，单独再跑才验到第二条）
- **职业等级经验曲线表 `T_PROFESSION_LEVEL_EXP` 已落地**：唯一约束 `(职业, 职业等级)` 拦得住重复；
  反向验证：抽掉该约束 → 重复插入测试变红。**反过来的守卫**也验过——不同职业各有「1 级」曲线不会被拦
- **背包容量按体积算，所以物品也必须有体积**：`T_ITEM` 加了 `volume` / `capacity` 两列；
  反向验证：把 `volume` 故意改成字符型 → `itemVolumeAndCapacityAreIntegers` 立刻变红（退出码 1）
- **身份链路已跑通并做了反向验证**（Spring Security 7 + 无状态 JWT，真实 HTTP 打到随机端口）：
  12 条端到端用例，其中三条是"必须被拒"（密码错、账号不存在、无令牌）；
  反向验证两组——把 `Roles.SHOP_OR_ADMIN` 退回 `hasRole('SHOP')` → **管理员放行那条红**；
  去掉 resource-server 的 401 出口 → **无效令牌那条红**（而缺失令牌那条仍过，说明两处出口各管一段，只改一处会漏一半）
- 密码 BCrypt 落库（测试断言 `password_hash` 以 `$2` 开头且不等于明文）；
  **账号不存在与密码错误返回逐个字段相同**的响应，防账号枚举
- **密码强度策略已落地**（Q-49：9~13 位、字母+数字、无特殊字符）：
  7 条子规则各有独立用例（只测一个"非法密码"的话，删掉任一条检查都可能还是绿的）；
  反向验证**两条子规则各验一次**——去掉「字母+数字」判定 → 报「只有字母，没有数字」；
  去掉「特殊字符」判定 → 报「含特殊字符」；还原后复绿
- **预设管理员与店家账号已落地**（Q-48）：启动引导「不存在才创建，绝不覆盖」；
  管理员建店家账号。
  反向验证两组——去掉存在性判断 → 引导第二次运行直接抛「登录账号已被占用」；
  把接口权限从 `hasRole('ADMIN')` 放宽成「店家也能建」→ 「只有管理员能建店家账号」那条红
- **「手机号登录」口径已撤回**（Q-50：它与「一个手机号可绑多个账号」不可能同时成立）。
  手机号仍是可重复的联系方式——**盯着"不许给 phone 加唯一约束"的反向守卫一行代码都没改**，
  并补了一条端到端用例证明撤回没被扩大成"顺手把 phone 也改了"
- `generate.mjs --check` 漂移检查（并已反向验证：注入漂移 → 退出码 1）
- 沙箱约束（工作区外写入被拒；`-Dmaven.repo.local` 实测**未能**覆盖 settings.xml 的 `<localRepository>`，必须用 `-s`）见环境清单第 4 节

**尚未验证 / 未做：**见 [`docs/待办事项.md`](docs/待办事项.md)——**还没做的事只有那一份清单**
（A 等拍板 / B 等规则文档 / C 写代码时落地 / D 工程交付 / E 本机环境）。本文不再各记一份，
免得几处清单慢慢对不上、而读者不知道信哪一份。

属于**设计约束**（不是待办，留在这里）：

- 11 条唯一约束写在各设计源里（`"unique": true`）；`manual/constraints.sql` 保留为空逃生口。
  迁移时顺手清掉了 `T_DICT_ITEM` 上一处**同列重复索引**的既有冗余
- **不使用外键**（项目口径，见 `tools/schema/README.md` 约定 7）。表之间的关系全部由应用层保证

## 遗留的临时目录（均已 gitignore，可随时删除）

`.env-probe/`（环境实测最小闭环）、`.ctdutil-probe/`（ctdutil 早期探针产物）、`.m2repo/`（沙箱用 Maven 本地仓库）、`.sandbox/`。
