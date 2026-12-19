<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ApiError } from '../../api/client'
import { ruleBookApi } from '../../api/endpoints'
import type { RuleBookChapter, RuleBookSearchResult, RuleBookToc } from '../../api/types'
import { plainRuleSnippet, renderRuleMarkdown } from './ruleMarkdown'

/**
 * 业务规则书查询页（运营管理 → 业务规则书；仅店家 / 管理员，后端同权限）。
 *
 * 交互口径：
 * - 进入页面**先展示章节目录**（书名、版次、卷 → 章），不自动打开任何一章；
 * - 点击某一章 → 调 `GET /api/rule-book/chapters/{id}` 取正文，在右侧阅读；
 * - 模糊查询 → `GET /api/rule-book/search?q=`，结果列出命中章节与上下文片段，点结果打开该章正文；
 * - 正文是后端内置的 Markdown 子集，只经 {@link renderRuleMarkdown} 转义后渲染，不直接塞 HTML。
 */
const MAX_KEYWORD_LENGTH = 100

const toc = ref<RuleBookToc | null>(null)
const tocLoading = ref(false)
const tocError = ref('')

const keyword = ref('')
const searchResult = ref<RuleBookSearchResult | null>(null)
const searchLoading = ref(false)
const searchError = ref('')

const chapter = ref<RuleBookChapter | null>(null)
const chapterLoading = ref(false)
const chapterError = ref('')
const articleAnchor = ref<HTMLElement | null>(null)

interface FlatChapter {
  ruleChapterId: string
  chapterNo: string
  title: string
  volumeNo: string
  volumeTitle: string
}

/** 展平后的章节目录（阅读顺序），用于上一章 / 下一章。 */
const flatChapters = computed<FlatChapter[]>(() => {
  const out: FlatChapter[] = []
  for (const vol of toc.value?.volumes ?? []) {
    for (const ch of vol.chapters) {
      out.push({
        ruleChapterId: ch.ruleChapterId,
        chapterNo: ch.chapterNo,
        title: ch.title,
        volumeNo: vol.chapterNo,
        volumeTitle: vol.title
      })
    }
  }
  return out
})

const currentIndex = computed(() =>
  chapter.value ? flatChapters.value.findIndex((c) => c.ruleChapterId === chapter.value?.ruleChapterId) : -1
)
const prevChapter = computed(() => (currentIndex.value > 0 ? flatChapters.value[currentIndex.value - 1] : null))
const nextChapter = computed(() =>
  currentIndex.value >= 0 && currentIndex.value < flatChapters.value.length - 1
    ? flatChapters.value[currentIndex.value + 1]
    : null
)

function hintOf(code: number): string {
  switch (code) {
    case 40300:
      return '需要店家（或管理员）账号才能查阅业务规则书'
    case 40434:
      return '这一章不存在，目录可能已更新，请刷新页面后再试'
    case 40000:
      return '查询关键词不能超过 100 个字符'
    default:
      return ''
  }
}

function errText(e: unknown): string {
  if (e instanceof ApiError) {
    const hint = hintOf(e.code)
    return `${e.message}（错误码 ${e.code}）${hint ? '，' + hint : ''}`
  }
  return e instanceof Error ? e.message : '操作失败，请稍后再试'
}

async function loadToc(): Promise<void> {
  tocLoading.value = true
  tocError.value = ''
  try {
    toc.value = await ruleBookApi.toc()
  } catch (e) {
    toc.value = null
    tocError.value = errText(e)
  } finally {
    tocLoading.value = false
  }
}

async function openChapter(chapterId: string): Promise<void> {
  if (chapterLoading.value) {
    return
  }
  chapterLoading.value = true
  chapterError.value = ''
  try {
    chapter.value = await ruleBookApi.chapter(chapterId)
    await nextTick()
    articleAnchor.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  } catch (e) {
    chapter.value = null
    chapterError.value = errText(e)
  } finally {
    chapterLoading.value = false
  }
}

async function doSearch(): Promise<void> {
  const q = keyword.value.trim()
  if (!q) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  if (q.length > MAX_KEYWORD_LENGTH) {
    ElMessage.warning(`查询关键词不能超过 ${MAX_KEYWORD_LENGTH} 个字符`)
    return
  }
  searchLoading.value = true
  searchError.value = ''
  try {
    searchResult.value = await ruleBookApi.search(q)
  } catch (e) {
    searchResult.value = null
    searchError.value = errText(e)
  } finally {
    searchLoading.value = false
  }
}

function clearSearch(): void {
  keyword.value = ''
  searchResult.value = null
  searchError.value = ''
}

interface Seg {
  text: string
  hit: boolean
}

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

/** 把片段里命中关键词的部分切成可高亮的段（大小写不敏感，不区分全半角以外的写法）。 */
function highlight(text: string, terms: string[]): Seg[] {
  const usable = terms.filter((t) => t.length > 0)
  if (!text || usable.length === 0) {
    return [{ text, hit: false }]
  }
  const sorted = [...usable].sort((a, b) => b.length - a.length).map(escapeRegExp)
  const re = new RegExp(`(${sorted.join('|')})`, 'gi')
  const parts = text.split(re)
  const lowered = usable.map((t) => t.toLowerCase())
  return parts
    .filter((p) => p.length > 0)
    .map((p) => ({ text: p, hit: lowered.includes(p.toLowerCase()) }))
}

onMounted(() => {
  void loadToc()
})
</script>

<template>
  <div class="rulebook-page" data-testid="rulebook-page">
    <header class="rb-hero">
      <div class="rb-hero-main">
        <div class="rb-eyebrow">运营管理 · 规则手册</div>
        <h1 class="rb-book-title" data-testid="rulebook-title">{{ toc?.bookName ?? '业务规则书' }}</h1>
        <p class="rb-book-desc" data-testid="rulebook-desc">
          {{ toc?.bookDesc ?? '把现行有效的业务规则整理成册：按卷分章，先查目录，再读正文。' }}
        </p>
        <div class="rb-meta">
          <span v-if="toc?.edition" class="rb-edition" data-testid="rulebook-edition">现行版本：{{ toc.edition }}</span>
          <span v-if="toc" class="rb-meta-count">全书 {{ toc.volumes.length }} 卷 · {{ toc.chapterCount }} 章</span>
        </div>
      </div>
      <div class="rb-search">
        <div class="rb-search-box">
          <input
            v-model="keyword"
            class="rb-search-input"
            data-testid="rulebook-search-input"
            type="search"
            maxlength="200"
            placeholder="输入关键词，模糊查询规则内容"
            aria-label="搜索业务规则"
            @keyup.enter="doSearch"
          />
          <button
            type="button"
            class="rb-search-btn"
            data-testid="rulebook-search-button"
            :disabled="searchLoading"
            @click="doSearch"
          >
            {{ searchLoading ? '搜索中…' : '搜索' }}
          </button>
          <button
            v-if="searchResult || searchError"
            type="button"
            class="rb-clear-btn"
            data-testid="rulebook-search-clear"
            @click="clearSearch"
          >
            清空
          </button>
        </div>
        <p class="rb-search-hint">支持模糊查询：输入词语的一部分即可；多个关键词用空格分隔，需同时出现。</p>
      </div>
    </header>

    <div v-if="tocError" class="rb-toc-failed">
      <el-alert type="error" :title="'规则书目录加载失败：' + tocError" :closable="false" show-icon />
      <button type="button" class="rb-retry-btn" data-testid="rulebook-retry" @click="loadToc">重新加载</button>
    </div>

    <div v-else class="rb-layout">
      <aside class="rb-aside">
        <!-- 搜索结果态 -->
        <template v-if="searchResult || searchError">
          <div class="rb-aside-head">
            <span class="rb-aside-title">搜索结果</span>
            <span v-if="searchResult" class="rb-count" data-testid="rulebook-search-total">共 {{ searchResult.total }} 条</span>
          </div>
          <template v-if="searchResult">
            <p class="rb-search-echo">关键词：<strong>{{ searchResult.keyword }}</strong></p>
            <div v-if="searchResult.hits.length === 0" class="rb-empty" data-testid="rulebook-search-empty">
              <p class="rb-empty-title">没有找到相关章节</p>
              <p class="rb-empty-sub">试试更短的关键词，或换一种说法；也可清空搜索回到目录。</p>
            </div>
            <ul v-else class="rb-hits" data-testid="rulebook-search-results">
              <li v-for="hit in searchResult.hits" :key="hit.ruleChapterId">
                <button
                  type="button"
                  class="rb-hit"
                  :class="{ active: chapter?.ruleChapterId === hit.ruleChapterId }"
                  data-testid="rulebook-search-hit"
                  :data-chapter-id="hit.ruleChapterId"
                  @click="openChapter(hit.ruleChapterId)"
                >
                  <span class="rb-hit-loc">
                    <span class="rb-hit-volume">{{ hit.volumeNo }} {{ hit.volumeTitle }}</span>
                    <span class="rb-hit-no">{{ hit.chapterNo }}</span>
                    <span v-if="hit.matchedInTitle" class="rb-hit-badge">标题命中</span>
                  </span>
                  <span class="rb-hit-title">{{ hit.title }}</span>
                  <span class="rb-hit-snippet"><template
                      v-for="(seg, i) in highlight(plainRuleSnippet(hit.snippet), searchResult.terms)"
                      :key="i"
                    ><mark v-if="seg.hit">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template></template></span>
                </button>
              </li>
            </ul>
          </template>
          <div v-else class="rb-empty">
            <p class="rb-empty-title">查询没有完成</p>
            <p class="rb-empty-sub">可以调整关键词后再次搜索，或清空搜索回到目录。</p>
          </div>
        </template>

        <!-- 目录态（初始展示） -->
        <template v-else>
          <div class="rb-aside-head">
            <span class="rb-aside-title">目录</span>
            <span class="rb-count">{{ toc?.chapterCount ?? 0 }} 章</span>
          </div>
          <div v-if="tocLoading" class="rb-toc-loading">正在翻到目录…</div>
          <nav v-else class="rb-toc" data-testid="rulebook-toc" aria-label="规则书目录">
            <section
              v-for="(vol, vi) in toc?.volumes ?? []"
              :key="vol.ruleChapterId"
              class="rb-volume"
              data-testid="rulebook-volume"
              :data-volume-id="vol.ruleChapterId"
            >
              <h2 class="rb-volume-title">
                <span class="rb-volume-index">{{ String(vi + 1).padStart(2, '0') }}</span>
                <span>{{ vol.chapterNo }} {{ vol.title }}</span>
              </h2>
              <ul class="rb-chapters">
                <li v-for="ch in vol.chapters" :key="ch.ruleChapterId">
                  <button
                    type="button"
                    class="rb-chapter-link"
                    :class="{ active: chapter?.ruleChapterId === ch.ruleChapterId }"
                    data-testid="rulebook-chapter-link"
                    :data-chapter-id="ch.ruleChapterId"
                    @click="openChapter(ch.ruleChapterId)"
                  >
                    <span class="rb-chapter-no">{{ ch.chapterNo }}</span>
                    <span class="rb-chapter-name">{{ ch.title }}</span>
                  </button>
                </li>
              </ul>
            </section>
          </nav>
        </template>
      </aside>

      <main class="rb-main">
        <div ref="articleAnchor" class="rb-anchor"></div>
        <div v-if="searchError" class="rb-search-failed">
          <el-alert type="error" :title="'查询失败：' + searchError" :closable="false" show-icon />
        </div>

        <div v-if="chapterLoading" class="rb-reading-card rb-state" data-testid="rulebook-loading">
          正在打开章节…
        </div>
        <el-alert
          v-else-if="chapterError"
          class="rb-chapter-error"
          type="error"
          :title="'章节加载失败：' + chapterError"
          :closable="false"
          show-icon
        />
        <article v-else-if="chapter" class="rb-reading-card" data-testid="rulebook-article">
          <div class="rb-crumb">
            <span>{{ chapter.volumeNo }} {{ chapter.volumeTitle }}</span>
            <span class="rb-crumb-sep">/</span>
            <span>{{ chapter.chapterNo }}</span>
          </div>
          <h2 class="rb-article-title" data-testid="rulebook-article-title">{{ chapter.title }}</h2>
          <div class="rb-article-rule"></div>
          <div class="rb-content" data-testid="rulebook-article-content" v-html="renderRuleMarkdown(chapter.content)"></div>
          <footer class="rb-pager">
            <button
              type="button"
              class="rb-page-btn"
              data-testid="rulebook-prev"
              :disabled="!prevChapter"
              @click="prevChapter && openChapter(prevChapter.ruleChapterId)"
            >
              <span class="rb-page-dir">← 上一章</span>
              <span v-if="prevChapter" class="rb-page-name">{{ prevChapter.chapterNo }} {{ prevChapter.title }}</span>
            </button>
            <button
              type="button"
              class="rb-page-btn rb-page-next"
              data-testid="rulebook-next"
              :disabled="!nextChapter"
              @click="nextChapter && openChapter(nextChapter.ruleChapterId)"
            >
              <span class="rb-page-dir">下一章 →</span>
              <span v-if="nextChapter" class="rb-page-name">{{ nextChapter.chapterNo }} {{ nextChapter.title }}</span>
            </button>
          </footer>
        </article>

        <div v-else class="rb-reading-card rb-welcome" data-testid="rulebook-welcome">
          <div class="rb-welcome-seal">规</div>
          <h2 class="rb-welcome-title">从目录开始阅读</h2>
          <p class="rb-welcome-text">
            左侧是《{{ toc?.bookName ?? '业务规则书' }}》的章节目录。点击任意章节，这里会展示该章的具体内容；也可以按「上一章 / 下一章」顺序翻阅。
          </p>
          <p class="rb-welcome-tip">
            想快速找到某条规则，可以在上方输入关键词做模糊查询。查询结果会列出命中的章节与上下文片段，点开即可阅读整章。
          </p>
        </div>
      </main>
    </div>
  </div>
</template>

<style scoped>
.rulebook-page {
  --ink: #2c2318;
  --ink-soft: #5c4d3a;
  --muted: #8a7962;
  --paper: #fbf6ea;
  --paper-card: #fffdf8;
  --line: #e7dbc4;
  --line-strong: #d8c5a4;
  --accent: #9a5a23;
  --accent-deep: #77431a;
  --accent-wash: #f3e6cf;
  color: var(--ink);
  max-width: 1320px;
  margin: 0 auto;
  padding: 4px 4px 48px;
  font-family: 'Noto Sans SC', 'PingFang SC', 'Microsoft YaHei', sans-serif;
}

/* ---------- 书籍题头 ---------- */
.rb-hero {
  position: relative;
  overflow: hidden;
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 20px 32px;
  padding: 26px 30px 24px;
  border-radius: 18px;
  color: #f9f0de;
  background: linear-gradient(135deg, #2b2116 0%, #463322 55%, #6d4b2a 100%);
  box-shadow: 0 14px 34px rgba(43, 33, 22, 0.24);
}
.rb-hero::after {
  content: '规';
  position: absolute;
  right: -12px;
  top: -46px;
  font: 700 200px/1 Georgia, 'Songti SC', 'Noto Serif SC', serif;
  color: rgba(255, 248, 233, 0.05);
  pointer-events: none;
  user-select: none;
}
.rb-hero-main {
  position: relative;
  z-index: 1;
  max-width: 660px;
}
.rb-eyebrow {
  margin-bottom: 8px;
  font-size: 12px;
  letter-spacing: 0.22em;
  color: #d9b88a;
}
.rb-book-title {
  margin: 0 0 8px;
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 32px;
  font-weight: 700;
  line-height: 1.25;
  letter-spacing: 0.05em;
  color: #fff8ea;
}
.rb-book-desc {
  margin: 0 0 12px;
  font-size: 14px;
  line-height: 1.75;
  color: #ecdfc8;
}
.rb-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
  font-size: 12.5px;
  color: #d9c6a5;
}
.rb-edition {
  padding: 3px 10px;
  border: 1px solid rgba(217, 184, 138, 0.55);
  border-radius: 999px;
  color: #f3d9ae;
  background: rgba(255, 248, 233, 0.06);
}

/* ---------- 搜索 ---------- */
.rb-search {
  position: relative;
  z-index: 1;
  flex: 1 1 360px;
  max-width: 470px;
  min-width: 260px;
}
.rb-search-box {
  display: flex;
  align-items: stretch;
  gap: 8px;
  padding: 6px;
  border-radius: 14px;
  background: rgba(255, 250, 240, 0.12);
  border: 1px solid rgba(217, 184, 138, 0.4);
  backdrop-filter: blur(4px);
}
.rb-search-input {
  flex: 1 1 auto;
  min-width: 0;
  height: 38px;
  padding: 0 12px;
  border: 0;
  border-radius: 10px;
  outline: none;
  background: #fffaf0;
  color: #2c2318;
  font-size: 14px;
  font-family: inherit;
}
.rb-search-input::placeholder {
  color: #a3927a;
}
.rb-search-input:focus-visible {
  box-shadow: 0 0 0 3px rgba(243, 217, 174, 0.55);
}
.rb-search-btn,
.rb-clear-btn {
  height: 38px;
  padding: 0 16px;
  border-radius: 10px;
  border: 0;
  font-size: 14px;
  font-weight: 600;
  font-family: inherit;
  cursor: pointer;
  white-space: nowrap;
  transition: background-color 0.15s ease, color 0.15s ease;
}
.rb-search-btn {
  background: #e2b06a;
  color: #34200e;
}
.rb-search-btn:hover:not(:disabled) {
  background: #efc17e;
}
.rb-search-btn:disabled {
  opacity: 0.65;
  cursor: default;
}
.rb-clear-btn {
  background: transparent;
  color: #f3d9ae;
  border: 1px solid rgba(217, 184, 138, 0.5);
}
.rb-clear-btn:hover {
  background: rgba(255, 248, 233, 0.12);
}
.rb-search-btn:focus-visible,
.rb-clear-btn:focus-visible {
  outline: 2px solid #ffe1ad;
  outline-offset: 2px;
}
.rb-search-hint {
  margin: 8px 4px 0;
  font-size: 12px;
  line-height: 1.6;
  color: #cdb693;
}

/* ---------- 布局 ---------- */
.rb-layout {
  display: grid;
  grid-template-columns: 312px minmax(0, 1fr);
  gap: 20px;
  align-items: start;
  margin-top: 20px;
}
.rb-toc-failed {
  margin-top: 20px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 12px;
}
.rb-retry-btn {
  padding: 8px 18px;
  border: 1px solid var(--line-strong);
  border-radius: 10px;
  background: var(--paper-card);
  color: var(--ink);
  cursor: pointer;
  font-family: inherit;
}

/* ---------- 侧栏目录 / 结果 ---------- */
.rb-aside {
  position: sticky;
  top: 12px;
  max-height: calc(100vh - 24px);
  overflow-y: auto;
  padding: 16px 12px 14px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.65), rgba(255, 255, 255, 0)),
    var(--paper);
  box-shadow: 0 6px 20px rgba(72, 54, 30, 0.07);
  scrollbar-width: thin;
  scrollbar-color: var(--line-strong) transparent;
}
.rb-aside-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 2px 8px 10px;
  border-bottom: 1px solid var(--line);
  margin-bottom: 8px;
}
.rb-aside-title {
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 18px;
  font-weight: 700;
  letter-spacing: 0.08em;
  color: var(--ink);
}
.rb-count {
  font-size: 12.5px;
  color: var(--muted);
}
.rb-toc-loading,
.rb-empty {
  padding: 22px 8px;
  text-align: center;
  color: var(--muted);
  font-size: 13px;
  line-height: 1.7;
}
.rb-empty-title {
  margin: 0 0 6px;
  font-weight: 600;
  color: var(--ink-soft);
}
.rb-empty-sub {
  margin: 0;
}
.rb-volume {
  margin-top: 10px;
}
.rb-volume:first-child {
  margin-top: 2px;
}
.rb-volume-title {
  display: flex;
  align-items: center;
  gap: 9px;
  margin: 0;
  padding: 8px 8px 6px;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.4;
  color: var(--ink);
  letter-spacing: 0.02em;
}
.rb-volume-index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 26px;
  height: 22px;
  padding: 0 5px;
  border-radius: 6px;
  background: var(--accent-wash);
  color: var(--accent-deep);
  font-family: Georgia, 'Times New Roman', serif;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.04em;
}
.rb-chapters {
  list-style: none;
  margin: 0;
  padding: 0 0 0 2px;
}
.rb-chapter-link {
  display: flex;
  align-items: baseline;
  gap: 10px;
  width: 100%;
  padding: 8px 10px 8px 12px;
  border: 0;
  border-left: 3px solid transparent;
  border-radius: 0 8px 8px 0;
  background: transparent;
  color: var(--ink-soft);
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.5;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.14s ease, color 0.14s ease, border-color 0.14s ease;
}
.rb-chapter-link:hover {
  background: rgba(154, 90, 35, 0.08);
  color: var(--ink);
}
.rb-chapter-link.active {
  background: var(--accent-wash);
  border-left-color: var(--accent);
  color: var(--accent-deep);
  font-weight: 600;
}
.rb-chapter-link:focus-visible,
.rb-hit:focus-visible,
.rb-page-btn:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}
.rb-chapter-no {
  flex: 0 0 auto;
  font-size: 12px;
  color: var(--muted);
  letter-spacing: 0.02em;
}
.rb-chapter-link.active .rb-chapter-no {
  color: var(--accent);
}
.rb-chapter-name {
  flex: 1 1 auto;
  min-width: 0;
}

/* ---------- 搜索结果 ---------- */
.rb-search-echo {
  margin: 4px 8px 10px;
  font-size: 12.5px;
  color: var(--muted);
  word-break: break-word;
}
.rb-search-echo strong {
  color: var(--ink);
}
.rb-hits {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rb-hit {
  display: flex;
  flex-direction: column;
  gap: 5px;
  width: 100%;
  padding: 11px 12px;
  border: 1px solid transparent;
  border-radius: 12px;
  background: rgba(255, 253, 248, 0.72);
  text-align: left;
  font-family: inherit;
  color: var(--ink);
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}
.rb-hit:hover {
  border-color: var(--line-strong);
  background: var(--paper-card);
}
.rb-hit.active {
  border-color: var(--accent);
  background: #fff8ea;
  box-shadow: 0 0 0 1px var(--accent) inset;
}
.rb-hit-loc {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 6px;
  font-size: 11.5px;
  color: var(--muted);
  line-height: 1.5;
}
.rb-hit-no {
  color: var(--accent);
  font-weight: 600;
}
.rb-hit-badge {
  padding: 1px 6px;
  border-radius: 999px;
  background: #f5e2bf;
  color: #7a4a16;
  font-size: 11px;
  line-height: 1.5;
}
.rb-hit-title {
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.rb-hit-snippet {
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--ink-soft);
  word-break: break-word;
}
.rb-hit-snippet mark {
  padding: 0 1px;
  border-radius: 2px;
  background: #ffe08f;
  color: #3a2608;
}

/* ---------- 右侧阅读区 ---------- */
.rb-main {
  min-width: 0;
}
.rb-anchor {
  scroll-margin-top: 12px;
}
.rb-search-failed,
.rb-chapter-error {
  margin-bottom: 14px;
}
.rb-reading-card {
  min-height: 520px;
  padding: 34px 46px 30px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.8), rgba(255, 255, 255, 0)),
    var(--paper-card);
  box-shadow: 0 8px 26px rgba(72, 54, 30, 0.08);
}
.rb-state {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--muted);
  font-size: 14px;
  letter-spacing: 0.06em;
}
.rb-crumb {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
  font-size: 12.5px;
  letter-spacing: 0.04em;
  color: var(--muted);
}
.rb-crumb-sep {
  color: var(--line-strong);
}
.rb-article-title {
  margin: 0 0 16px;
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 30px;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: 0.03em;
  color: var(--ink);
}
.rb-article-rule {
  width: 56px;
  height: 3px;
  margin-bottom: 22px;
  border-radius: 3px;
  background: linear-gradient(90deg, var(--accent), #d9a55e);
}

.rb-content {
  font-size: 15px;
  line-height: 1.95;
  color: #362b1e;
  word-break: break-word;
}
.rb-content :deep(h3) {
  margin: 26px 0 10px;
  padding-left: 11px;
  border-left: 3px solid var(--accent);
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 19px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.rb-content :deep(h3:first-child) {
  margin-top: 0;
}
.rb-content :deep(h4) {
  margin: 18px 0 6px;
  font-size: 16px;
  font-weight: 700;
  color: var(--ink);
}
.rb-content :deep(p) {
  margin: 10px 0;
}
.rb-content :deep(ul),
.rb-content :deep(ol) {
  margin: 10px 0;
  padding-left: 1.45em;
}
.rb-content :deep(li) {
  margin: 6px 0;
  padding-left: 2px;
}
.rb-content :deep(li::marker) {
  color: var(--accent);
  font-weight: 600;
}
.rb-content :deep(strong) {
  color: #4a2f10;
  font-weight: 700;
}
.rb-content :deep(code) {
  padding: 1px 6px;
  border-radius: 5px;
  background: #f3ead9;
  color: #6e3d12;
  font-family: Consolas, 'SFMono-Regular', Menlo, monospace;
  font-size: 0.92em;
}
.rb-content :deep(blockquote) {
  margin: 14px 0;
  padding: 10px 16px;
  border-left: 3px solid #d9a55e;
  border-radius: 0 10px 10px 0;
  background: #faf2e2;
  color: var(--ink-soft);
}
.rb-content :deep(blockquote p) {
  margin: 4px 0;
}

.rb-pager {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-top: 34px;
  padding-top: 18px;
  border-top: 1px dashed var(--line-strong);
}
.rb-page-btn {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
  max-width: 46%;
  padding: 10px 14px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: var(--paper);
  color: var(--ink);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}
.rb-page-btn:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: #f6ead4;
}
.rb-page-btn:disabled {
  opacity: 0.38;
  cursor: default;
}
.rb-page-next {
  align-items: flex-end;
  text-align: right;
  margin-left: auto;
}
.rb-page-dir {
  font-size: 13px;
  font-weight: 600;
  color: var(--accent-deep);
}
.rb-page-name {
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--muted);
}

/* ---------- 初始欢迎 ---------- */
.rb-welcome {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 56px 48px;
  background:
    radial-gradient(circle at 50% 0%, rgba(226, 176, 106, 0.12), transparent 62%),
    var(--paper-card);
}
.rb-welcome-seal {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 62px;
  height: 62px;
  margin-bottom: 18px;
  border: 2px solid #b9793f;
  border-radius: 14px;
  color: #9a5a23;
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 30px;
  font-weight: 700;
  letter-spacing: 0.02em;
  background: #fbf0dc;
  box-shadow: 0 4px 0 rgba(185, 121, 63, 0.18);
}
.rb-welcome-title {
  margin: 0 0 12px;
  font-family: Georgia, 'Noto Serif SC', 'Songti SC', serif;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: 0.05em;
  color: var(--ink);
}
.rb-welcome-text {
  max-width: 520px;
  margin: 0 0 10px;
  font-size: 14px;
  line-height: 1.9;
  color: var(--ink-soft);
}
.rb-welcome-tip {
  max-width: 520px;
  margin: 0;
  padding: 10px 16px;
  border-radius: 10px;
  background: #f8eeda;
  font-size: 13px;
  line-height: 1.8;
  color: #7a5a35;
}

@media (max-width: 960px) {
  .rb-layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .rb-aside {
    position: static;
    max-height: 360px;
  }
  .rb-reading-card {
    padding: 26px 22px 24px;
    min-height: 320px;
  }
  .rb-book-title {
    font-size: 27px;
  }
  .rb-welcome {
    padding: 36px 22px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .rb-search-btn,
  .rb-clear-btn,
  .rb-chapter-link,
  .rb-hit,
  .rb-page-btn {
    transition: none;
  }
}
</style>
