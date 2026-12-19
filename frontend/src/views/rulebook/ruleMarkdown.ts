/**
 * 规则书正文的 Markdown 子集渲染（纯函数，无第三方依赖、不产生 `v-html` 未转义内容）。
 *
 * 正文只来自后端内置的《业务规则书》种子，但仍先做 HTML 转义再套标签——即使某段正文里
 * 出现 `<script>` 之类字符也只当普通文字显示。
 *
 * 支持：`### 小节` / `#### 小标题`、`- ` 或 `* ` 无序列表、`1. ` 有序列表、`> ` 引用、
 * 普通段落、`**加粗**`、行内 `代码`。不支持表格、图片、链接、HTML。
 */
export function escapeRuleHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/** 行内格式：先转义，再把 `**加粗**` 与反引号代码换成标签。 */
export function inlineRuleText(text: string): string {
  return escapeRuleHtml(text)
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/`([^`]+)`/g, '<code>$1</code>')
}

/**
 * 查询结果的上下文片段来自数据库里的原始 Markdown 正文；展示前去掉标记符（加粗、行内代码、
 * 行首列表符与小标题井号），只留下可读文字。仅用于纯文本片段，不用于正文渲染。
 */
export function plainRuleSnippet(text: string | null | undefined): string {
  return String(text ?? '')
    .replace(/\*\*/g, '')
    .replace(/`/g, '')
    .replace(/(^|\n)\s{0,3}#{1,6}\s+/g, '$1')
    .replace(/(^|\n)\s*[-*]\s+/g, '$1')
    .trim()
}

export function renderRuleMarkdown(source: string | null | undefined): string {
  const lines = String(source ?? '')
    .replace(/\r\n?/g, '\n')
    .split('\n')
  const out: string[] = []
  let list: 'ul' | 'ol' | null = null
  let quoteOpen = false

  const closeList = (): void => {
    if (list) {
      out.push(`</${list}>`)
      list = null
    }
  }
  const closeQuote = (): void => {
    if (quoteOpen) {
      out.push('</blockquote>')
      quoteOpen = false
    }
  }

  for (const raw of lines) {
    const line = raw.trim()
    if (!line) {
      closeList()
      closeQuote()
      continue
    }
    const heading = /^(#{3,4})\s+(.+)$/.exec(line)
    if (heading) {
      closeList()
      closeQuote()
      const tag = heading[1].length === 3 ? 'h3' : 'h4'
      out.push(`<${tag}>${inlineRuleText(heading[2].trim())}</${tag}>`)
      continue
    }
    const unordered = /^[-*]\s+(.+)$/.exec(line)
    if (unordered) {
      closeQuote()
      if (list !== 'ul') {
        closeList()
        out.push('<ul>')
        list = 'ul'
      }
      out.push(`<li>${inlineRuleText(unordered[1])}</li>`)
      continue
    }
    const ordered = /^\d+[.)]\s+(.+)$/.exec(line)
    if (ordered) {
      closeQuote()
      if (list !== 'ol') {
        closeList()
        out.push('<ol>')
        list = 'ol'
      }
      out.push(`<li>${inlineRuleText(ordered[1])}</li>`)
      continue
    }
    const quoted = /^>\s?(.*)$/.exec(line)
    if (quoted) {
      closeList()
      if (!quoteOpen) {
        out.push('<blockquote>')
        quoteOpen = true
      }
      out.push(`<p>${inlineRuleText(quoted[1])}</p>`)
      continue
    }
    closeList()
    closeQuote()
    out.push(`<p>${inlineRuleText(line)}</p>`)
  }
  closeList()
  closeQuote()
  return out.join('\n')
}
