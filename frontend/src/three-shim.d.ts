/**
 * `three` 的最小类型声明（契约 §56.2）。
 *
 * ## 为什么自己写而不装 `@types/three`
 *
 * 1. **体积**：`@types/three` 本身是几 MB 的 d.ts 集合，只为一个渲染层引进来不值；
 * 2. **本机装不上**：实测 `pnpm add` 在 `frontend/node_modules` 建符号链接会被拒
 *    （`ERR_PNPM_PACKAGE_MANAGER_SYMLINK_FAILED` / os error 5），three 本身是靠
 *    `mklink /J` 手工接上的；再装一个包会重复踩同一个坑。
 *
 * ## 覆盖面
 *
 * **只声明本仓库真正用到的那一小撮 API**（`WebGLRenderer` / `Scene` / `PerspectiveCamera` /
 * `InstancedMesh` / `Raycaster` / 各类 `Mesh` 与几何体 / 材质 / `Sprite`）。
 * 刻意写成宽松签名：这些声明的目的是让 `vue-tsc --noEmit` 通过、并让拼错的成员名报错，
 * 不是复刻 three 的完整类型系统。用不到的 API 不要往这里加——加一个就要维护一个。
 *
 * 升级 three 版本时：如果新版本自带类型（`three@>=0.16x` 的某些发行版带 `types` 字段），
 * 删掉本文件并重新跑 `vue-tsc` 即可。
 */
declare module 'three' {
  export class Vector2 {
    constructor(x?: number, y?: number)
    x: number
    y: number
    set(x: number, y: number): this
  }

  export class Color {
    constructor(color?: number | string)
    setHex(hex: number): this
  }

  export class Object3D {
    /** 对象名（`getObjectByName` 用；d20 骰子给骰身 / 棱线命名，结果分支按名取用）。 */
    name: string
    position: { set(x: number, y: number, z: number): void; x: number; y: number; z: number }
    rotation: { set(x: number, y: number, z: number): void; x: number; y: number; z: number }
    quaternion: Quaternion
    scale: { set(x: number, y: number, z: number): void; setScalar(value: number): void }
    visible: boolean
    parent: Object3D | null
    userData: Record<string, unknown>
    children: Object3D[]
    add(...objects: Object3D[]): this
    remove(...objects: Object3D[]): this
    clear(): this
    traverse(callback: (object: Object3D) => void): void
    /** 本地变换矩阵（`updateMatrix()` 之后由 `InstancedMesh.setMatrixAt` 取用）。 */
    matrix: unknown
    updateMatrix(): void
    getWorldPosition(target: Vector3): Vector3
    /** 按名字找子节点（d20 结果动画用）。 */
    getObjectByName(name: string): Object3D | undefined
    /**
     * 让物体朝向**世界坐标**里的一个点（追加：立绘平面每次渲染前 `lookAt(camera.position）`）。
     *
     * 注意 three 的这个方法按**世界坐标**算，即使物体是某个 Group 的子节点也成立——
     * 它内部会先取世界位置、再把结果转换回父空间的四元数。
     */
    lookAt(x: number, y: number, z: number): void
  }

  export class Vector3 {
    constructor(x?: number, y?: number, z?: number)
    x: number
    y: number
    z: number
    set(x: number, y: number, z: number): this
    copy(v: Vector3): this
    applyAxisAngle(axis: Vector3, angle: number): this
    applyQuaternion(q: Quaternion): this
    normalize(): this
    dot(v: Vector3): number
    length(): number
    /** 世界坐标 → NDC（相机矩阵须已更新；只在 `renderer.render` 之后调用）。 */
    project(camera: PerspectiveCamera): this
  }

  export class Quaternion {
    constructor(x?: number, y?: number, z?: number, w?: number)
    x: number
    y: number
    z: number
    w: number
    set(x: number, y: number, z: number, w: number): this
    setFromAxisAngle(axis: Vector3, angle: number): this
    setFromUnitVectors(vFrom: Vector3, vTo: Vector3): this
    multiply(q: Quaternion): this
    premultiply(q: Quaternion): this
    copy(q: Quaternion): this
  }

  export class Group extends Object3D {}

  export class Scene extends Object3D {}

  export class PerspectiveCamera extends Object3D {
    constructor(fov?: number, aspect?: number, near?: number, far?: number)
    aspect: number
    updateProjectionMatrix(): void
    lookAt(x: number, y: number, z: number): void
  }

  export class AmbientLight extends Object3D {
    constructor(color?: number | string, intensity?: number)
  }

  export class DirectionalLight extends Object3D {
    constructor(color?: number | string, intensity?: number)
    castShadow: boolean
    shadow: { mapSize: { set(width: number, height: number): void } }
  }

  export class BufferGeometry {
    dispose(): void
    /** 顶点属性（d20 按 position 顶点数分面）。 */
    getAttribute(name: string): BufferAttribute
    /** 写入顶点属性（d20 给每个三角面重写 UV，让数字确定落在面上）。 */
    setAttribute(name: string, attribute: BufferAttribute): void
    /** 清空材质分组（d20 给每个三角面分配独立材质）。 */
    clearGroups(): void
    addGroup(start: number, count: number, materialIndex: number): void
  }

  /** 顶点属性缓冲（UV / 位置）。 */
  export class BufferAttribute {
    constructor(array: Float32Array, itemSize: number)
    count: number
    getX(index: number): number
    getY(index: number): number
    getZ(index: number): number
  }

  export class BoxGeometry extends BufferGeometry {
    constructor(width?: number, height?: number, depth?: number)
  }

  export class PlaneGeometry extends BufferGeometry {
    constructor(width?: number, height?: number)
  }

  export class CylinderGeometry extends BufferGeometry {
    constructor(radiusTop?: number, radiusBottom?: number, height?: number, radialSegments?: number)
  }

  export class SphereGeometry extends BufferGeometry {
    constructor(radius?: number, widthSegments?: number, heightSegments?: number)
  }

  export class RingGeometry extends BufferGeometry {
    constructor(innerRadius?: number, outerRadius?: number, thetaSegments?: number)
  }

  /** 二十面体（d20 骰身）：非索引几何，每 3 个顶点一个三角面。 */
  export class IcosahedronGeometry extends BufferGeometry {
    constructor(radius?: number, detail?: number)
  }

  /** 圆形平面（承接 d20 落地阴影）。 */
  export class CircleGeometry extends BufferGeometry {
    constructor(radius?: number, segments?: number)
  }

  /** 由几何体棱边生成的线段（d20 黄铜棱线）。 */
  export class EdgesGeometry extends BufferGeometry {
    constructor(geometry: BufferGeometry, thresholdAngle?: number)
  }

  /** 裁剪平面（d20 未命中时切成两半）。 */
  export class Plane {
    constructor(normal: Vector3, constant?: number)
  }

  export class Texture {
    needsUpdate: boolean
    /**
     * 贴图的色彩空间（追加）。批次 134 的格类型 PNG 是 **sRGB** 素材，
     * 不声明就会被当线性色用、贴到地上偏暗。取值为 {@link SRGBColorSpace}。
     */
    colorSpace: string
    /**
     * 已解码的位图（追加，`CampaignBoard3D` 的立绘平面按它算宽高比）。
     *
     * `TextureLoader` 载入后是 `HTMLImageElement`（有 `width` / `height`）；
     * `CanvasTexture` 是 `HTMLCanvasElement`（同样有）。**载入完成前可能还是 `undefined`**，
     * 所以调用方一律要判空、拿不到就退回 1:1。
     */
    image: { width: number; height: number }
    dispose(): void
  }

  export class CanvasTexture extends Texture {
    constructor(canvas: HTMLCanvasElement)
  }

  /**
   * 图片贴图加载器（追加，契约 §6.3 的立绘平面用）。
   *
   * 刻意**不声明 `loadAsync`**：本仓库只需要回调形式（`onError` 里静默降级），
   * shim 只声明真正用到的成员（见文件头）。
   */
  export class TextureLoader {
    load(
      url: string,
      onLoad: (texture: Texture) => void,
      onProgress?: unknown,
      onError?: (err: unknown) => void
    ): void
  }

  /** 材质双面渲染（`DoubleSide` 的常量值是 2；写成常量是为了不硬编码魔法数字）。 */
  export const DoubleSide: number

  /**
   * sRGB 色彩空间（`'srgb'`）。批次 134：默认素材是 sRGB PNG，
   * 贴图要显式声明这个空间才不会整体偏暗（see {@link Texture.colorSpace}）。
   */
  export const SRGBColorSpace: string

  export class Material {
    /**
     * 材质参数变了要让渲染器重编译 / 重传 uniform 时置真（追加）：
     * 批次 134 的格类型贴图是**异步**到的，到货后就地给 `material.map` 赋值并置这个标记，
     * 不清空场景、不重建实例缓冲。three 是惰性的，不置真则贴图不会生效。
     */
    needsUpdate: boolean
    dispose(): void
  }

  export class MeshBasicMaterial extends Material {
    constructor(params?: Record<string, unknown>)
    visible: boolean
    /** 不透明度（`transparent: true` 时生效；当前行动者光环呼吸逐帧改它）。 */
    opacity: number
  }

  /** d20 骰身 / 半壳用的标准材质。 */
  export class MeshStandardMaterial extends Material {
    constructor(params?: Record<string, unknown>)
    map: Texture | null
    color: Color
  }

  /** d20 落地阴影材质。 */
  export class ShadowMaterial extends Material {
    constructor(params?: Record<string, unknown>)
  }

  /** d20 棱线材质。 */
  export class LineBasicMaterial extends Material {
    constructor(params?: Record<string, unknown>)
  }

  export class MeshLambertMaterial extends Material {
    constructor(params?: Record<string, unknown>)
    /**
     * 材质底色（追加）。批次 134：格类型分组后**由它承担「字典色兜底」**——
     * 贴图到货前 `color` = 该类型的字典色，到货后改 `0xffffff` 让贴图本色透出来
     * （最终颜色 = `color × 实例色 × map`）。
     */
    color: Color
    /**
     * 颜色贴图（追加）。**可为空**：没有 / 未加载完 / 加载失败时保持 `null`，
     * 画面就是纯 `color`（静态降级，不留白板）。
     */
    map: Texture | null
  }

  export class SpriteMaterial extends Material {
    constructor(params?: Record<string, unknown>)
    /** 不透明度（`transparent: true` 时生效；D184 动作反馈的飘字淡入淡出 / 光环扩散逐帧改它）。 */
    opacity: number
  }

  export class Mesh extends Object3D {
    constructor(geometry?: BufferGeometry, material?: Material | Material[])
    geometry: BufferGeometry
    material: Material | Material[]
    castShadow: boolean
    receiveShadow: boolean
  }

  /** 线段（d20 棱线）。 */
  export class LineSegments extends Object3D {
    constructor(geometry?: BufferGeometry, material?: Material)
  }

  export class InstancedMesh extends Mesh {
    constructor(geometry: BufferGeometry, material: Material, count: number)
    instanceMatrix: { needsUpdate: boolean }
    instanceColor: { needsUpdate: boolean } | null
    setMatrixAt(index: number, matrix: unknown): void
    setColorAt(index: number, color: Color): void
  }

  export class Sprite extends Object3D {
    constructor(material?: SpriteMaterial)
  }

  export class Raycaster {
    constructor()
    setFromCamera(coords: Vector2, camera: PerspectiveCamera): void
    intersectObjects(
      objects: Object3D | Object3D[],
      recursive?: boolean
    ): Array<{ object: Object3D; distance: number }>
  }

  export class WebGLRenderer {
    constructor(params?: { canvas?: HTMLCanvasElement; antialias?: boolean; alpha?: boolean; preserveDrawingBuffer?: boolean })
    setPixelRatio(value: number): void
    setSize(width: number, height: number, updateStyle?: boolean): void
    setClearColor(color: number | string, alpha?: number): void
    render(scene: Scene, camera: PerspectiveCamera): void
    dispose(): void
    shadowMap: { enabled: boolean; type: number }
    /** 启用局部裁剪（d20 裂成两半）。 */
    localClippingEnabled: boolean
  }

  /** 软阴影常量。 */
  export const PCFSoftShadowMap: number
}
