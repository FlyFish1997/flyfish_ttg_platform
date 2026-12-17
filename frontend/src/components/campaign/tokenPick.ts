/**
 * 3D 棋子的射线命中判定（纯函数，零渲染库依赖；`CampaignBoard3D.vue` 的 `firstTokenHit` 唯一实现）。
 *
 * ## 为什么单独一个模块
 *
 * 判定规则只有两条，但它们决定「点到的到底是哪一格」：
 * 1. 沿命中对象的父链向上找带 `campaignCharacterId` 的节点（棋子组）；
 * 2. **展示物不参与拾取**：带 `pickPassThrough` 标记的对象（名字 Sprite、头顶气泡 Sprite）直接跳过。
 *
 * 第 2 条是 2026-12-17 用户拍板修复的缺陷：悬浮时名字放大到 ×2，长名字会伸到相邻格上方，
 * 射线先碰到名字就把邻格当成点了这枚棋子，导致邻格选不中（移动选目标格、技能选释放点都会被抢）。
 * 抽成纯函数是为了能用普通对象写断言（不需要 three、不需要 WebGL）：
 * `frontend/src/components/campaign/tokenPick.test.mjs`。
 */

/** 命中对象需要的最小形状（three 的 `Object3D` 结构上满足它）。 */
export interface PickNode {
  userData: Record<string, unknown>
  parent?: PickNode | null
}

/** 射线命中的一项（只有 `object` 被用到）。 */
export interface PickHit {
  object: PickNode
  distance?: number
}

/** 名字 / 气泡等展示物的标记键：`userData[PICK_PASS_THROUGH] = true` 表示「不参与拾取」。 */
export const PICK_PASS_THROUGH = 'pickPassThrough'

/**
 * 从射线命中里取「第一个真正属于棋子的命中」，返回其 `campaignCharacterId`；没有则返回 null。
 *
 * @param hits 射线命中的对象列表（按距离由近到远；`intersectObjects` 的返回即此顺序）
 */
export function firstTokenHit(hits: readonly PickHit[]): string | null {
  for (const hit of hits) {
    if (hit.object.userData[PICK_PASS_THROUGH] === true) {
      continue
    }
    let node: PickNode | null | undefined = hit.object
    while (node && !node.userData.campaignCharacterId) {
      node = node.parent
    }
    const id = node?.userData.campaignCharacterId
    if (typeof id === 'string') {
      return id
    }
  }
  return null
}
