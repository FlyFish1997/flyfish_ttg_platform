#!/usr/bin/env node
/**
 * 《业务规则书》正文编译：tools/rulebook/src/*.md → backend/src/main/resources/rulebook/rulebook.json
 *
 *   node tools/rulebook/build.mjs            生成并覆盖 rulebook.json
 *   node tools/rulebook/build.mjs --check    只校验：已有 rulebook.json 与 src 编译结果一致则退出码 0
 *
 * 源文件格式（四份 Markdown 子集，按文件名排序拼成一本书）：
 *   # 第一卷 总则                  ← 卷标题（中文序号 + 空格 + 卷名）
 *   ## 第一章 名词解释              ← 章标题（中文序号 + 空格 + 章名）
 *   正文……                         ← 只用 ### 小节 / 段落 / 列表 / **加粗** / `代码`
 *
 * ID 规则（稳定，供数据库幂等 upsert）：书 RB-0001；卷第 i 卷 RB-{i:02}；第 i 卷第 j 章 RB-{i:02}-{j:02}。
 * 校验失败（空卷、空章、正文超列宽、表格等不支持的标记）直接退出码 1，不写文件。
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = join(HERE, '..', '..')
const SRC_DIR = join(HERE, 'src')
const TARGET = join(ROOT, 'backend', 'src', 'main', 'resources', 'rulebook', 'rulebook.json')
const CHECK = process.argv.includes('--check')

const BOOK = {
  ruleBookId: 'RB-0001',
  bookName: '业务规则书',
  bookDesc:
    'flyfish_ttg_platform 现行业务规则手册：按卷分章整理现行有效的规则，供店家与主持人查阅。先看目录，点章节读正文；支持模糊查询。',
  edition: '2026-12-18 现行版'
}
const MAX_CONTENT = 20000

function fail(message) {
  console.error('[rulebook] 失败：' + message)
  process.exit(1)
}

function parseHeading(line, level) {
  const m = new RegExp(`^${'#'.repeat(level)}\\s+(\\S+)\\s+(.+)$`).exec(line)
  if (!m) {
    fail(`标题格式应为「${'#'.repeat(level)} 序号 标题」：${line}`)
  }
  return { no: m[1], title: m[2].trim() }
}

function parse() {
  if (!existsSync(SRC_DIR)) {
    fail(`找不到源目录 ${SRC_DIR}`)
  }
  const files = readdirSync(SRC_DIR).filter((f) => f.endsWith('.md')).sort()
  if (files.length === 0) {
    fail('tools/rulebook/src 下没有 .md 源文件')
  }
  const volumes = []
  let volume = null
  let chapter = null
  let chapterLines = []
  const problems = []

  const flushChapter = () => {
    if (!chapter) return
    while (chapterLines.length > 0 && chapterLines[chapterLines.length - 1].trim() === '') chapterLines.pop()
    while (chapterLines.length > 0 && chapterLines[0].trim() === '') chapterLines.shift()
    const content = chapterLines.join('\n')
    if (!content.trim()) {
      problems.push(`${volume.no} ${chapter.no} ${chapter.title} 正文为空`)
    }
    if (content.length > MAX_CONTENT) {
      problems.push(`${volume.no} ${chapter.no} ${chapter.title} 正文 ${content.length} 字超过上限 ${MAX_CONTENT}`)
    }
    if (/^\s*\|.*\|\s*$/m.test(content)) {
      problems.push(`${volume.no} ${chapter.no} ${chapter.title} 含 Markdown 表格（规则书正文不支持表格，请改用列表）`)
    }
    volume.chapters.push({ chapter, content })
    chapter = null
    chapterLines = []
  }

  for (const file of files) {
    const rel = `tools/rulebook/src/${file}`
    const lines = readFileSync(join(SRC_DIR, file), 'utf8').replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n').split('\n')
    for (let i = 0; i < lines.length; i += 1) {
      const line = lines[i]
      if (/^#\s/.test(line)) {
        flushChapter()
        if (volume && volume.chapters) {
          // 上一卷没有任何章 → 记问题
          if (volume.chapters.every((c) => !c.content.trim())) problems.push(`${volume.no} ${volume.title} 没有有效正文`)
        }
        const h = parseHeading(line, 1)
        volume = { ...h, chapters: [], file, line: i + 1 }
        volumes.push(volume)
        continue
      }
      if (/^##\s/.test(line)) {
        if (!volume) {
          problems.push(`${rel}:${i + 1} 章标题出现在任何卷之前`)
          continue
        }
        flushChapter()
        const h = parseHeading(line, 2)
        chapter = { ...h, file, line: i + 1 }
        chapterLines = []
        continue
      }
      if (/^(#\s|##\s)/.test(line)) {
        problems.push(`${rel}:${i + 1} 标题层级异常：${line}`)
        continue
      }
      if (/^#/.test(line) && !/^###/.test(line)) {
        problems.push(`${rel}:${i + 1} 只允许一/二/三级标题（# 卷 / ## 章 / ### 小节）：${line}`)
        continue
      }
      if (chapter) {
        chapterLines.push(line.replace(/\s+$/, ''))
      } else if (line.trim() && !/^#\s/.test(line)) {
        // 卷标题与第一章之间的说明文字：不允许（会让读者看到无归属的孤段）
        problems.push(`${rel}:${i + 1} 章标题之前出现无归属文本：${line.slice(0, 30)}`)
      }
    }
    flushChapter()
  }
  flushChapter()

  // 结尾检查：每卷至少一章
  for (const v of volumes) {
    if (v.chapters.length === 0) problems.push(`${v.no} ${v.title} 没有任何章`)
  }

  if (problems.length > 0) {
    fail('源文件校验未通过：\n  - ' + problems.join('\n  - '))
  }

  const out = {
    ...BOOK,
    volumes: volumes.map((v, vi) => ({
      ruleChapterId: `RB-${String(vi + 1).padStart(2, '0')}`,
      chapterNo: v.no,
      title: v.title,
      chapters: v.chapters.map((c, ci) => ({
        ruleChapterId: `RB-${String(vi + 1).padStart(2, '0')}-${String(ci + 1).padStart(2, '0')}`,
        chapterNo: c.chapter.no,
        title: c.chapter.title,
        content: c.content
      }))
    }))
  }
  return out
}

const book = parse()
const json = JSON.stringify(book, null, 2) + '\n'
const chapterCount = book.volumes.reduce((n, v) => n + v.chapters.length, 0)
const charCount = book.volumes.reduce((n, v) => n + v.chapters.reduce((m, c) => m + c.content.length, 0), 0)
const summary = `规则书 ${book.bookName}（${book.edition}）｜${book.volumes.length} 卷 / ${chapterCount} 章 / 正文 ${charCount} 字 / JSON ${json.length} 字节`

if (CHECK) {
  if (!existsSync(TARGET) || readFileSync(TARGET, 'utf8') !== json) {
    fail('rulebook.json 与 tools/rulebook/src 编译结果不一致，请运行 node tools/rulebook/build.mjs')
  }
  console.log(`[rulebook] check 通过：${summary}`)
} else {
  mkdirSync(dirname(TARGET), { recursive: true })
  writeFileSync(TARGET, json, 'utf8')
  console.log(`[rulebook] 已生成 ${TARGET}\n          ${summary}`)
}
