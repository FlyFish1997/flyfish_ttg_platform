# 表结构设计与生成

flyfish_ttg_platform 的 H2 表结构以 `designs/*.json` 为设计源，由独立工具 `ctdutil` 生成 `schema.sql`；字典种子、人工约束与文档自动段同步生成。

## 文件

| 路径 | 作用 |
|---|---|
| `designs/*.json` | 89 张表的字段、中文注释、类型、长度、主键与索引 |
| `seeds/dict.json` | 231 条字典种子；分组的 `_typeName` 用于生成前端类型中文名 |
| `relations.json` | 仅用于渲染 ER 图的关系声明，不生成外键或 DDL |
| `manual/constraints.sql` | `ctdutil` 无法表达的少量人工约束，并入 `schema.sql` |
| `ctdutil.lock.json` | 锚定 `ctdutil 2.2.0`；可用 `CTDUTIL_HOME` 指向本机安装目录 |
| `generate.mjs` | 生成 `schema.sql`、表设计总览自动段与前端字典类型中文名 |
| `migration-draft.mjs` | 对比新旧 `schema.sql`，生成追加迁移草稿 |

## 常用命令

```powershell
# 仓库根目录；修改设计源后重新生成
node tools/schema/generate.mjs

# 只检查漂移，不写文件；CI / 提交前执行
node tools/schema/generate.mjs --check

# 对比 git HEAD:schema.sql 生成迁移草稿（另可用 --from 指定旧文件）
node tools/schema/migration-draft.mjs <name>

# 生成存量库一次性补列脚本
node tools/schema/migration-draft.mjs --catchup <输出路径>
```

生成结果：

- `backend/src/main/resources/schema.sql` 是目标结构基准，不手改。
- `docs/表设计总览.md` 的 `BEGIN AUTO` / `END AUTO` 之间为自动段，自动段外人工维护。
- `frontend/src/constants/dictTypes.generated.ts` 是字典类型中文名常量，不手改。

运行时由 `SchemaMigrator` 执行 `backend/src/main/resources/db/migration/V*__*.sql`，不直接执行 `schema.sql`。详细机制见 [数据库迁移](../../docs/数据库迁移.md)。

## 设计约定

| 约定 | 说明 |
|---|---|
| 主键 `varchar(32)` | 由程序生成；`ctdutil` 不生成自增列 |
| 中文注释必填 | 每个字段写 `desc` |
| 审计与备用字段 | 表带 `created_at`、`updated_at` 与备用列；启用备用列时同步改名与说明 |
| 软删除 | 用状态字段表示，不物理删除历史数据 |
| 字典软关联 | 枚举存 `T_DICT_ITEM`；新增码值同时维护种子与新迁移脚本 |
| 不使用外键 | 关系与一致性由应用层校验 |
| 唯一约束写设计源 | `indexes` 中 `"unique": true`；同列不并存普通索引与唯一索引 |

## 新增或修改表

1. 修改 `designs/*.json`；需要的新字典码值写入 `seeds/dict.json`。
2. 运行 `node tools/schema/generate.mjs`，核对 `schema.sql`、自动段与前端常量。
3. 运行 `migration-draft.mjs <name>`，人工审核并补齐删改列、约束、回填与幂等字典种子。
4. 写入新的 `backend/src/main/resources/db/migration/V{n}__<name>.sql`；已执行脚本不得修改。
5. 更新领域代码、DTO 与 `SchemaInitTest` 等结构断言。
6. 运行 `node tools/schema/generate.mjs --check`、迁移一致性测试与后端全量测试。

## 约束

- `ctdutil` 版本与锁文件不一致时生成器退出；人工复核 DDL 差异后再更新锁定版本。
- `schema.sql` 的建表、索引与约束均为幂等形态，但不会修改同名的旧表结构。
- 不要绕过生成器手改 `schema.sql`、自动段或生成的前端常量。
