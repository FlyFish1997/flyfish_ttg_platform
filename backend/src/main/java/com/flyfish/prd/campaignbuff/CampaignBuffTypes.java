package com.flyfish.prd.campaignbuff;

/**
 * 战役增减益的目标类型码值，对应字典 {@code CAMPAIGN_BUFF_TARGET}（批次 71 / 契约 §70.2）。
 *
 * 只有两项，都**真的被分支依赖**：`MAP_CELL` 由 {@link MapCellBuffManager#materializeChapter} 物化，
 * {@code CHARACTER} 由施加端点写、由有效属性并入读（契约 §70.9 只认 {@code CHARACTER}）。
 * 所以这里给常量是正当的——与 {@code BuffEffectTargets} 里「其余五个刻意没有常量」不是同一种情况。
 *
 * 真源仍是 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 */
public final class CampaignBuffTypes {

    /** 地图格：目标 id 指向 {@code T_MAP_CELL.map_cell_id}。 */
    public static final String MAP_CELL = "MAP_CELL";

    /** 角色：目标 id 指向 {@code T_CAMPAIGN_CHARACTER.campaign_character_id}。 */
    public static final String CHARACTER = "CHARACTER";

    private CampaignBuffTypes() {
    }
}
