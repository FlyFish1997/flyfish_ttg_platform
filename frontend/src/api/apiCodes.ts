/**
 * 前端共用的**后端业务码**（契约 §8）。
 *
 * 为什么单独一个模块（批次 16 / 待办 D24）：同一个 `40100` 原先分别写在
 * `api/client.ts` 与 `stores/auth.ts` 里（两个同值常量）。将来只改一处就会分裂——
 * 出现「localStorage 已清、内存仍认为已登录」或反过来。放在这里，两处 import 同一个值。
 *
 * `frontend/src/api/token.ts` 是同类做法（打断循环依赖的单点模块），本文件同理：
 * **谁都不依赖**，只被依赖。
 */

/**
 * "未登录或登录已失效"（后端 `ErrorCode.UNAUTHORIZED`）。
 *
 * **只有它**代表"服务端不认这个令牌"——下列两处都必须按它判，不能按 HTTP 状态码判：
 * - `api/client.ts`：决定要不要清 **localStorage** 的令牌；
 * - `stores/auth.ts` 的 `refreshMe()`：决定要不要清**内存态**。
 *
 * 反例（批次 14 的 D22）：`40103`（改密时原密码不正确）**同样是 HTTP 401**，但它只是表单错误，
 * 令牌仍然有效。按状态码判就会把用户误踢下线。
 */
export const AUTH_EXPIRED_CODE = 40100
