# 表结构设计 → H2 建表脚本

本目录是 [ctdutil](../../../ctdutil)（表结构登记与 DDL 生成工具）与本项目的接入点。

## 一句话链路

```
tools/schema/designs/*.json   ──ctdutil──▶   backend/src/main/resources/schema.sql   ──Spring Boot 启动──▶   H2 文件库
        （唯一真源，进版本库）                        （生成物，进版本库）                        （自动执行，幂等）
```

生成器同时维护 **[`docs/表设计总览.md`](../../docs/表设计总览.md)** 里被标记夹住的那一段
（ER 图、表清单、字段明细、字典码值）——内容 100% 从设计源推导，所以不会与设计漂移。

```markdown
<!-- BEGIN AUTO: 表与字段清单 -->   ← 生成器只替换这两行之间的内容
<!-- END AUTO: 表与字段清单 -->     ← 之外的部分（跨表设计决策）人工维护，生成器不碰
```

改动设计源却忘了重跑，`--check` 会**同时**报 `schema.sql` 与这份文档的漂移。

### ER 图的关系与基数：`relations.json`

ER 图里「谁指向谁、一个对多个」写在 **[`relations.json`](relations.json)**（人工维护）。
**它只用于生成文档，不产生任何 DDL。**

为什么必须单独声明、不能自动推：

- **基数推不出来**——「一个战役有多个成员」和「一个剧本上架到多个书架」在库里长得一模一样；
- **列名靠不住**——`creator_id` / `shop_id` / `user_id` 都指向 `T_USER`，含义完全不同。

生成器会**校验**这份声明：`parent` / `child` 必须是真实存在的表，`via` 必须是真实存在的列
（写成 `表名.列名`）。写错就直接报错退出——宁可挡住，也不要画一张指向不存在东西的图。
实测：把 `via` 改成一个不存在的列、把 `child` 改成一个不存在的表，都会被拦下并指出具体位置。

## 表设计约定（后续所有表照办）

这几条是逐张表讨论中定下来的**全局口径**，不是某张表的特例。新增表时逐条对照：

| # | 约定 | 为什么 |
|---|---|---|
| 1 | 主键用 `varchar(32)`，值由程序生成 | ctdutil 不支持自增/identity，它生成的主键只是普通 `not null` 列 |
| 2 | 数据不可物理删除，用状态字段标明 | 历史数据会引用旧行（他开过的团、留下的记录），删了就对不上号 |
| 3 | 每张表留 3 个备用字段 | 用上某个备用字段时，把用途写进字段说明、最好连名字一起改 |
| 4 | 每张表带 `created_at` / `updated_at` | 审计时间 |
| 5 | 每个字段必须写中文说明 | ctdutil 强制（`desc` 必填），避免出现没人知道含义的列 |
| 6 | 枚举值走字典表 `T_DICT_ITEM`，不写死在代码里 | 改叫法只改一行字典数据，不用改代码 |
| 7 | **不使用外键** | 项目明确口径。表之间的关系由应用层保证，数据库不做拦截 |

> 约定 1、5 是工具逼出来的；2、3、4、7 是项目口径；6 是数据结构选择。
>
> 约定 2 的落地方式：**不设单独的删除标记**，用状态字段里的「注销」表示。
> 若某张表的「业务状态」和「是否已删」确实是两回事，需要单独提出来讨论，不要自己加列。
>
> 约定 7 的代价要说清楚：数据库**不会**拦住「插一个不存在的店家 ID」这种事，
> 也拦不住「把玩家 ID 填进店家字段」。这层一致性完全落在应用代码上——
> 写实体和 Service 时必须显式校验，不能指望数据库兜底。

## 字典初始码值放在哪（seeds/）

字典表 `T_DICT_ITEM` 的初始数据写在 **`seeds/dict.json`**，由 `generate.mjs` 渲染成
「**不存在才插入**」的语句，追加在 `schema.sql` 末尾。

```json
{ "dictType": "USER_STATUS",
  "items": [ { "itemCode": "ACTIVE", "itemLabel": "正常", "sortNo": 1, "colorValue": "#67C23A" } ] }
```

↓ 生成

```sql
insert into public.t_dict_item (dict_id, dict_type, item_code, item_label, ...)
select 'SEED_USER_STATUS_ACTIVE', 'USER_STATUS', 'ACTIVE', '正常', ...
where not exists (select 1 from public.t_dict_item
                  where dict_type = 'USER_STATUS' and item_code = 'ACTIVE');
```

**为什么是「不存在才插入」而不是覆盖写入（MERGE/upsert）**：
种子的语义是**初始化**，不是同步。等字典管理界面做出来，管理员改过的叫法
不该在下次重启时被种子数据冲回去。已在 H2 2.4.240 实测：重复执行不报错、
不重复插入、也不覆盖已有值。

代价：**改了种子里的值，已有库不会自动更新**。要让改动生效，先手工删掉那一行，或删库重建。

`seeds/dict.json` 里的 `_typeName` 只是给维护者看的说明——字典表是单表方案，
**没有存「类型中文名」的列**，这个值不进数据库。

## 唯一约束写在设计源里

在设计源的 `indexes` 里加 `"unique": true` 即可，例如：

```json
"indexes": [
  { "name": "uq_t_user_login_name", "fields": ["login_name"], "unique": true }
]
```

会生成 `create unique index if not exists uq_t_user_login_name on public.t_user (login_name);`。

几条注意：

- **`unique` 只认真正的布尔 `true`**：`"true"` / `1` / 不写 都按普通索引处理（ctdutil 的既定口径）；
- **索引名建议显式写 `name`**：不写会由工具派生成 `idx_<表名>_<序号>`，
  而唯一索引用 `uq_` 前缀更易辨认（也便于和普通索引区分）；
- 同一组列的**普通索引与唯一索引不要并存**：唯一索引已能替代普通索引做检索，
  多出来的那条只拖慢写入。`SchemaInitTest.dictTableHasNoRedundantIndexOnSameColumns` 盯着这一点。

> ctdutil v2.2.0 之前**表达不了**唯一约束，所以这 4 条曾写在 `manual/constraints.sql` 里绕道。
> v2.2.0 支持后已迁回各自的设计源（见该文件头部注释）。

### `manual/constraints.sql` —— 现在空着，但保留

它从「唯一约束的存放处」变成了**逃生口**：将来若出现 ctdutil 确实表达不了的约束
（例如 CHECK 约束），写回那里，不要去改生成器、更不要手工改 `schema.sql`。

同一套铁律仍然适用：**每一条都必须幂等**（`create ... if not exists` / `drop ... if exists`），
因为 Spring Boot 每次启动都会执行 `schema.sql`。

> 本项目**禁止使用外键**（约定 7），所以那里也不会出现外键，表间关系一律由应用层保证。

## 用法

```bash
# 生成（会覆盖 backend/src/main/resources/schema.sql）
node tools/schema/generate.mjs

# 只检查设计源与 schema.sql 是否漂移（CI / 提交前用），漂移则退出码 1
node tools/schema/generate.mjs --check
```

## 新增一张表

1. 在 `designs/` 下新建 `<表名>.json`（可直接复制 `t-dict-item.json` 改写）；
2. 唯一约束在设计源的 `indexes` 里写 `"unique": true`（见上节）；**不要建外键**（约定 7）；
3. 需要新的字典码值时，在 `seeds/dict.json` 加一条（见上节）；
4. `node tools/schema/generate.mjs`（同时更新 `schema.sql` 与 `docs/表设计总览.md` 的自动段）；
5. 在 `backend/src/test/java/com/flyfish/prd/SchemaInitTest.java` 补上对应的结构断言；
6. `cd backend && mvn test`。

**方向要说清楚**：`designs/*.json` 是 ctdutil 的**输入**，不是它的输出。它由人编写（目前就是手工写），
`generate.mjs` 把它喂给 ctdutil，产出才是 `schema.sql`。

ctdutil 的**人类界面**（双击 `ctdutil/index.html`）适合手工设计，但它只能**导出 Excel** 和**复制 DDL**——
实测它的全部按钮只有「导出 Excel」「复制 DDL」「重新填写」以及增删字段/索引的控件，
**既没有导出 JSON 的按钮，也没有导入 JSON 的入口**。所以界面设计完，仍然要手工转写成 `designs/*.json`。

唯一的程序化出口是在浏览器控制台里调 `window.ctdutil.getData()`：它返回的正是设计源那种结构的对象，
可以复制出来直接存成 JSON，再经 `setData()` 灌回去。

## 三个必须知道的约束

### 1. 产出被改写成幂等形态

ctdutil 生成的是 `create table`（没有 `if not exists`），而 Spring Boot **每次启动都会执行 `schema.sql`**。

实测：原样脚本第二次执行 → `JdbcSQLSyntaxErrorException: Table "T_ORDER" already exists`（当时用的是示例表），退出码 1。

因此 `generate.mjs` 统一改写为：

| 原语句 | 改写后 |
|---|---|
| `create table ...` | `create table if not exists ...` |
| `create index ...` | `create index if not exists ...` |
| `alter table ... add constraint ...` | `alter table ... add constraint if not exists ...` |
| `comment on ...` | 原样（本身幂等） |

三种 `if not exists` 写法已在 **H2 2.4.240**（本项目 Spring Boot 4.1.1 锁定的版本）上实测：连续执行两次均退出码 0。

### 2. 幂等的代价：它不会告诉你结构变了

`create table if not exists` 遇到"表已存在但结构不同"会**静默跳过**。所以：

- 脚本执行成功 **≠** 库结构与设计一致；
- 改字段类型/长度时，**已有的 H2 文件库不会自动跟着变**。开发期请删掉 `backend/data/` 下的库文件重建；
- 真正的把关在 `SchemaInitTest`：它读 `information_schema` 反向核对类型、长度、精度、中文注释、主键与索引，覆盖"建表语句成功"证明不了的部分。

> 这也是我们**没有**用 `spring.sql.init.continue-on-error=true` 的原因——那会把"建表失败"也吞掉。

### 3. ctdutil 是独立项目，这里做版本锚定而不是复制源码

`ctdutil.lock.json` 记录锚定版本。如果你机器上 ctdutil 版本与锚定值不一致，`generate.mjs` 会直接失败并要求你先复核 DDL 差异。

原因：复制源码会立刻形成两份会漂移的实现；而 ctdutil 仍在演进（v2.1.0 刚加了 H2/MySQL 支持）。

指向别处的 ctdutil：

```powershell
$env:CTDUTIL_HOME = "D:\path\to\ctdutil"
node tools/schema/generate.mjs
```

## 环境前提

- Node.js ≥ 18（实测 24.19.0）
- ctdutil 需要 H2 目标库支持（≥ v2.1.0）

设计源目前只有 `t-dict-item.json`（数据字典），其余业务表按上面的流程逐张新增。
