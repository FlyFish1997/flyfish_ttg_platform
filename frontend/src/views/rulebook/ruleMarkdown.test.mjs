/**
 * `ruleMarkdown.ts` 纯函数断言（规则书正文渲染）。
 * 运行：node --test --test-isolation=none frontend/src/views/rulebook/ruleMarkdown.test.mjs
 */
import test from 'node:test'
import assert from 'node:assert/strict'
import { escapeRuleHtml, inlineRuleText, plainRuleSnippet, renderRuleMarkdown } from './ruleMarkdown.ts'

test('小节标题：### → h3，#### → h4', () => {
  assert.equal(renderRuleMarkdown('### 一、范围\n\n#### 细节'), '<h3>一、范围</h3>\n<h4>细节</h4>')
})

test('无序列表按连续行分组，遇到段落关闭列表', () => {
  const html = renderRuleMarkdown('- 第一条\n- **第二条**\n\n普通段落\n\n- 新列表')
  assert.equal(
    html,
    '<ul>\n<li>第一条</li>\n<li><strong>第二条</strong></li>\n</ul>\n<p>普通段落</p>\n<ul>\n<li>新列表</li>\n</ul>'
  )
})

test('有序列表：1. 与 1) 都识别，转成 ol/li', () => {
  assert.equal(renderRuleMarkdown('1. 甲\n2. 乙'), '<ol>\n<li>甲</li>\n<li>乙</li>\n</ol>')
})

test('行内代码与加粗，代码里的 * 不再被当成加粗', () => {
  assert.equal(inlineRuleText('用 `a*b` 与 **加粗** 说明'), '用 <code>a*b</code> 与 <strong>加粗</strong> 说明')
})

test('引用块合并成 blockquote', () => {
  assert.equal(renderRuleMarkdown('> 第一行\n> 第二行'), '<blockquote>\n<p>第一行</p>\n<p>第二行</p>\n</blockquote>')
})

test('HTML 一律转义：正文里写 script 不会变成标签', () => {
  assert.equal(escapeRuleHtml('<script>alert("x")</script>'), '&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;')
  const html = renderRuleMarkdown('**<img src=x onerror=alert(1)>**')
  assert.ok(!html.includes('<img'))
  assert.ok(html.includes('&lt;img'))
})

test('空正文与 null 返回空串；未知标记原样显示为文字', () => {
  assert.equal(renderRuleMarkdown(''), '')
  assert.equal(renderRuleMarkdown(null), '')
  assert.equal(renderRuleMarkdown('| a | b |'), '<p>| a | b |</p>')
})

test('CRLF 与多余空行被归一化', () => {
  assert.equal(renderRuleMarkdown('段落一\r\n\r\n\r\n段落二'), '<p>段落一</p>\n<p>段落二</p>')
})

test('查询结果片段去掉 Markdown 标记：加粗、代码、列表符、小标题井号', () => {
  assert.equal(plainRuleSnippet('- **剧本**：用 `1d20` 判定\n### 小节\n- 条目'), '剧本：用 1d20 判定\n小节\n条目')
  assert.equal(plainRuleSnippet(null), '')
  assert.equal(plainRuleSnippet('…普通片段…'), '…普通片段…')
})
