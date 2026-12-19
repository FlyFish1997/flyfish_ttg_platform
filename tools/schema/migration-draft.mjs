#!/usr/bin/env node
/**
 * 表结构迁移草稿生成器（自建轻量迁移器的配套工具，方案 A / 2026-12-19）。
 *
 * 用法（在仓库根目录执行）：
 *   node tools/schema/migration-draft.mjs <name>          # 对比 git HEAD 的 schema.sql 与当前 schema.sql，生成下一个 V{n}__<name>.sql 草稿
 *   node tools/schema/migration-draft.mjs <name> --from <旧 schema.sql 路径>
 *   node tools/schema/migration-draft.mjs --catchup <输出路径>   # 从当前 schema.sql 生成「存量老库补列」脚本
 *
 * 规则（口径正本 docs/数据库迁移.md）：
 * - 只自动生成「安全的新增」：新表、新列（alter table ... add column if not exists）、新索引、新增 / 变化的注释；
 * - 删列 / 删表 / 删索引 / 改列类型 / 改非空或默认值 / 新约束：**不自动生成**，只写进草稿末尾的 TODO 注释，必须人工评估并按
 *   「扩展 → 回填 → 收缩」手写迁移与数据回填；
 * - 已有迁移脚本一旦提交就不得改动内容（运行时会校验 SHA-256）；新改动永远是新的 V{n} 文件；
 * - 草稿生成后请人工审核，再运行后端测试（SchemaMigrationConsistencyTest 会验证 V1..Vn 与 schema.sql 完全一致）。
 *
 * 本脚本不执行 SQL、不连数据库。
 */
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const REPO = resolve(HERE, '../..')
const SCHEMA = join(REPO, 'backend/src/main/resources/schema.sql')
const MIGRATION_DIR = join(REPO, 'backend/src/main/resources/db/migration')

function die(msg) {
  console.error(`[migration-draft] ${msg}`)
  process.exit(1)
}

/** 把 schema.sql 解析成表结构模型（只认识 generate.mjs 生成的单行语句形态）。 */
export function parseSchema(sql) {
  const lines = sql.split(/\r?\n/)
  const tables = new Map()
  const warns = []
  let current = null

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const start = line.match(/^create table if not exists public\.([a-z0-9_]+)\s*\($/)
    if (start) {
      const table = start[1]
      const body = []
      const cols = []
      i++
      let closed = false
      for (; i < lines.length; i++) {
        const l = lines[i]
        if (/^\);\s*$/.test(l)) {
          closed = true
          break
        }
        body.push(l)
        const m = l.match(/^\s+([a-z0-9_]+)\s+(.+?),?\s*$/)
        if (!m) {
          warns.push(`表 ${table} 的建表体无法解析的一行：${l.trim()}`)
          continue
        }
        cols.push({ name: m[1], def: m[2].replace(/,$/, '').trim() })
      }
      if (!closed) die(`表 ${table} 的 create table 没有闭合`)
      current = {
        name: table,
        columns: cols,
        createSql: [`create table if not exists public.${table} (`, ...body, ');'].join('\n'),
        tableComment: null,
        columnComments: {},
        constraints: [],
        indexes: [],
      }
      tables.set(table, current)
      continue
    }
    if (!current) continue

    const tableComment = line.match(/^comment on table public\.([a-z0-9_]+) is '.*';$/)
    if (tableComment && tableComment[1] === current.name) {
      current.tableComment = line
      continue
    }
    const colComment = line.match(/^comment on column public\.([a-z0-9_]+)\.([a-z0-9_]+) is '.*';$/)
    if (colComment && colComment[1] === current.name) {
      current.columnComments[colComment[2]] = line
      continue
    }
    const constraint = line.match(/^alter table public\.([a-z0-9_]+) add constraint if not exists ([a-z0-9_]+) .*;$/)
    if (constraint && constraint[1] === current.name) {
      current.constraints.push({ name: constraint[2], sql: line })
      continue
    }
    const index = line.match(/^create (?:unique )?index if not exists ([a-z0-9_]+) on public\.([a-z0-9_]+) .*;$/)
    if (index && index[2] === current.name) {
      current.indexes.push({ name: index[1], sql: line })
      continue
    }
  }
  return { tables, warns }
}

function emitTableDefinition(t) {
  const out = [t.createSql]
  if (t.tableComment) out.push(t.tableComment)
  for (const col of t.columns) {
    const c = t.columnComments[col.name]
    if (c) out.push(c)
  }
  for (const c of t.constraints) out.push(c.sql)
  for (const idx of t.indexes) out.push(idx.sql)
  return out
}

/** 对比旧 / 新 schema.sql，返回 { statements, todo }（纯函数，便于测试）。 */
export function diffSchemas(oldSql, newSql) {
  const oldModel = parseSchema(oldSql).tables
  const newModel = parseSchema(newSql).tables
  const statements = []
  const todo = []

  for (const [name, nt] of newModel) {
    const ot = oldModel.get(name)
    if (!ot) {
      statements.push(...emitTableDefinition(nt))
      statements.push('')
      continue
    }
    const oldCols = new Map(ot.columns.map((c) => [c.name, c.def]))
    for (const col of nt.columns) {
      if (!oldCols.has(col.name)) {
        statements.push(`alter table public.${name} add column if not exists ${col.name} ${col.def};`)
        const c = nt.columnComments[col.name]
        if (c) statements.push(c)
      } else if (oldCols.get(col.name) !== col.def) {
        todo.push(`列定义变化：public.${name}.${col.name} 旧「${oldCols.get(col.name)}」→ 新「${col.def}」；请人工编写扩展 → 回填 → 收缩步骤`)
      }
    }
    for (const col of ot.columns) {
      if (!nt.columns.some((c) => c.name === col.name)) {
        todo.push(`删除列：public.${name}.${col.name}；先确认数据已归档 / 回填，脚本里用 alter table ... drop column if exists`)
      }
    }
    for (const [col, oldComment] of Object.entries(ot.columnComments)) {
      if (nt.columnComments[col] && nt.columnComments[col] !== oldComment) {
        statements.push(nt.columnComments[col])
      }
    }
    if (ot.tableComment && nt.tableComment && nt.tableComment !== ot.tableComment) {
      statements.push(nt.tableComment)
    }

    const oldIdx = new Set(ot.indexes.map((i) => i.name))
    for (const idx of nt.indexes) {
      if (!oldIdx.has(idx.name)) statements.push(idx.sql)
    }
    for (const idx of ot.indexes) {
      if (!nt.indexes.some((i) => i.name === idx.name)) {
        todo.push(`删除索引：${idx.name}（表 ${name}）；确认后手写 drop index if exists ${idx.name}`)
      }
    }
    const oldCons = new Set(ot.constraints.map((c) => c.name))
    const newCons = new Set(nt.constraints.map((c) => c.name))
    for (const c of nt.constraints) {
      if (!oldCons.has(c.name)) {
        todo.push(`新增约束：${c.name}（表 ${name}）；先校验存量数据不违反约束，再手写 alter table ... add constraint`)
      }
    }
    for (const c of ot.constraints) {
      if (!newCons.has(c.name)) {
        todo.push(`删除约束：${c.name}（表 ${name}）；确认后手写 alter table ... drop constraint if exists`)
      }
    }
  }
  for (const [name] of oldModel) {
    if (!newModel.has(name)) {
      todo.push(`删除表：public.${name}；先备份 / 归档数据，确认后再手写 drop table if exists public.${name}`)
    }
  }
  return { statements, todo }
}

/** 从当前 schema.sql 生成存量老库 catch-up 脚本：建表语句之后逐列补 add column if not exists。 */
export function buildCatchup(schemaSql) {
  const lines = schemaSql.split(/\r?\n/)
  const out = []
  let pending = null
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const start = line.match(/^create table if not exists public\.([a-z0-9_]+)\s*\($/)
    if (start) {
      pending = { table: start[1], cols: [] }
      out.push(line)
      continue
    }
    if (pending) {
      out.push(line)
      if (/^\);\s*$/.test(line)) {
        out.push('')
        out.push(`-- 存量库修复：表 ${pending.table} 已存在时 create table if not exists 会整条跳过，逐列补齐缺失的列（已有列空操作）。`)
        for (const col of pending.cols) {
          out.push(`alter table public.${pending.table} add column if not exists ${col.name} ${col.def};`)
        }
        out.push('')
        pending = null
      } else {
        const m = line.match(/^\s+([a-z0-9_]+)\s+(.+?),?\s*$/)
        if (m) pending.cols.push({ name: m[1], def: m[2].replace(/,$/, '').trim() })
      }
      continue
    }
    out.push(line)
  }
  return out.join('\n')
}

function nextVersion() {
  if (!existsSync(MIGRATION_DIR)) return 1
  let max = 0
  for (const f of readdirSync(MIGRATION_DIR)) {
    const m = f.match(/^V(\d+)__[a-z0-9_]+\.sql$/)
    if (m) max = Math.max(max, Number(m[1]))
  }
  return max + 1
}

function main() {
  const args = process.argv.slice(2)
  if (args.length === 0 || args.includes('--help') || args.includes('-h')) {
    console.log('用法：node tools/schema/migration-draft.mjs <name> [--from <旧 schema.sql>]')
    console.log('      node tools/schema/migration-draft.mjs --catchup <输出路径>')
    process.exit(0)
  }

  if (args[0] === '--catchup') {
    const outPath = args[1]
    if (!outPath) die('--catchup 需要输出路径')
    const schema = readFileSync(SCHEMA, 'utf8')
    const header = [
      '-- 存量老库一次性补齐脚本（由 tools/schema/migration-draft.mjs --catchup 生成，冻结后不得再改）。',
      '-- 用途：老库没有迁移历史时，迁移器把 V1 记为基线跳过；本脚本用「create table if not exists + 逐列 add column if not exists」',
      '--       补齐所有历史上新增的表与列，然后执行注释 / 约束 / 索引 / 种子（与 V1 同源、幂等、不删改任何数据）。',
      '-- 新库：V1 已建全，本脚本全部为空操作。',
      '',
    ].join('\n')
    const text = header + buildCatchup(schema).replace(/\r\n/g, '\n')
    const abs = resolve(REPO, outPath)
    mkdirSync(dirname(abs), { recursive: true })
    writeFileSync(abs, text, 'utf8')
    console.log(`[migration-draft] 已生成存量库补齐脚本：${relative(REPO, abs)}（${text.split('\n').length} 行）`)
    return
  }

  const name = args[0]
  if (!/^[a-z0-9_]+$/.test(name)) die('name 只能用小写字母 / 数字 / 下划线，例如 campaign_turn_designated')
  let oldSql
  const fromIdx = args.indexOf('--from')
  if (fromIdx >= 0) {
    const fromPath = args[fromIdx + 1]
    if (!fromPath) die('--from 需要旧 schema.sql 路径')
    oldSql = readFileSync(resolve(REPO, fromPath), 'utf8')
  } else {
    try {
      oldSql = execFileSync('git', ['show', 'HEAD:backend/src/main/resources/schema.sql'], {
        cwd: REPO,
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'pipe'],
      })
    } catch {
      die('拿不到 git HEAD 中的 schema.sql；请先提交上一版，或用 --from <旧 schema.sql 路径> 指定基线')
    }
  }
  const newSql = readFileSync(SCHEMA, 'utf8')
  const { statements, todo } = diffSchemas(oldSql, newSql)
  const version = nextVersion()
  const fileName = `V${version}__${name}.sql`
  const outPath = join(MIGRATION_DIR, fileName)
  if (existsSync(outPath)) die(`迁移脚本已存在，拒绝覆盖：${relative(REPO, outPath)}`)

  const head = [
    `-- ${fileName}（草稿，由 tools/schema/migration-draft.mjs 生成；人工审核后提交，提交后不得再改本文件内容）`,
    `-- 对比基线：${fromIdx >= 0 ? args[fromIdx + 1] : 'git HEAD:backend/src/main/resources/schema.sql'} → 当前 backend/src/main/resources/schema.sql`,
    '-- 只包含可自动生成的安全新增；删除 / 改类型 / 新约束等见文末 TODO，必须人工补齐后才能通过 SchemaMigrationConsistencyTest。',
    '',
  ]
  const todoBlock = todo.length
    ? ['', '-- ==================== TODO（需人工处理，当前未生成 SQL） ====================']
        .concat(todo.map((t) => `-- TODO: ${t}`))
    : []
  const text = head.concat(statements, todoBlock, ['']).join('\n')
  mkdirSync(MIGRATION_DIR, { recursive: true })
  writeFileSync(outPath, text, 'utf8')
  console.log(`[migration-draft] 已生成 ${relative(REPO, outPath)}：${statements.length} 行语句，${todo.length} 条 TODO`)
  for (const t of todo) console.log(`  TODO: ${t}`)
  if (todo.length > 0) {
    console.log('[migration-draft] 存在需要人工处理的 TODO；请补全迁移后再运行后端测试。')
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main()
}
