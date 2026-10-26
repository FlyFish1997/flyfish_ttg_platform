package com.flyfish.prd.item;

/**
 * 手持方式码值，对应字典 {@code HAND_HOLD_MODE}（契约 §49.2 / 业务规则 §19.1，批次 43）。
 *
 * 这一列**只对武器有意义**：{@code T_ITEM.hand_hold_mode} 仅 {@code item_type = WEAPON} 可填，
 * 武器缺省 / 空归一为 {@link #ONE_HAND}（落库与视图都归一，前端不必区分 null），非武器恒 {@code NULL}。
 *
 * 两槽占用是**推导出来的**（契约 §49.3 / 应用层校验第 65 条）：
 * {@link #TWO_HAND} 武器占左右两个手部槽——装备时两槽都必须空；一旦装上，另一手不能再装任何武器。
 * 实现上**不写第二行、不加「占用」列**：判定靠「该角色有没有持有中的手部行 / 有没有
 * {@code hand_hold_mode = TWO_HAND} 的手部行」，卸下只清该行槽位，两槽即都空。
 *
 * 文本里「某天赋把单手武器视为双手」这类**描述性限制不参与校验**（§19.1 第 4 条：口径取舍是
 * 「宁可不做，也不造一套无落点的解析」）——这里只有从字典来的结构化码值。
 */
public final class HandHoldModes {

    /** 字典类型编码——校验「手持方式取值」时用。 */
    public static final String DICT_TYPE = "HAND_HOLD_MODE";

    /** 单手：只占一个手部槽（武器的缺省值）。 */
    public static final String ONE_HAND = "ONE_HAND";

    /** 双手：占左右两个手部槽（装备时两槽都必须空，且不写第二行）。 */
    public static final String TWO_HAND = "TWO_HAND";

    private HandHoldModes() {
    }

    /**
     * 一件物品定义的**手持方式口径**（视图与两槽判定的唯一真源）：
     *
     * - 武器：缺省 / 空 → {@link #ONE_HAND}；否则原值；
     * - 非武器 / 定义不在了 → {@code null}（「不适用」不是「单手」）。
     *
     * 写成一处，是为了让 {@code ItemView} 与 {@code CharacterItemService} 不会各判一套。
     */
    public static String of(ItemEntity item) {
        if (item == null || !ItemTypes.WEAPON.equals(item.getItemType())) {
            return null;
        }
        String mode = item.getHandHoldMode();
        return mode == null || mode.isBlank() ? ONE_HAND : mode;
    }
}
