/**
 * 头顶对话气泡的文本折行（批次 147 / 契约 §139.3）。
 *
 * 为什么单独一个模块：2D（`CampaignBoardCanvas`）与 3D（`CampaignBoard3D`）两个渲染器
 * **都要**画同一个气泡，折行规则一旦各写一份，改阈值就要改两处、漏一处就会「同一个角色
 * 在两个渲染器里气泡形状不同」。这里只做纯文本计算，不碰 canvas / three.js，
 * 两个渲染器各自按返回值排版。
 *
 * 口径（用户 2026-12-03 追加要求）：**不截断**，显示全文；长句按固定字数折行，
 * 气泡高度随行数增长。按字数而不是按像素宽度折，是为了让两个渲染器（字体度量不同）
 * 折出同样的行数。
 */

/** 气泡每行最多排多少个字（两个渲染器共用这一个阈值）。 */
export const SPEECH_BUBBLE_MAX_LINE_CHARS = 16

/**
 * 把气泡文本折成若干行：先按显式换行拆段，每段再按字数上限硬切。
 *
 * 空文本返回 `['']`（调用方不必再判空——气泡框仍按一行画，视觉上是空泡，
 * 但真实链路里 `speechBubbleText` 为空时页面根本不会传 token 过来）。
 */
export function wrapSpeechBubbleText(
  text: string,
  maxLineChars: number = SPEECH_BUBBLE_MAX_LINE_CHARS
): string[] {
  const limit = Math.max(1, Math.floor(maxLineChars))
  const lines: string[] = []
  for (const paragraph of text.trim().split(/\r?\n/)) {
    if (paragraph === '') {
      continue
    }
    for (let index = 0; index < paragraph.length; index += limit) {
      lines.push(paragraph.slice(index, index + limit))
    }
  }
  return lines.length > 0 ? lines : ['']
}
