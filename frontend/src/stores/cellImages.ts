import { reactive } from 'vue'
import { mapCellTypeAssetApi } from '../api/endpoints'

/**
 * 地图格类型的**默认图片**缓存（批次 134 / D158）。
 *
 * ## 口径
 *
 * - 图片挂**格类型**（字典级、全图共用）：同一张地图里所有 `GRASS` 格共用一张草地纹理，
 *   与「这是第几行第几列」无关。所以这里缓存的是「码值 → 已解码图片」，不是「格子 → 图片」。
 * - 来源 = `GET /api/assets/defaults/cell-types`（匿名端点，返回 `{ "GRASS": "...png", ... }`）。
 *   前端**不 import 图片文件**、不自己拼文件名：文件名与码值的对应关系是后端的唯一解析实现。
 * - **一次拉取、全站复用**（与 `stores/dict.ts` 同一纪律）：三个渲染面
 *   （地图编辑器 / 战役桌面 2D / 战役桌面 3D）都只调 `load()`，它自己去做去重。
 *
 * ## 失败一律静默降级（本 store 最重要的约定）
 *
 * 图片只是「好看」：请求失败、某个码值没有图、图片 404 / 解码失败——`imageFor()` 返回
 * `undefined`，调用方就画字典色（`dict.color('MAP_CELL_TYPE', code)`）。
 * 这里**不抛异常、不弹提示、不阻塞渲染**，也**不用占位图**（占位图会在图上留下假地形）。
 *
 * ## 为什么图片对象不放进 `reactive`
 *
 * `imageFor()` 在 **canvas 逐格绘制**的热路径上（4 万格图每帧仍要按可见格取图）。
 * 把它放进 `reactive` 会让每次取图都过一遍 Proxy，白白增加每格开销；
 * 而「图片到货了要重画」这件事已经由 `state.revision` 表达（组件 `watch` 它 → `scheduleDraw`）。
 * 所以：**图片对象放普通 Map（不走响应式），只把「版本号 / 就绪标记 / 地址表」放进 reactive**。
 */
const state = reactive<{
  /** 码值 → 图片地址（`GET /api/assets/defaults/cell-types` 的 data，只保留非空字符串项）。 */
  urls: Record<string, string>
  /** 地址表已拿到（无论有没有图）。 */
  loaded: boolean
  /**
   * 所有图片都已「有结果」（成功或失败）。
   *
   * 只用来给界面写图例文案 / 决定是否值得再重画，**不能**用它决定「画不画图」：
   * 画不画始终只看 `imageFor()` 有没有返回图片。
   */
  ready: boolean
  /** 拉地址表失败的原因（只用于排查；界面不展示、不弹窗）。 */
  error: string | null
  /** 每次有图到货 / 地址表更新就 +1：组件的重绘 `watch` 就是它。 */
  revision: number
  /** 已成功解码的图片张数（图例 / 调试信息用）。 */
  available: number
}>({
  urls: {},
  loaded: false,
  ready: false,
  error: null,
  revision: 0,
  available: 0
})

/** 已解码图片：码值 → `HTMLImageElement`（普通 Map：见文件头「为什么不放进 reactive」）。 */
const images = new Map<string, HTMLImageElement>()

/** 在途的 `load()`（并发调用共享同一个 Promise，避免三个渲染面各拉一次）。 */
let inflight: Promise<void> | null = null

function touch(): void {
  state.revision += 1
}

/**
 * 预加载一张图。
 *
 * 成功 = `onload` 且 `naturalWidth > 0`（0 宽的是坏图，按失败处理）；
 * 失败什么都不做（`imageFor()` 查不到 → 调用方画字典色）。**永远 resolve**，不 reject：
 * 一张图挂掉不该让「等全部图片」的 `Promise.all` 变成整体失败。
 */
function loadOne(code: string, url: string): Promise<void> {
  return new Promise<void>((resolve) => {
    const img = new Image()
    // 顺手解码：不然第一次 drawImage 时会在主线程上同步解码（大图上会掉帧）
    img.decoding = 'async'
    img.onload = () => {
      if (img.naturalWidth > 0 && img.naturalHeight > 0) {
        images.set(code, img)
        state.available = images.size
        touch()
      }
      resolve()
    }
    img.onerror = () => {
      resolve()
    }
    img.src = url
  })
}

async function runLoad(): Promise<void> {
  try {
    const map = await mapCellTypeAssetApi.cellTypes()
    // 只认「码值 → 非空字符串」：后端返回 null / 空串 / 非字符串都按「没有这张图」处理
    const urls: Record<string, string> = {}
    for (const [code, url] of Object.entries(map ?? {})) {
      if (typeof url === 'string' && url.trim() !== '') {
        urls[code] = url
      }
    }
    state.urls = urls
    state.loaded = true
    state.error = null
    // 地址一到就 +1：3D 渲染层据此**先**建场景（它会自己用 TextureLoader 贴图），
    // 不必等这里把每张图都下载解码完。
    touch()
    const codes = Object.keys(urls)
    await Promise.all(codes.map((code) => loadOne(code, urls[code])))
  } catch (e) {
    // 端点是匿名公共素材：拿不到就是拿不到，界面照常按字典色渲染
    state.loaded = true
    state.error = e instanceof Error ? e.message : '格类型图片地址加载失败'
  } finally {
    state.ready = true
    touch()
    inflight = null
  }
}

/**
 * 拉一次地址表并把所有图片预加载进缓存。
 *
 * `force = true` 才重拉（默认已加载过就直接返回）；
 * 并发调用共享同一个在途 Promise，所以三个渲染面同时 `onMounted` 也只会有一次请求。
 */
function load(force = false): Promise<void> {
  if (inflight) {
    return inflight
  }
  if (state.loaded && !force) {
    return Promise.resolve()
  }
  const task = runLoad()
  inflight = task
  return task
}

/**
 * 码值 → **已解码的图片**；没有（未加载完 / 该码值无图 / 加载失败）→ `undefined`。
 *
 * 调用方拿到 `undefined` 时必须用字典色兜底，不要画占位图、不要留空。
 */
function imageFor(cellType: string | null | undefined): HTMLImageElement | undefined {
  if (!cellType) {
    return undefined
  }
  return images.get(cellType)
}

/** 码值 → 图片地址（`<img src>` / 图例色块 `background-image` 用）；没有就 `undefined`。 */
function urlFor(cellType: string | null | undefined): string | undefined {
  if (!cellType) {
    return undefined
  }
  return state.urls[cellType]
}

/** 地址表已拿到（不管有没有图）。组件的 `watch` 也可以直接盯 `state.revision`。 */
function loaded(): boolean {
  return state.loaded
}

/** 所有图片都已有结果（成功或失败）。**不代表**一定画得出图，画不画只看 `imageFor()`。 */
function ready(): boolean {
  return state.ready
}

export const cellImages = { state, load, imageFor, urlFor, loaded, ready }
