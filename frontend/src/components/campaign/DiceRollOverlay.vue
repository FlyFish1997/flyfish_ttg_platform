<script lang="ts">
/** 一枚骰子的展示数据（对外类型，供战役工作台构造）。 */
export interface DiceRollItem {
  number: number
  target: number
  hit: boolean
  critical: boolean
  label?: string
}
</script>

<script setup lang="ts">
/**
 * 复古二十面骰（d20）投掷动画（2026-12-15 口径）——**真 3D**（three.js）。
 *
 * 纯展示组件：不掷骰、不发请求。骰值由后端即时回执 `hitRolls` 给出。
 * 每枚骰子是一个真正的 IcosahedronGeometry（20 个三角面），每面贴一个数字，
 * 场景含灯光、阴影与地面；一次播放多枚（范围技能多目标），总时长 5 秒。
 *
 * 时间线：0–1.4s 旋转落地 → 1.4–2.2s 停稳亮数 → 2.2–4.5s 结果分支
 * （未命中裂成两半、各自飞开 / 命中与 20 震动 + 冲击环）→ 4.5–5s 停留淡出。
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps<{
  visible: boolean
  dice: DiceRollItem[]
}>()

const emit = defineEmits<{
  done: []
}>()

type Phase = 'spinning' | 'reveal' | 'result' | 'fading'
const phase = ref<Phase>('spinning')

interface DieCtx {
  scene: import('three').Scene
  camera: import('three').PerspectiveCamera
  renderer: import('three').WebGLRenderer
  group: import('three').Group
  halves: import('three').Group[]
  frame: number
  startTime: number
  die: DiceRollItem
  /** 停稳时的目标姿态：本次骰值所在面正对镜头、数字朝上。 */
  finalQuat: { x: number; y: number; z: number; w: number }
  /** 进入停稳阶段时记下的起始姿态（用于 slerp）。 */
  settleStart: { x: number; y: number; z: number; w: number } | null
}

const canvases = ref<HTMLCanvasElement[]>([])
let THREE_: typeof import('three') | null = null
let dieCtxs: DieCtx[] = []
let timers: number[] = []
let raf = 0
let disposed = false
/**
 * 旋转期间圈出位置显示的跳动数字；停稳后定格为真实骰值。
 * 必须声明在 watch(immediate) 之前：immediate 回调在 setup 阶段同步执行，
 * 若状态在它后面用 let 声明，会触发暂时性死区（组件整体挂载失败、页面空白）。
 */
const rollingNumbers = ref<number[]>([])
let rollTimer = 0
let rollTick = 0
/** 每次开播的代号：异步加载 three 期间若又关/开了覆盖层，旧的那一轮不得再排定时器。 */
let runToken = 0

const reducedMotion = typeof window !== 'undefined' && window.matchMedia
  ? window.matchMedia('(prefers-reduced-motion: reduce)').matches
  : false

function clearTimers(): void {
  for (const t of timers) {
    window.clearTimeout(t)
  }
  timers = []
}

function clearScenes(): void {
  if (raf) {
    cancelAnimationFrame(raf)
    raf = 0
  }
  for (const ctx of dieCtxs) {
    ctx.renderer.dispose()
    ctx.scene.traverse((obj) => {
      const mesh = obj as import('three').Mesh
      if (mesh.geometry) {
        mesh.geometry.dispose()
      }
      const mat = mesh.material as import('three').Material | import('three').Material[] | undefined
      if (Array.isArray(mat)) {
        for (const m of mat) {
          const map = (m as import('three').MeshStandardMaterial).map
          if (map) map.dispose()
          m.dispose()
        }
      } else if (mat) {
        const map = (mat as import('three').MeshStandardMaterial).map
        if (map) map.dispose()
        mat.dispose()
      }
    })
  }
  dieCtxs = []
}

function finish(): void {
  finishWithDelay(500)
}

/** 「跳过动画」：立即定格并尽快关闭（不必等满 5 秒）。 */
function skip(): void {
  finishWithDelay(200)
}

function finishWithDelay(delay: number): void {
  // 停掉尚未完成的异步排期：避免 skipp 后 schedule 的 await 回来又把定时器排上。
  runToken += 1
  clearTimers()
  stopRollingNumbers()
  phase.value = 'fading'
  const t = window.setTimeout(() => emit('done'), delay)
  timers.push(t)
}

/** 生成一面带数字与复古纹理的贴图。 */
function faceTexture(num: number, highlight: boolean): import('three').CanvasTexture | null {
  if (!THREE_) return null
  const size = 128
  const canvas = document.createElement('canvas')
  canvas.width = size
  canvas.height = size
  const ctx = canvas.getContext('2d')
  if (!ctx) return null
  // 旧纸底：径向渐变 + 磨损斑点。
  const g = ctx.createRadialGradient(50, 42, 8, 64, 64, 92)
  g.addColorStop(0, highlight ? '#FFF4D6' : '#F4E8CC')
  g.addColorStop(0.62, '#E3D0A5')
  g.addColorStop(1, '#B59460')
  ctx.fillStyle = g
  ctx.fillRect(0, 0, size, size)
  // 数字画在三角面的重心（UV 重心 (0.5, 0.67) → 画布 (64, ~44)），确保贴在面上可见。
  ctx.fillStyle = highlight ? '#7A3E10' : '#3A2612'
  ctx.font = 'bold 56px Georgia, serif'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.fillText(String(num), 64, 44)
  const tex = new THREE_.CanvasTexture(canvas)
  tex.colorSpace = THREE_.SRGBColorSpace
  return tex
}

// ---------- 四元数工具（纯数学，不依赖 three 的额外 API） ----------
type Quat = { x: number; y: number; z: number; w: number }
type Vec = { x: number; y: number; z: number }

function vnorm(v: Vec): Vec {
  const l = Math.hypot(v.x, v.y, v.z) || 1
  return { x: v.x / l, y: v.y / l, z: v.z / l }
}
function vcross(a: Vec, b: Vec): Vec {
  return { x: a.y * b.z - a.z * b.y, y: a.z * b.x - a.x * b.z, z: a.x * b.y - a.y * b.x }
}
function vdot(a: Vec, b: Vec): number {
  return a.x * b.x + a.y * b.y + a.z * b.z
}
/** 把一组正交基 (a1,a2,a3) 旋到 (b1,b2,b3) 的四元数。两组都按右手正交基给出。 */
function quatBetweenBases(a1: Vec, a2: Vec, a3: Vec, b1: Vec, b2: Vec, b3: Vec): Quat {
  // R = Σ_k b_k ⊗ a_k（b_k 是 B 的第 k 列，a_k 是 A 的第 k 列）：R_ij = Σ_k b_k[i] * a_k[j]。
  const aa = [a1, a2, a3]
  const bb = [b1, b2, b3]
  const axes = ['x', 'y', 'z'] as const
  const r = (i: number, j: number): number => {
    let s = 0
    for (let k = 0; k < 3; k++) s += bb[k][axes[i]] * aa[k][axes[j]]
    return s
  }
  // 由旋转矩阵转四元数（列主序 r(row,col)）
  const m00 = r(0, 0), m01 = r(0, 1), m02 = r(0, 2)
  const m10 = r(1, 0), m11 = r(1, 1), m12 = r(1, 2)
  const m20 = r(2, 0), m21 = r(2, 1), m22 = r(2, 2)
  const tr = m00 + m11 + m22
  if (tr > 0) {
    const s = Math.sqrt(tr + 1) * 2
    return { w: 0.25 * s, x: (m21 - m12) / s, y: (m02 - m20) / s, z: (m10 - m01) / s }
  }
  if (m00 > m11 && m00 > m22) {
    const s = Math.sqrt(1 + m00 - m11 - m22) * 2
    return { w: (m21 - m12) / s, x: 0.25 * s, y: (m01 + m10) / s, z: (m02 + m20) / s }
  }
  if (m11 > m22) {
    const s = Math.sqrt(1 + m11 - m00 - m22) * 2
    return { w: (m02 - m20) / s, x: (m01 + m10) / s, y: 0.25 * s, z: (m12 + m21) / s }
  }
  const s = Math.sqrt(1 + m22 - m00 - m11) * 2
  return { w: (m10 - m01) / s, x: (m02 + m20) / s, y: (m12 + m21) / s, z: 0.25 * s }
}
function quatSlerp(a: Quat, b: Quat, t: number): Quat {
  let cos = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
  let bx = b.x, by = b.y, bz = b.z, bw = b.w
  if (cos < 0) { cos = -cos; bx = -bx; by = -by; bz = -bz; bw = -bw }
  if (cos > 0.9995) {
    const x = a.x + (bx - a.x) * t, y = a.y + (by - a.y) * t
    const z = a.z + (bz - a.z) * t, w = a.w + (bw - a.w) * t
    const l = Math.hypot(x, y, z, w) || 1
    return { x: x / l, y: y / l, z: z / l, w: w / l }
  }
  const theta = Math.acos(cos)
  const sinT = Math.sin(theta)
  const wa = Math.sin((1 - t) * theta) / sinT
  const wb = Math.sin(t * theta) / sinT
  return { x: a.x * wa + bx * wb, y: a.y * wa + by * wb, z: a.z * wa + bz * wb, w: a.w * wa + bw * wb }
}

/** 造一枚 d20：IcosahedronGeometry + 20 个面材质，返回 group 与两个空半壳。 */
function buildDie(
  die: DiceRollItem,
  spin: boolean
): { group: import('three').Group; halves: import('three').Group[]; targetNormal: Vec; targetUp: Vec } | null {
  if (!THREE_) return null
  const THREE = THREE_
  const group = new THREE.Group()

  const geo = new THREE.IcosahedronGeometry(1, 0)
  // 非索引几何：每 3 个顶点 = 一个三角面，共 20 面。给每面独立材质。
  const posAttr = geo.getAttribute('position')
  const faceCount = posAttr.count / 3
  const materials: import('three').MeshStandardMaterial[] = []
  const highlightNum = die.number
  // 目标面（f = 0）的面法线与数字朝上方向：停稳时把法线转向镜头，让本次骰值正面朝上可读。
  let targetNormal: Vec = { x: 0, y: 0, z: 1 }
  let targetUp: Vec = { x: 0, y: 1, z: 0 }
  // 1..20 每个数字只出现一次（目标面用本次骰值，其余面按序补齐并排除该值）。
  const remaining = Array.from({ length: 20 }, (_, i) => i + 1).filter((n) => n !== highlightNum)
  for (let f = 0; f < faceCount; f++) {
    // 20 个面各贴一个 1..20 的数字；第 0 面用本次骰值。
    const faceNum = f === 0 ? highlightNum : remaining[(f - 1) % remaining.length]
    const isHighlightFace = f === 0
    const tex = faceTexture(faceNum, isHighlightFace && spin === false)
    materials.push(new THREE.MeshStandardMaterial({
      map: tex ?? undefined,
      color: 0xffffff,
      roughness: 0.75,
      metalness: 0.12,
      flatShading: true
    }))
    if (f === 0) {
      const ax = posAttr.getX(f * 3 + 1) - posAttr.getX(f * 3)
      const ay = posAttr.getY(f * 3 + 1) - posAttr.getY(f * 3)
      const az = posAttr.getZ(f * 3 + 1) - posAttr.getZ(f * 3)
      const bx = posAttr.getX(f * 3 + 2) - posAttr.getX(f * 3)
      const by = posAttr.getY(f * 3 + 2) - posAttr.getY(f * 3)
      const bz = posAttr.getZ(f * 3 + 2) - posAttr.getZ(f * 3)
      let nx = ay * bz - az * by
      let ny = az * bx - ax * bz
      let nz = ax * by - ay * bx
      const len = Math.hypot(nx, ny, nz) || 1
      nx /= len; ny /= len; nz /= len
      // 保证法线朝外（与面重心同向）。
      const cx = posAttr.getX(f * 3) + posAttr.getX(f * 3 + 1) + posAttr.getX(f * 3 + 2)
      const cy = posAttr.getY(f * 3) + posAttr.getY(f * 3 + 1) + posAttr.getY(f * 3 + 2)
      const cz = posAttr.getZ(f * 3) + posAttr.getZ(f * 3 + 1) + posAttr.getZ(f * 3 + 2)
      if (nx * cx + ny * cy + nz * cz < 0) { nx = -nx; ny = -ny; nz = -nz }
      targetNormal = { x: nx, y: ny, z: nz }
      // 数字贴图的“上方”对应三角底边（顶点 0-1 的中点方向）：从重心指向该中点的向量。
      const v0x = posAttr.getX(f * 3), v0y = posAttr.getY(f * 3), v0z = posAttr.getZ(f * 3)
      const v1x = posAttr.getX(f * 3 + 1), v1y = posAttr.getY(f * 3 + 1), v1z = posAttr.getZ(f * 3 + 1)
      const mx = (v0x + v1x) / 2 - cx / 3
      const my = (v0y + v1y) / 2 - cy / 3
      const mz = (v0z + v1z) / 2 - cz / 3
      // 去掉法线方向分量，使其与法线正交。
      const d = mx * nx + my * ny + mz * nz
      targetUp = vnorm({ x: mx - d * nx, y: my - d * ny, z: mz - d * nz })
    }
  }
  // 重写 UV：默认球面展开会把数字压到三角面一角；这里把每个面映射到纹理上的
  // 一个完整三角形，数字正好落在面重心，20 个面的数字都清晰可读。
  // 绕序必须与几何面一致（three 的二十面体从外侧看是 CCW）：UV 三角也要 CCW，
  // 否则贴图会镜像（数字反向）。底边两点 (1,1)→(0,1)、顶点 (0.5,0) 为 CCW。
  const uv = new Float32Array(faceCount * 3 * 2)
  const corners = [[1, 1], [0, 1], [0.5, 0]]
  for (let f = 0; f < faceCount; f++) {
    for (let k = 0; k < 3; k++) {
      uv[(f * 3 + k) * 2] = corners[k][0]
      uv[(f * 3 + k) * 2 + 1] = corners[k][1]
    }
  }
  geo.setAttribute('uv', new THREE.BufferAttribute(uv, 2))
  geo.clearGroups()
  for (let f = 0; f < faceCount; f++) {
    geo.addGroup(f * 3, 3, f)
  }
  const mesh = new THREE.Mesh(geo, materials)
  mesh.castShadow = true
  mesh.receiveShadow = true
  mesh.name = 'die-body'
  group.add(mesh)

  // 黄铜棱线：同一几何体的线框。
  const edges = new THREE.LineSegments(
    new THREE.EdgesGeometry(geo, 1),
    new THREE.LineBasicMaterial({ color: 0x8C6A38, transparent: true, opacity: 0.85 })
  )
  edges.name = 'die-edges'
  group.add(edges)

  // 裂开用的两个半壳（初始隐藏，结果=未命中时启用）：按三角面重心在 x 轴左右分组，
  // 两半都沿用带数字的面材质（不丢数字）；不用世界坐标裁剪平面，避免随骰子旋转错位。
  const halves: import('three').Group[] = []
  if (!die.hit && !die.critical) {
    const groups = [[], []] as number[][][]
    for (let f = 0; f < faceCount; f++) {
      const cx = (posAttr.getX(f * 3) + posAttr.getX(f * 3 + 1) + posAttr.getX(f * 3 + 2)) / 3
      // 重心落在 x=0 的面交替分到两侧，避免全部堆到同一边。
      const side = cx < 0 ? 0 : cx > 0 ? 1 : (f % 2)
      groups[side].push([f])
    }
    for (let side = 0; side < 2; side++) {
      const half = new THREE.Group()
      const faceList = groups[side].map((g) => g[0])
      const halfPos = new Float32Array(faceList.length * 9)
      const halfUv = new Float32Array(faceList.length * 6)
      const halfMat: import('three').MeshStandardMaterial[] = []
      faceList.forEach((f, idx) => {
        for (let k = 0; k < 3; k++) {
          const src = (f * 3 + k)
          halfPos[idx * 9 + k * 3] = posAttr.getX(src)
          halfPos[idx * 9 + k * 3 + 1] = posAttr.getY(src)
          halfPos[idx * 9 + k * 3 + 2] = posAttr.getZ(src)
          halfUv[idx * 6 + k * 2] = corners[k][0]
          halfUv[idx * 6 + k * 2 + 1] = corners[k][1]
        }
        halfMat.push(materials[f])
      })
      const halfGeo = new THREE.BufferGeometry()
      halfGeo.setAttribute('position', new THREE.BufferAttribute(halfPos, 3))
      halfGeo.setAttribute('uv', new THREE.BufferAttribute(halfUv, 2))
      halfGeo.clearGroups()
      faceList.forEach((_, idx) => halfGeo.addGroup(idx * 3, 3, idx))
      const halfMesh = new THREE.Mesh(halfGeo, halfMat)
      halfMesh.castShadow = true
      half.add(halfMesh)
      const halfEdges = new THREE.LineSegments(
        new THREE.EdgesGeometry(halfGeo, 1),
        new THREE.LineBasicMaterial({ color: 0x8C6A38, transparent: true, opacity: 0.85 })
      )
      half.add(halfEdges)
      half.visible = false
      half.userData.side = side
      group.add(half)
      halves.push(half)
    }
  }
  return { group, halves, targetNormal, targetUp }
}

/** 初始化一枚骰子的 three 场景。 */
function initCanvas(canvas: HTMLCanvasElement, die: DiceRollItem, index: number): void {
  if (!THREE_) return
  const THREE = THREE_
  // preserveDrawingBuffer: 让冒烟能 readPixels 验证真 3D 已绘制（否则合成后缓冲被清空）。
  const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, preserveDrawingBuffer: true })
  renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1))
  renderer.shadowMap.enabled = true
  renderer.shadowMap.type = THREE.PCFSoftShadowMap

  const scene = new THREE.Scene()
  const camera = new THREE.PerspectiveCamera(38, 1, 0.1, 100)
  camera.position.set(0, 2.6, 5.2)
  camera.lookAt(0, 0.1, 0)

  // 复古暖色三点布光。
  scene.add(new THREE.AmbientLight(0xFFF1D0, 1.15))
  const key = new THREE.DirectionalLight(0xFFE3A8, 3.2)
  key.position.set(3, 6, 4)
  key.castShadow = true
  key.shadow.mapSize.set(512, 512)
  scene.add(key)
  const rim = new THREE.DirectionalLight(0xB98C4A, 1.4)
  rim.position.set(-4, 2, -3)
  scene.add(rim)

  // 承接阴影的地面（半透明，融入暗背景）。
  const ground = new THREE.Mesh(
    new THREE.CircleGeometry(2.2, 48),
    new THREE.ShadowMaterial({ color: 0x000000, opacity: 0.45 })
  )
  ground.rotation.x = -Math.PI / 2
  ground.position.y = -1.25
  ground.receiveShadow = true
  scene.add(ground)

  const built = buildDie(die, !reducedMotion)
  if (!built) return
  const group = built.group
  group.position.y = reducedMotion ? 0 : 4.5
  scene.add(group)

  // 停稳姿态：让本次骰值所在的三角面正对镜头、数字朝上可读。
  const a1 = built.targetNormal
  const a2 = built.targetUp
  const a3 = vcross(a1, a2)
  const b1 = vnorm(camera.position)
  const camUp: Vec = { x: 0, y: 1, z: 0 }
  const upDot = vdot(camUp, b1)
  const b2 = vnorm({ x: camUp.x - upDot * b1.x, y: camUp.y - upDot * b1.y, z: camUp.z - upDot * b1.z })
  const b3 = vcross(b1, b2)
  const finalQuat = quatBetweenBases(a1, a2, a3, b1, b2, b3)

  dieCtxs.push({
    scene, camera, renderer, group, halves: built.halves,
    frame: 0, startTime: performance.now(), die, finalQuat, settleStart: null
  })
  // 记录 index 以便 resize 找到对应 canvas（dieCtxs 顺序 = canvases 顺序）。
  void index
}

function easeOutBounce(t: number): number {
  const n = 7.5625
  const d = 2.75
  if (t < 1 / d) return n * t * t
  if (t < 2 / d) { t -= 1.5 / d; return n * t * t + 0.75 }
  if (t < 2.5 / d) { t -= 2.25 / d; return n * t * t + 0.9375 }
  t -= 2.625 / d; return n * t * t + 0.984375
}

function animate(now: number): void {
  if (disposed) return
  const t = now - (dieCtxs[0]?.startTime ?? now)
  for (const ctx of dieCtxs) {
    const body = ctx.group.getObjectByName('die-body') as import('three').Mesh | undefined
    const edges = ctx.group.getObjectByName('die-edges') as import('three').LineSegments | undefined

    if (reducedMotion) {
      // 静态：直接摆到「目标面朝镜头」的停稳姿态，显示结果。
      ctx.group.quaternion.set(ctx.finalQuat.x, ctx.finalQuat.y, ctx.finalQuat.z, ctx.finalQuat.w)
      ctx.group.position.y = 0
    } else if (t < 1400) {
      // 旋转落地：自由三轴旋转 + 弹跳下落。
      const p = t / 1400
      ctx.group.rotation.x = p * Math.PI * 5
      ctx.group.rotation.y = p * Math.PI * 6
      ctx.group.rotation.z = p * Math.PI * 3
      ctx.group.position.y = 4.5 * (1 - easeOutBounce(p))
    } else if (t < 2200) {
      // 停稳：从旋转末姿态 slerp 到「本次骰值正面朝镜头、数字朝上」的最终姿态。
      if (!ctx.settleStart) {
        const q = ctx.group.quaternion
        ctx.settleStart = { x: q.x, y: q.y, z: q.z, w: q.w }
      }
      const p = Math.min(1, (t - 1400) / 800)
      const eased = 1 - Math.pow(1 - p, 3)
      const q = quatSlerp(ctx.settleStart, ctx.finalQuat, eased)
      ctx.group.quaternion.set(q.x, q.y, q.z, q.w)
      ctx.group.position.y = 0
    } else {
      // 结果分支。
      ctx.group.quaternion.set(ctx.finalQuat.x, ctx.finalQuat.y, ctx.finalQuat.z, ctx.finalQuat.w)
      const hit = ctx.die.hit || ctx.die.critical
      if (hit) {
        // 震撼：震动 + 缩放脉冲（不再自转，保持骰面数字正对镜头可读）。
        const rt = Math.max(0, (t - 2200) / 1000)
        ctx.group.position.y = Math.sin(rt * Math.PI * 3) * (0.04 * Math.exp(-rt * 0.8))
        const pulse = 1 + Math.max(0, Math.sin(rt * Math.PI * 2)) * 0.06 * Math.exp(-rt * 0.5)
        ctx.group.scale.setScalar(pulse)
      } else {
        // 裂开：隐藏完整骰身，两半沿 x 分开并翻转。
        if (body) body.visible = false
        if (edges) edges.visible = false
        const rt = Math.min(1, (t - 2200) / 1200)
        for (const half of ctx.halves) {
          half.visible = true
          const side = half.userData.side === 0 ? -1 : 1
          half.position.x = side * rt * 0.85
          half.position.y = -rt * 0.15
          half.rotation.z = side * rt * 0.5
          half.rotation.x = rt * 0.3
        }
      }
    }
    ctx.renderer.render(ctx.scene, ctx.camera)
  }
  raf = requestAnimationFrame(animate)
}

function resizeCanvases(): void {
  dieCtxs.forEach((ctx, i) => {
    const canvas = canvases.value[i]
    if (!canvas) return
    const w = canvas.clientWidth || 1
    const h = canvas.clientHeight || 1
    ctx.renderer.setSize(w, h, false)
    ctx.camera.aspect = w / h
    ctx.camera.updateProjectionMatrix()
  })
}

async function buildScenes(): Promise<boolean> {
  clearScenes()
  if (!THREE_) {
    try {
      THREE_ = await import('three')
    } catch {
      return false
    }
  }
  await nextTick()
  if (disposed || !props.visible) return false
  props.dice.forEach((die, i) => {
    const canvas = canvases.value[i]
    if (canvas) initCanvas(canvas, die, i)
  })
  resizeCanvases()
  const start = performance.now()
  for (const ctx of dieCtxs) ctx.startTime = start
  raf = requestAnimationFrame(animate)
  return dieCtxs.length > 0
}

async function schedule(): Promise<void> {
  clearTimers()
  if (!props.visible) return
  const token = ++runToken
  phase.value = 'spinning'
  if (reducedMotion) {
    rollingNumbers.value = props.dice.map((d) => d.number)
    phase.value = 'result'
    void buildScenes()
    timers.push(window.setTimeout(finish, 2000))
    return
  }
  startRollingNumbers()
  // 等场景真正开始渲染后再排动画时钟：旋转 1.4s → 停稳 0.8s（此时才定格真值）→ 结果到 4.5s → 淡出 0.5s。
  const started = await buildScenes()
  if (disposed || !props.visible || token !== runToken) return
  void started
  // 旋转阶段（spinning）：骰面数字可见，但结果文字与判词在停稳前不显示，避免提前剧透。
  timers.push(window.setTimeout(() => { phase.value = 'reveal' }, 1400))
  timers.push(window.setTimeout(() => { stopRollingNumbers(); phase.value = 'result' }, 2200))
  timers.push(window.setTimeout(finish, 4500))
}

watch(() => props.visible, (v) => {
  if (v) {
    void schedule()
  } else {
    runToken += 1
    clearTimers()
    stopRollingNumbers()
    clearScenes()
  }
}, { immediate: true })

onBeforeUnmount(() => {
  disposed = true
  clearTimers()
  stopRollingNumbers()
  clearScenes()
})

const outcomeWord = computed(() => {
  if (props.dice.some((d) => d.critical)) return '大成功'
  if (props.dice.some((d) => d.hit)) return '命中'
  return '未命中'
})

function isImpact(die: DiceRollItem): boolean {
  return die.hit || die.critical
}

function startRollingNumbers(): void {
  stopRollingNumbers()
  rollTick = 0
  rollingNumbers.value = props.dice.map((d, i) => nextRollingValue(d.number, i, 0))
  // 每 80ms 换一个 1..20 的滚动显示数；确定性序列，不调用随机数 API（真骰值只由后端决定）。
  rollTimer = window.setInterval(() => {
    rollTick += 1
    rollingNumbers.value = props.dice.map((d, i) => nextRollingValue(d.number, i, rollTick))
  }, 80)
}

/** 在 1..20 里给出一个滚动显示值；停稳前始终避开最终骰值，避免提前“碰巧”亮出真值。 */
function nextRollingValue(finalNumber: number, index: number, tick: number): number {
  const base = (finalNumber + index * 7 + tick * 11) % 20 + 1
  if (base === finalNumber) {
    return (base % 20) + 1
  }
  return base
}

function stopRollingNumbers(): void {
  if (rollTimer) {
    window.clearInterval(rollTimer)
    rollTimer = 0
  }
  // 定格为后端给出的真实骰值。
  rollingNumbers.value = props.dice.map((d) => d.number)
}

/** 圈出位置当前该显示的数字：旋转中为跳动的数，落地后为真值。 */
function shownNumber(index: number): number {
  return rollingNumbers.value[index] ?? props.dice[index]?.number ?? 0
}
</script>

<template>
  <Transition name="dice-fade">
    <div
      v-if="visible"
      class="dice-overlay"
      data-testid="dice-overlay"
      :data-phase="phase"
      role="status"
      aria-live="polite"
      @click="finish"
    >
      <div class="dice-stage" :class="{ shaking: phase === 'result' && dice.some(isImpact) }">
        <div class="dice-heading" data-testid="dice-heading">
          <span class="dice-heading-line"></span>
          <span class="dice-heading-text">命 运 之 掷</span>
          <span class="dice-heading-line"></span>
        </div>

        <div class="dice-row">
          <div
            v-for="(die, index) in dice"
            :key="index"
            class="die-slot"
            :data-testid="`die-slot-${index}`"
          >
            <div class="die-canvas-wrap">
              <canvas
                :ref="(el) => { if (el) canvases[index] = el as HTMLCanvasElement }"
                class="die-canvas"
                aria-hidden="true"
              ></canvas>
              <template v-if="phase === 'result' && isImpact(die)">
                <span class="shock-ring ring-a"></span>
                <span class="shock-ring ring-b"></span>
              </template>
            </div>

            <div class="die-caption" :data-testid="`die-result-${index}`">
              <span class="die-value" :data-testid="`die-value-${index}`">{{ shownNumber(index) }}</span>
              <span class="die-versus">／目标 {{ die.target }}</span>
              <span
                v-if="phase === 'result'"
                class="die-outcome"
                :class="isImpact(die) ? 'good' : 'bad'"
              >
                {{ die.critical ? '大成功' : isImpact(die) ? '命中' : '裂开·未命中' }}
              </span>
            </div>
            <div v-if="die.label" class="die-label">{{ die.label }}</div>
          </div>
        </div>

        <div class="dice-verdict" data-testid="dice-verdict">{{ phase === 'result' ? outcomeWord : '…' }}</div>
        <button class="dice-skip" type="button" data-testid="dice-skip" @click.stop="skip">
          跳过动画
        </button>
      </div>
    </div>
  </Transition>
</template>

<style scoped>
.dice-overlay {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  background: radial-gradient(circle at 50% 42%, rgba(28, 22, 15, 0.82), rgba(8, 6, 4, 0.94));
  backdrop-filter: blur(3px);
  cursor: pointer;
  font-family: Georgia, 'Times New Roman', serif;
}
.dice-stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 18px;
  padding: 24px 32px 40px;
}
.dice-heading {
  display: flex;
  align-items: center;
  gap: 14px;
  color: #D8B978;
}
.dice-heading-line { width: 64px; height: 1px; background: linear-gradient(90deg, transparent, #B08D57); }
.dice-heading-line:last-child { background: linear-gradient(90deg, #B08D57, transparent); }
.dice-heading-text { font-size: 15px; letter-spacing: 0.5em; color: #E9D6A8; }
.dice-row { display: flex; flex-wrap: wrap; gap: 40px; justify-content: center; align-items: flex-end; }
.die-slot { display: flex; flex-direction: column; align-items: center; gap: 14px; width: 180px; }
.die-canvas-wrap { position: relative; width: 180px; height: 180px; }
.die-canvas { width: 180px; height: 180px; display: block; }
.shock-ring {
  position: absolute; left: 50%; top: 50%; width: 24px; height: 24px;
  margin: -12px 0 0 -12px; border: 3px solid #E6C274; border-radius: 50%; pointer-events: none;
}
@media (prefers-reduced-motion: no-preference) {
  .ring-a { animation: shock 1.1s ease-out infinite; }
  .ring-b { animation: shock 1.1s ease-out 0.35s infinite; }
}
.die-caption {
  display: flex; flex-wrap: wrap; gap: 6px; align-items: baseline;
  justify-content: center; color: #E9D6A8; font-size: 14px;
}
.die-value { font-size: 24px; font-weight: 700; color: #F6E4B4; }
.die-versus { color: #B9A37C; }
.die-outcome.good { color: #F0C86A; }
.die-outcome.bad { color: #C97B6A; }
.die-label { font-size: 12px; color: #A89472; max-width: 180px; text-align: center; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.dice-verdict {
  margin-top: 6px; font-size: 26px; letter-spacing: 0.35em; color: #F3DCA0;
  text-shadow: 0 0 18px rgba(240, 200, 106, 0.6);
}
.dice-skip {
  margin-top: 4px; background: transparent; border: 1px solid #7A5F34; color: #C8AE7C;
  padding: 6px 16px; border-radius: 2px; font-size: 12px; cursor: pointer;
}
.dice-skip:hover { border-color: #D8B978; color: #F0D89C; }
.dice-fade-enter-active, .dice-fade-leave-active { transition: opacity 0.35s ease; }
.dice-fade-enter-from, .dice-fade-leave-to { opacity: 0; }
@keyframes shock { 0% { transform: scale(1); opacity: 0.85; } 100% { transform: scale(7); opacity: 0; } }
@keyframes stage-shake { 0%, 100% { transform: translate(0, 0); } 30% { transform: translate(-3px, 2px); } 60% { transform: translate(3px, -2px); } }
.shaking { animation: stage-shake 0.4s ease-in-out 2; }
</style>
