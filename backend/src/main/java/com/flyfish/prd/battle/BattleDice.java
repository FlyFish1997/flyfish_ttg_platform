package com.flyfish.prd.battle;

import java.util.Random;

/**
 * 战斗掷骰：**1d20，可注入种子、可重放**（契约 §16.3）。
 *
 * 用户 2026-10-13 已拍板（契约 §16.3 标为【口径】）：**掷 1d20，`hitRoll ≤ hitValue` 即命中**。
 * 换个骰面或比较方向，只改这里的一个常量与一处比较。
 *
 * # 为什么是「(种子, 第几次掷骰)」而不是一个流式的 {@link Random} 对象
 *
 * 流式随机会把「重放」绑在**内存里的游标**上：进程重启、重放顺序稍有不同（比如中间少请求一次），
 * 整串骰值就全错，而且**对不上账**——`hit_roll` 落了库也只能看出「不一样」，说不出「该是多少」。
 *
 * 这里把骰值定义为**种子的纯函数**：`roll(seed, index)`。
 * 于是「重放同一串请求」= 重建同样的 `(seed, 1..n)` 序列，**不依赖任何进程内状态**；
 * 对账历史骰值时也能逐值算出「本应是几」。
 *
 * `index` 取「这场战斗里**已经落库的命中骰值条数 + 1**」（见
 * {@code BattleService#nextRollIndex}）——它由不容变的行动记录决定，而不是内存计数。
 */
public final class BattleDice {

    /** 骰面（1..20）。 */
    public static final int DICE_FACES = 20;

    /**
     * 保证「不同种子得到不同序列」的混入系数：把 `(seed, index)` 折成一个 64 位种子。
     *
     * 用质数乘法而不是 `seed + index`：后者会让 `(seed=1,index=2)` 与 `(seed=2,index=1)`
     * 撞成同一个种子，「不同种子不是恒等序列」这条判据就形同虚设。
     */
    private static final long SEED_STRIDE = 1_000_003L;

    private BattleDice() {
    }

    /**
     * 掷第 {@code rollIndex} 次骰（从 1 起）。
     *
     * **纯函数**：同 `(seed, rollIndex)` 恒得同一个值；不同 seed 之间不是平移关系。
     */
    public static int roll(int seed, int rollIndex) {
        if (rollIndex < 1) {
            throw new IllegalArgumentException("rollIndex 从 1 起，收到 " + rollIndex);
        }
        long mixed = (long) seed * SEED_STRIDE + rollIndex;
        return new Random(mixed).nextInt(DICE_FACES) + 1;
    }
}
