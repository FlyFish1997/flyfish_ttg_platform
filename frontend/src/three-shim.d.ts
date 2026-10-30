/**
 * `three` 的最小类型声明（批次 51 / 契约 §56.2）。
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
    position: { set(x: number, y: number, z: number): void; x: number; y: number; z: number }
    rotation: { set(x: number, y: number, z: number): void; x: number; y: number; z: number }
    scale: { set(x: number, y: number, z: number): void }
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
  }

  export class Vector3 {
    constructor(x?: number, y?: number, z?: number)
    x: number
    y: number
    z: number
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
  }

  export class BufferGeometry {
    dispose(): void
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

  export class Texture {
    needsUpdate: boolean
    dispose(): void
  }

  export class CanvasTexture extends Texture {
    constructor(canvas: HTMLCanvasElement)
  }

  export class Material {
    dispose(): void
  }

  export class MeshBasicMaterial extends Material {
    constructor(params?: Record<string, unknown>)
    visible: boolean
  }

  export class MeshLambertMaterial extends Material {
    constructor(params?: Record<string, unknown>)
  }

  export class SpriteMaterial extends Material {
    constructor(params?: Record<string, unknown>)
  }

  export class Mesh extends Object3D {
    constructor(geometry?: BufferGeometry, material?: Material | Material[])
    geometry: BufferGeometry
    material: Material | Material[]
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
    constructor(params?: { canvas?: HTMLCanvasElement; antialias?: boolean; alpha?: boolean })
    setPixelRatio(value: number): void
    setSize(width: number, height: number, updateStyle?: boolean): void
    setClearColor(color: number | string, alpha?: number): void
    render(scene: Scene, camera: PerspectiveCamera): void
    dispose(): void
  }
}
