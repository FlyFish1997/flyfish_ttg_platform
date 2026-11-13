#!/usr/bin/env node
/**
 * 把 tools/schema/designs/*.json 编译成后端启动要用的 H2 建表脚本。
 *
 * 用法：
 *   node tools/schema/generate.mjs            生成并覆盖 backend/src/main/resources/schema.sql
 *   node tools/schema/generate.mjs --check    只检查是否漂移（不写文件），漂移则退出码 1
 *
 * 产出 = 表结构（ctdutil 生成）+ 人工约束（manual/constraints.sql）+ 字典种子（seeds/*.json），
 * 三者拼成一个 schema.sql 交给 Spring Boot 执行。运行时不感知这个拆分。
 *
 * 另有一个副产物：`frontend/src/constants/dictTypes.generated.ts`（字典类型的中文名）。
 * 字典表没有「类型中文名」列（单表方案），中文名只写在种子的 `_typeName` 里；
 * 前端「字典类型」下拉要显示中文名，所以这里把它渲染成前端常量，避免再手抄一份。
 *
 * 设计要点（每一条都是实测逼出来的，别随手改）：
 *
 * 1. 不捕获子进程 stdout。本机沙箱禁止带管道的 stdio，因此改用 ctdutil 的
 *    `--out` / `--ddl-out` 让结果与 DDL 落盘，再从文件读回；诊断信息走 inherit 直通。
 *
 * 2. 产出必须幂等。ctdutil 生成的是 `create table`（无 if not exists），而
 *    Spring Boot 每次启动都会执行 schema.sql —— 实测第二次启动即
 *    报 `Table "T_ORDER" already exists`（退出码 1）。因此这里统一改写为
 *    `create table / create index / add constraint` 的 if not exists 形式
 *    （已在 H2 2.4.240 上实测：连续执行两次均退出码 0）。
 *
 * 3. 产出必须逐字节稳定。不写时间戳、不写随机量，否则 --check 恒为漂移。
 *    种子里的 `current_timestamp` 是 SQL 文本，不影响文件字节稳定性。
 *
 * 4. 幂等是有代价的：`create table if not exists` 对"表已存在但结构不同"会静默跳过。
 *    所以本脚本只负责把设计变成脚本；"库里的表是否真符合设计"由后端测试
 *    （backend/src/test/java/.../SchemaInitTest.java）读 information_schema 反向核对。
 */
import { readFileSync, writeFileSync, readdirSync, existsSync, mkdirSync, rmSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { spawnSync } from 'node:child_process'
import { join, dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(HERE, '..', '..')
const DESIGNS_DIR = join(HERE, 'designs')
const SEEDS_DIR = join(HERE, 'seeds')
const RELATIONS_FILE = join(HERE, 'relations.json')
const TMP_DIR = join(HERE, '.tmp')
const TARGET = join(ROOT, 'backend', 'src', 'main', 'resources', 'schema.sql')
const CATALOG = join(ROOT, 'docs', '表设计总览.md')
const CATALOG_BEGIN = '<!-- BEGIN AUTO: 表与字段清单 -->'
const CATALOG_END = '<!-- END AUTO: 表与字段清单 -->'
const DICT_TYPE_LABELS = join(ROOT, 'frontend', 'src', 'constants', 'dictTypes.generated.ts')
const CHECK_ONLY = process.argv.includes('--check')

const problems = []
const fail = (msg) => {
  console.error(`[schema] 失败：${msg}`)
  process.exit(1)
}

const lock = JSON.parse(readFileSync(join(HERE, 'ctdutil.lock.json'), 'utf8'))
const home = process.env[lock.homeEnvOverride] || lock.home
const cli = join(home, lock.entry)

if (!existsSync(cli)) {
  fail(`找不到 ctdutil 入口 ${cli}\n        请设置环境变量 ${lock.homeEnvOverride} 指向 ctdutil 项目根目录。`)
}

/**
 * 把 ctdutil 的输出改写成可重复执行的形态。
 * 只动四种语句，comment on 本身幂等，原样保留。
 *
 * 注意 `create (unique )?index` 那个可选分组：ctdutil v2.2.0 起支持索引的 `unique: true`，
 * 产出的是 `create unique index ...`。早期版本的正则只匹配 `create index`，
 * 会**静默漏掉**唯一索引（实测：`create unique index uq_x on t (a);` 原样通过），
 * 结果是脚本第二次启动报「索引已存在」。这里显式覆盖两种形态。
 */
function makeIdempotent(sql) {
  return sql
    .replace(/\bcreate table\s+(?!if not exists\b)/gi, 'create table if not exists ')
    .replace(
      /\bcreate (unique )?index\s+(?!if not exists\b)/gi,
      (_, unique) => `create ${unique ? 'unique ' : ''}index if not exists `,
    )
    .replace(/\badd constraint\s+(?!if not exists\b)/gi, 'add constraint if not exists ')
}

/** SQL 字符串字面量：单引号转义为两个；空值写字面 null。 */
function sqlStr(value) {
  if (value === undefined || value === null || value === '') return 'null'
  return `'${String(value).replace(/'/g, "''")}'`
}

/** SQL 数值字面量；空值写字面 null。 */
function sqlNum(value) {
  if (value === undefined || value === null || value === '') return 'null'
  return String(value)
}

/**
 * 种子行的主键：优先用可读形式 SEED_<类型>_<代码>，超过 32 字符则退化成定长摘要。
 * 必须确定性——否则每次生成都不同，--check 恒为漂移。
 */
function seedId(dictType, itemCode) {
  const readable = `SEED_${dictType}_${itemCode}`.toUpperCase()
  if (readable.length <= 32) return readable
  return `SEED_${createHash('sha1').update(readable).digest('hex').slice(0, 27)}`
}

/**
 * 把 seeds/*.json 渲染成「不存在才插入」的语句。
 *
 * 为什么不用 MERGE / upsert：种子数据的语义是**初始化**，不是同步。
 * 等字典管理界面做出来，管理员改过的叫法不该在下次重启时被种子数据冲回去。
 * 已在 H2 2.4.240 实测：重复执行不报错、不重复插入、也不覆盖已有值。
 */
function renderSeeds() {
  const files = existsSync(SEEDS_DIR)
    ? readdirSync(SEEDS_DIR).filter((f) => f.endsWith('.json')).sort()
    : []
  if (files.length === 0) return null

  const seen = new Set()
  const lines = []
  const groups = []
  let count = 0

  for (const file of files) {
    const doc = JSON.parse(readFileSync(join(SEEDS_DIR, file), 'utf8'))
    for (const group of doc.dictTypes || []) {
      const dictType = group.dictType
      if (!dictType) {
        problems.push(`${file}: 有一个字典分组缺少 dictType`)
        continue
      }
      const items = []
      for (const item of group.items || []) {
        if (!item.itemCode || !item.itemLabel) {
          problems.push(`${file}: (${dictType}) 有字典项缺少 itemCode 或 itemLabel`)
          continue
        }
        const key = `${dictType}::${String(item.itemCode).toUpperCase()}`
        if (seen.has(key)) {
          problems.push(`${file}: 字典项重复 (${dictType}, ${item.itemCode})`)
          continue
        }
        seen.add(key)

        lines.push(
          'insert into public.t_dict_item\n'
            + '    (dict_id, dict_type, item_code, item_label, item_short, sort_no, status,'
            + ' color_value, num_value, created_at, updated_at)\n'
            + `select ${sqlStr(seedId(dictType, item.itemCode))}, ${sqlStr(dictType)},`
            + ` ${sqlStr(item.itemCode)}, ${sqlStr(item.itemLabel)}, ${sqlStr(item.itemShort)},`
            + ` ${sqlNum(item.sortNo ?? 0)}, ${sqlNum(item.status ?? 1)},`
            + ` ${sqlStr(item.colorValue)}, ${sqlNum(item.numValue)},`
            + ' current_timestamp, current_timestamp\n'
            + `where not exists (select 1 from public.t_dict_item where dict_type = ${sqlStr(dictType)}`
            + ` and item_code = ${sqlStr(item.itemCode)});`,
        )
        items.push(item)
        count += 1
      }
      if (items.length > 0) {
        if (!group._typeName) {
          problems.push(`${file}: 字典分组 ${dictType} 缺少 _typeName（前端「字典类型」下拉要显示中文名）`)
        }
        groups.push({ dictType, typeName: group._typeName, items })
      }
    }
  }

  if (lines.length === 0) return null
  return {
    count,
    groups,
    text:
      '-- ======== seeds/*.json（字典初始码值，不存在才插入）========\n'
      + '-- 语义是初始化，不是同步：库里已有这条就一个字都不动。\n'
      + '-- 所以改了种子值，已有库不会自动更新 —— 要先手工删掉那一行，或删库重建。\n\n'
      + lines.join('\n\n'),
  }
}

/** JS 单引号字符串字面量（换行渲染成空格，保证一行一个键值对）。 */
function jsStr(value) {
  return String(value ?? '')
    .replace(/\\/g, '\\\\')
    .replace(/'/g, "\\'")
    .replace(/\r?\n/g, ' ')
}

/**
 * 字典类型的中文名 → 前端常量文件（`frontend/src/constants/dictTypes.generated.ts`）。
 *
 * 为什么需要它：字典是**单表**方案（`t_dict_item`），表里没有「类型中文名」列；
 * 中文名只存在于种子的 `_typeName`（维护者说明，不进数据库）。前端要显示中文名，
 * 就只能在这里生成——手抄一份进 `.vue`，加字典类型时必然漏。
 *
 * 缺 `_typeName` 的分组在 `renderSeeds` 里已经记成问题（退出码 1）：宁可生成失败，
 * 也不要界面上出现裸代码。
 */
function renderDictTypeLabels(seedGroups) {
  const lines = [
    '// 本文件由 tools/schema/generate.mjs 生成 —— 请勿手工编辑。',
    '// 来源：tools/schema/seeds/dict.json 的 dictTypes[]._typeName（字典表没有「类型中文名」列）。',
    '// 用途：前端「字典类型」下拉显示中文名。改中文名请改种子，再重跑 node tools/schema/generate.mjs；',
    '//       --check 会拦住忘记重跑的人。',
    '',
    '/** 字典类型代码 → 中文名。未收录的代码由调用方回退显示代码本身。 */',
    'export const DICT_TYPE_LABELS: Record<string, string> = {',
  ]
  for (const group of seedGroups) {
    lines.push(`  ${group.dictType}: '${jsStr(group.typeName)}',`)
  }
  lines.push('}', '')
  return lines.join('\n')
}

/** 把设计源里的中文类型名渲染成文档用的写法。 */
function fieldType(f) {
  switch (f.type) {
    case '字符型':
      return `字符型(${f.length})`
    case '数值型':
      return `数值型(${f.precision},${f.scale})`
    case '整型':
      return '整型'
    case '日期型':
      return '日期型'
    case '时间戳':
      return '时间戳'
    default:
      return String(f.type ?? '字符型')
  }
}

const code = (s) => `\`${s}\``

/** 设计源的中文类型名 → ER 图里能用的基础类型（mermaid 的属性类型不能带括号）。 */
function sqlTypeOf(f) {
  switch (f.type) {
    case '字符型':
      return 'varchar'
    case '数值型':
      return 'numeric'
    case '整型':
      return 'int'
    case '日期型':
      return 'date'
    case '时间戳':
      return 'timestamp'
    default:
      return 'varchar'
  }
}

/** mermaid erDiagram 的基数符号。 */
function mermaidCardinality(cardinality) {
  switch (cardinality) {
    case '1:1':
      return '||--||'
    case 'N:1':
      return '}o--||'
    default:
      return '||--o{'
  }
}

/** mermaid 的属性注释用双引号包，内部出现双引号会破坏语法。 */
const mq = (s) => String(s ?? '').replace(/"/g, "'")

/**
 * 读 relations.json 并校验：parent/child 必须是真实存在的表，via 必须是真实存在的列。
 * 宁可挡住报错，也不要画出一张指向不存在的表（或列）的图——图错了比没图更糟。
 */
function loadRelations(tables) {
  if (!existsSync(RELATIONS_FILE)) return []
  const byName = new Map(tables.map((t) => [t.table, t]))
  const doc = JSON.parse(readFileSync(RELATIONS_FILE, 'utf8'))
  const relations = doc.relations ?? []
  const known = ['1:N', 'N:1', '1:1']

  for (const r of relations) {
    const where = `${r.parent ?? '?'}→${r.child ?? '?'}`
    for (const side of ['parent', 'child']) {
      if (!byName.has(r[side])) {
        problems.push(`relations.json: ${where} 的 ${side}="${r[side]}" 在设计源里没有这张表`)
      }
    }
    if (!known.includes(r.cardinality)) {
      problems.push(
        `relations.json: ${where} 的 cardinality="${r.cardinality}" 不认识（只支持 ${known.join(' / ')}）`,
      )
    }
    if (r.via) {
      const dot = r.via.lastIndexOf('.')
      const table = dot < 0 ? null : byName.get(r.via.slice(0, dot))
      const col = dot < 0 ? '' : r.via.slice(dot + 1)
      if (!table) {
        problems.push(`relations.json: ${where} 的 via="${r.via}" 格式应为 表名.列名`)
      } else if (!table.fields.some((f) => f.name === col)) {
        problems.push(`relations.json: ${where} 的 via 列 "${col}" 在 ${table.table} 上不存在`)
      }
    }
  }
  return relations
}

/**
 * 渲染 ER 图。
 *
 * 只画「主键 + 唯一键 + 关系承载列」——完整字段在下面的字段明细里。
 * 97 个字段全画出来会让图被属性列表淹没，反而看不清关系——而关系才是这张图的用途。
 */
function renderErDiagram(tables, relations) {
  const viaByTable = new Map()
  for (const r of relations) {
    if (!r.via) continue
    const dot = r.via.lastIndexOf('.')
    if (dot < 0) continue
    const table = r.via.slice(0, dot)
    const col = r.via.slice(dot + 1)
    if (!viaByTable.has(table)) viaByTable.set(table, new Set())
    viaByTable.get(table).add(col)
  }

  const out = ['```mermaid', 'erDiagram']
  for (const r of relations) {
    out.push(`    ${r.parent} ${mermaidCardinality(r.cardinality)} ${r.child} : "${mq(r.label)}"`)
  }
  for (const t of tables) {
    const pk = new Set(t.pk?.fields ?? [])
    const uk = new Set()
    for (const i of t.indexes ?? []) {
      if (i.unique === true) for (const f of i.fields) uk.add(f)
    }
    const via = viaByTable.get(t.table) ?? new Set()
    out.push('')
    out.push(`    ${t.table} {`)
    for (const f of t.fields) {
      const isPk = pk.has(f.name)
      const isUk = !isPk && uk.has(f.name)
      if (!isPk && !isUk && !via.has(f.name)) continue
      const key = isPk ? ' PK' : isUk ? ' UK' : ''
      out.push(`        ${sqlTypeOf(f)} ${f.name}${key} "${mq(f.desc)}"`)
    }
    out.push('    }')
  }
  out.push('```')
  return out.join('\n')
}

/**
 * 渲染「表与字段清单」自动段。
 *
 * 内容 100% 从设计源推导——这正是把它做成**生成物**而不是手写文档的原因：
 * 手写的总览一定会过期，而这里改了设计源就必须重跑，--check 会拦住忘记重跑的人。
 */
function renderCatalogSection(tables, seedGroups, relations) {
  const out = []
  out.push('')
  out.push('### 实体关系图（ER）')
  out.push('')
  out.push(renderErDiagram(tables, relations))
  out.push('')
  out.push(
    '> **这张图画的是逻辑关系，数据库里一根外键都没有**（表设计约定第 7 条）——'
      + '插入一个不存在的 `shop_id` 不会被拦下，一致性由应用层保证。',
  )
  out.push('>')
  out.push('> - `||--o{` 读作「一个对多个」。')
  out.push('> - 只画了主键（PK）、唯一键（UK）和承载关系的列，**完整字段见下方字段明细**。')
  out.push(
    '> - **多个字段同时带 `UK`，表示它们共同构成一个唯一键**（例如 `T_CAMPAIGN_MEMBER` 的'
      + '「战役 + 玩家」），不是各自唯一。',
  )
  out.push(
    '> - 各表的 `status` 等枚举字段含义来自 `T_DICT_ITEM`，按「类型 + 代码」软关联，'
      + '没有承载它的列，因此不在图中连线。',
  )
  out.push('')
  out.push('### 表清单')
  out.push('')
  out.push('| 表名 | 含义 | 字段数 |')
  out.push('|---|---|---|')
  for (const t of tables) {
    out.push(`| ${code(t.table)} | ${t.tableDesc} | ${t.fields.length} |`)
  }
  out.push('')
  out.push(`共 ${tables.length} 张表、${tables.reduce((n, t) => n + t.fields.length, 0)} 个字段。`)
  out.push('')

  out.push('### 字段明细')
  for (const t of tables) {
    out.push('')
    out.push(`#### ${code(t.table)} — ${t.tableDesc}`)
    out.push('')
    const pk = (t.pk?.fields ?? []).map(code).join('、') || '—'
    const uniq =
      (t.indexes ?? [])
        .filter((i) => i.unique === true)
        .map((i) => `${code(i.name ?? '自动命名')}（${i.fields.map(code).join('、')}）`)
        .join('　') || '—'
    const idx =
      (t.indexes ?? [])
        .filter((i) => i.unique !== true)
        .map((i) => i.fields.map(code).join('、'))
        .join('　') || '—'
    out.push(`主键：${pk}　|　唯一约束：${uniq}　|　普通索引：${idx}`)
    out.push('')
    out.push('| 字段 | 类型 | 说明 |')
    out.push('|---|---|---|')
    for (const f of t.fields) {
      out.push(`| ${code(f.name)} | ${fieldType(f)} | ${f.desc} |`)
    }
  }

  if (seedGroups.length > 0) {
    out.push('')
    out.push('### 字典码值')
    out.push('')
    out.push('摘自 `tools/schema/seeds/dict.json`。改叫法只改那里，不用动代码。')
    for (const g of seedGroups) {
      out.push('')
      out.push(`**${g.dictType}**${g.typeName ? `（${g.typeName}）` : ''}`)
      out.push('')
      out.push('| 代码 | 含义 | 排序 | 颜色 |')
      out.push('|---|---|---|---|')
      for (const it of g.items) {
        out.push(
          `| ${code(it.itemCode)} | ${it.itemLabel} | ${it.sortNo ?? ''} | ${it.colorValue ?? '—'} |`,
        )
      }
    }
  }

  out.push('')
  return out.join('\n')
}

/** 把自动段替换进文档（两个标记之间）。标记缺失返回 null，交由调用方报错。 */
function spliceCatalog(current, section) {
  const i = current.indexOf(CATALOG_BEGIN)
  const j = current.indexOf(CATALOG_END)
  if (i < 0 || j < 0 || j < i) return null
  return `${current.slice(0, i + CATALOG_BEGIN.length)}\n${section}${current.slice(j)}`
}

const designs = readdirSync(DESIGNS_DIR).filter((f) => f.endsWith('.json')).sort()
if (designs.length === 0) {
  fail(`设计源目录 ${DESIGNS_DIR} 下没有任何 .json 文件。`)
}

mkdirSync(TMP_DIR, { recursive: true })

const blocks = []
const tables = []
let version = null

for (const file of designs) {
  const src = join(DESIGNS_DIR, file)
  const resFile = join(TMP_DIR, `${file}.result.json`)
  const ddlFile = join(TMP_DIR, `${file}.ddl.sql`)

  for (const p of [resFile, ddlFile]) if (existsSync(p)) rmSync(p, { force: true })

  const design = JSON.parse(readFileSync(src, 'utf8'))
  if (String(design.db || '').toLowerCase() !== lock.targetDb) {
    problems.push(`${file}: db="${design.db}"，本项目后端是 ${lock.targetDb}，拒绝混入`)
    continue
  }

  const run = spawnSync(
    process.execPath,
    [cli, '--in', src, '--out', resFile, '--ddl-out', ddlFile, '--strict'],
    { stdio: ['ignore', 'ignore', 'inherit'] },
  )

  if (!existsSync(resFile)) {
    problems.push(`${file}: ctdutil 未产出结果对象（退出码 ${run.status}）`)
    continue
  }

  const result = JSON.parse(readFileSync(resFile, 'utf8'))
  version = version || result.version

  if (!result.ok) {
    const codes = result.errors.map((e) => e.code).join(', ')
    problems.push(`${file}: 校验未通过 → ${codes}`)
    continue
  }
  if (!existsSync(ddlFile)) {
    problems.push(`${file}: DDL 未落盘（ddlOut.reason=${result.ddlOut && result.ddlOut.reason}）`)
    continue
  }

  blocks.push(`-- ======== ${file} ========\n${makeIdempotent(readFileSync(ddlFile, 'utf8').trim())}`)
  tables.push(design)
}

if (version && version !== lock.expectedVersion) {
  problems.push(
    `ctdutil 版本漂移：锚定 ${lock.expectedVersion}，实际 ${version}\n` +
      `        升级 ctdutil 后请先复核生成的 DDL 差异，再更新 tools/schema/ctdutil.lock.json`,
  )
}

const seeds = renderSeeds()
// 字典类型中文名的前端常量（与 seeds 同源）：--check 一并比对，忘了重跑就会红。
const dictTypeLabels = renderDictTypeLabels(seeds ? seeds.groups : [])

// 关系声明必须在这里加载——也就是必须在下面那个「问题检查」**之前**。
// 曾经把它放在检查之后，结果 loadRelations 报的问题永远不会被输出，
// 那段校验成了死代码（实测：via 指向一个不存在的列，生成器照样退出码 0）。
const sortedTables = [...tables].sort((a, b) => String(a.table).localeCompare(String(b.table)))
const relations = loadRelations(sortedTables)

if (problems.length > 0) {
  console.error('[schema] 有 %d 处问题：', problems.length)
  for (const p of problems) console.error(`  - ${p}`)
  process.exit(1)
}

const header = [
  '-- 本文件由 tools/schema/generate.mjs 生成 —— 请勿手工编辑。',
  '-- 表结构来源：tools/schema/designs/*.json（经 ctdutil 生成）',
  '-- 约束来源：tools/schema/manual/constraints.sql（人工维护）',
  '-- 数据来源：tools/schema/seeds/*.json（字典初始码值）',
  `-- 目标库：${lock.targetDb.toUpperCase()}（文件模式） | 生成器：ctdutil ${version}`,
  '-- 已改写为幂等形态（if not exists），可被 Spring Boot 在每次启动时安全重复执行。',
].join('\n')

// ctdutil 只能产出 表/列/注释/主键/普通索引，表达不了唯一索引与外键。
// 这部分放在人工维护的文件里，由这里追加进来——运行时仍然只有一个 schema.sql。
const manualFile = join(HERE, 'manual', 'constraints.sql')
const parts = [header, blocks.join('\n\n')]
if (existsSync(manualFile)) {
  parts.push(
    '-- ======== manual/constraints.sql（人工维护，ctdutil 表达不了的约束）========\n'
      + readFileSync(manualFile, 'utf8').trim(),
  )
}
// 种子放最后：它写的是数据，依赖前面已经建好的表和唯一索引。
if (seeds) parts.push(seeds.text)
const content = `${parts.join('\n\n')}\n`

const seedCount = seeds ? seeds.count : 0

// ── 表设计总览：只替换两个标记之间的「表与字段清单」，文档其余部分由人工维护 ──
if (!existsSync(CATALOG)) {
  fail(`找不到 ${CATALOG}\n        它是「自动段 + 手工段」的载体，需要先在仓库里存在。`)
}
const catalogCurrent = readFileSync(CATALOG, 'utf8')
const catalogContent = spliceCatalog(
  catalogCurrent,
  renderCatalogSection(sortedTables, seeds ? seeds.groups : [], relations),
)
if (catalogContent === null) {
  fail(
    `${CATALOG} 里找不到自动段标记，无法替换。\n`
      + `        需要同时存在这两行：${CATALOG_BEGIN} 和 ${CATALOG_END}`,
  )
}

if (CHECK_ONLY) {
  if (!existsSync(TARGET)) fail(`--check：${TARGET} 不存在，请先运行 generate.mjs`)
  const current = readFileSync(TARGET, 'utf8')
  if (current !== content) {
    console.error('[schema] 漂移：schema.sql 与 designs/ / seeds/ 不一致。')
    console.error('        请在项目根目录执行：node tools/schema/generate.mjs')
    process.exit(1)
  }
  if (catalogCurrent !== catalogContent) {
    console.error('[schema] 漂移：docs/表设计总览.md 的自动段与设计源不一致。')
    console.error('        请在项目根目录执行：node tools/schema/generate.mjs')
    process.exit(1)
  }
  if (!existsSync(DICT_TYPE_LABELS)) {
    fail(`--check：${DICT_TYPE_LABELS} 不存在，请先运行 generate.mjs`)
  }
  if (readFileSync(DICT_TYPE_LABELS, 'utf8') !== dictTypeLabels) {
    console.error('[schema] 漂移：frontend/src/constants/dictTypes.generated.ts 与 seeds/ 的 _typeName 不一致。')
    console.error('        请在项目根目录执行：node tools/schema/generate.mjs')
    process.exit(1)
  }
  rmSync(TMP_DIR, { recursive: true, force: true })
  console.log(
    `[schema] check 通过：schema.sql 与 ${designs.length} 份设计源、${seedCount} 条字典种子一致（ctdutil ${version}）`,
  )
  console.log('[schema] check 通过：docs/表设计总览.md 的自动段已同步')
  console.log(`[schema] check 通过：${DICT_TYPE_LABELS} 与字典种子的 _typeName 一致`)
  process.exit(0)
}

mkdirSync(dirname(TARGET), { recursive: true })
writeFileSync(TARGET, content, 'utf8')
if (catalogCurrent !== catalogContent) writeFileSync(CATALOG, catalogContent, 'utf8')
mkdirSync(dirname(DICT_TYPE_LABELS), { recursive: true })
if (!existsSync(DICT_TYPE_LABELS) || readFileSync(DICT_TYPE_LABELS, 'utf8') !== dictTypeLabels) {
  writeFileSync(DICT_TYPE_LABELS, dictTypeLabels, 'utf8')
}
rmSync(TMP_DIR, { recursive: true, force: true })
console.log(`[schema] 已生成 ${TARGET}`)
console.log(
  `         设计源 ${designs.length} 份 | 字典种子 ${seedCount} 条 | ctdutil ${version} | ${content.split('\n').length} 行`,
)
console.log(`[schema] 已同步 ${CATALOG} 的自动段`)
console.log(`[schema] 已同步 ${DICT_TYPE_LABELS}（${seeds ? seeds.groups.length : 0} 个字典类型的中文名）`)
