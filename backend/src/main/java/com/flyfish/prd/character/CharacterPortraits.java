package com.flyfish.prd.character;

import com.flyfish.prd.asset.DefaultAssets;

/**
 * 角色卡**三态立绘**的唯一判定实现（D165 / 契约 §135）。
 *
 * <p>用户口径（2026-12-02）：「为角色卡上传三种立绘：正常状态、残血状态（生命值低于最大值的 20%）、
 * 死亡状态（生命值归零），战役中要按对应状态显示立绘。生成默认立绘，如未上传立绘则按默认展示。」
 *
 * <p>两条规则要分开看：
 * <ul>
 *   <li><b>状态怎么判</b>：见 {@link #stateOf(Integer, Integer)}——固定阈值 20%，只有这一处；</li>
 *   <li><b>用哪张图</b>：见 {@link #resolve(State, String, String, String, String, String)}——
 *       有自定义用自定义，没有就交给 {@link DefaultAssets} 的默认图解析（不碰数据库）。</li>
 * </ul>
 *
 * <p>调用方：{@code CampaignBoardService#charactersOf} 用**生效卡面**（NPC 读镜像、玩家读实际卡）
 * 的生命值 / 上限算状态；角色卡详情等静态展示仍直接给三张图的生效值。
 */
public final class CharacterPortraits {

    /** 残血阈值：生命值 **严格低于** 上限的 20%。 */
    public static final int LOW_HEALTH_PERCENT = 20;

    private CharacterPortraits() {
    }

    /** 立绘状态。顺序按「越来越严重」排，便于比较（但判定不靠序号）。 */
    public enum State {
        NORMAL, LOW, DEAD
    }

    /**
     * 按当前生命值 / 上限判状态。
     *
     * <p>口径：生命值归零（≤ 0，含空按 0）→ 死亡；否则**严格小于**上限的 20% → 残血；
     * 其余 → 正常。上限为空 / ≤ 0 时判不了比例，只按「生命值 ≤ 0」判死亡（避免除零，
     * 也不把「上限没配」的卡误判成残血）。
     */
    public static State stateOf(Integer health, Integer maxHealth) {
        int healthValue = health == null ? 0 : Math.max(0, health);
        int maxValue = maxHealth == null ? 0 : Math.max(0, maxHealth);
        if (healthValue <= 0) {
            return State.DEAD;
        }
        if (maxValue > 0 && (long) healthValue * 100 < (long) maxValue * LOW_HEALTH_PERCENT) {
            return State.LOW;
        }
        return State.NORMAL;
    }

    /**
     * 给定状态与三张**列里存的值**，算出实际要展示的 URL。
     *
     * <p>空值判定用「空白也算没填」：表单里把图撤掉提交的是空串，与 NULL 同义
     * （与 §4.3 / §25 R3 的默认图规则一致）。
     */
    public static String resolve(State state,
                                 String normalUrl, String lowUrl, String deadUrl,
                                 String raceName, String gender) {
        return switch (state) {
            case DEAD -> hasText(deadUrl) ? deadUrl : DefaultAssets.deadPortraitUrl();
            case LOW -> hasText(lowUrl) ? lowUrl : DefaultAssets.lowPortraitUrl();
            case NORMAL -> DefaultAssets.portraitUrl(raceName, gender, normalUrl);
        };
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
