package com.flyfish.prd.item;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 物品定义（全局库）。对应 {@code T_ITEM}——武器 / 防具 / 背包 / 消耗品 / 材料都是物品。
 *
 * 真源是 {@code tools/schema/designs/t-item.json}，表由生成器产出，**不手工改 schema.sql**。
 *
 * 三条要读的口径：
 * - **有创建者归属列，但仍是全局库**（契约 §53.2）：物品定义谁都能读、能发给角色、能各自定价，
 *   归属只决定**谁能改**——管理员可维护全部，店家只能改 / 启停自己创建的物品（否则 `40302`）；
 *   `creator_id` 为空的**历史物品只有管理员能维护**，它**不是**「公共物品」（§53.10）。
 * - **`armor_part` / `capacity` 是条件字段**：前者只在 {@code item_type = ARMOR} 时填，
 *   后者只在 {@code item_type = BACKPACK} 时填，其余类型必须为空（§26.2）。数据库不拦，
 *   属于应用层校验——因为「为空」本身也是唯一合法状态，用 CHECK 表达反而更难读。
 * - **没有价格列**：单价按「店家 × 物品 × 货币物品」写在 `T_ITEM_PRICE`（D41，
 *   §32.2）——同一件物品在不同店家可以不同价，价格不是物品定义的属性。
 *   契约 §32 起 `T_ITEM` 有 `is_currency` 标记（货币也是物品），但**仍没有余额列**：
 *   持有量 = 仓库 / 角色身上该物品的数量合计（§15 第 2 条）。
 *
 * `effects`（物品固有数值修正）**不在这张表上**：它按 Q-24 / §5.4 第 9 条写进通用属性子表
 * {@code T_ATTR_VALUE}（{@code owner_type = ITEM}、{@code attr_code} 取字典 {@code CHAR_ATTR}），
 * 见 {@link ItemService}。
 *
 * `reserve_1/2/3` 刻意不映射——本期没有对外的读写口径，映射了也只是多一处要维护的空字段
 * （与 {@code DictItemEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_ITEM")
public class ItemEntity {

    @Id
    @Column(name = "ITEM_ID", length = 32, nullable = false)
    private String itemId;

    /**
     * 创建人（契约 §53.2）：存 {@code T_USER.user_id}，**可空**。
     *
     * 可空是**兼容语义**：为空 = 本批之前创建的历史物品，只有管理员能维护；
     * 它**不等于**「公共物品」——店家对空归属的物品一律 `40302`（§53.10）。
     * 列顺序排在 {@code item_id} 之后（设计源 `t-item.json` 同步）。
     */
    @Column(name = "CREATOR_ID", length = 32)
    private String creatorId;

    @Column(name = "ITEM_NAME", length = 200)
    private String itemName;

    /** 取字典 {@code ITEM_TYPE}（{@link ItemTypes}）。写入口必须校验。 */
    @Column(name = "ITEM_TYPE", length = 64)
    private String itemType;

    /** 取字典 {@code ARMOR_PART}（{@link ArmorParts}）；**仅防具填**，其余类型留空。 */
    @Column(name = "ARMOR_PART", length = 64)
    private String armorPart;

    /** 本物品**每件**占用的体积（≥ 0）。总量按 `volume × quantity` 算（校验第 17 条）。 */
    @Column(name = "VOLUME")
    private Integer volume;

    /** 可容纳的体积上限；**仅背包填**，其余类型留空。 */
    @Column(name = "CAPACITY")
    private Integer capacity;

    @Column(name = "ITEM_DESC", length = 2000)
    private String itemDesc;

    /** 效果说明（规则相关，先用文本描述；数值部分在 {@code T_ATTR_VALUE}）。 */
    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /**
     * 使用消耗品时恢复的生命值（D53，契约 §39.2 / 应用层校验第 57 条）：
     * **0 或空 = 不治疗**；1~999；**仅 {@code item_type = CONSUMABLE} 可 > 0**，其它类型必须 0 / 空。
     *
     * 条件跨两列（类型 + 数值），数据库不拦，由 {@link ItemService} 的写入口保证。
     * 批 32 只做「治疗」一种使用效果（§39.1 不做解毒 / 加属性 / 加体力）。
     */
    @Column(name = "HEAL_AMOUNT")
    private Integer healAmount;

    /**
     * 武器提供的伤害修正值（契约 §44.2 / 应用层校验第 62 条）：
     * **`null` 归一化为 0**（= 无加成）；范围 0~999；**只有 {@code item_type = WEAPON} 可以 > 0**。
     *
     * 它**不进 `T_ATTR_VALUE`**（决策 41）：`CHAR_ATTR` 是五项角色属性的码值表，而武器伤害是行动
     * 公式里的**独立项**，塞进去会污染「有效属性 = 五项之和」的语义。它和 {@link #healAmount}
     * 是同一种形状——「0 / 空 = 无加成」归一化成一个值，条件跨两列（类型 + 数值），
     * 数据库不拦，写入口在 {@link ItemService}；读侧只有 {@code BattleService} 的武器伤害行动。
     */
    @Column(name = "WEAPON_DAMAGE")
    private Integer weaponDamage;

    /**
     * 手持方式（契约 §49.2 / 应用层校验第 65 条）：取字典 {@code HAND_HOLD_MODE}
     * （{@link HandHoldModes}）——{@code ONE_HAND}（单手）/ {@code TWO_HAND}（双手）。
     *
     * **仅 {@code item_type = WEAPON} 可填**；武器缺省 / 空 → {@code ONE_HAND}（落库与视图都归一），
     * 非武器恒 {@code NULL}（填非空 → {@code 40000}）。数据库不拦（条件跨两列），写入口在
     * {@link ItemService}；读侧 {@link CharacterItemService} 的装备判定据此推导「双手武器占两槽」。
     */
    @Column(name = "HAND_HOLD_MODE", length = 64)
    private String handHoldMode;

    /** 0 不可堆叠 / 1 可堆叠。可堆叠物品同一角色只保留一行、数量累加，且不得上槽（Q-29）。 */
    @Column(name = "STACKABLE")
    private Integer stackable;

    /**
     * 是否货币：0 不是 / 1 是（D41，契约 §32.2）。
     *
     * 与 `item_type` 是**双条件**（应用层校验第 47 条）：`is_currency = 1` ⟺ `item_type = CURRENCY`；
     * 是货币时必须体积 0、可堆叠、`capacity` / `armor_part` 留空。数据库不拦（条件本身跨四列），
     * 由 {@link ItemService} 的写入口保证；读侧（价格 / 交易）据此判定「这行是不是钱」。
     */
    @Column(name = "IS_CURRENCY")
    private Integer isCurrency;

    /**
     * 必然先手（契约 §52.2 / 应用层校验第 68 条）：**0 不声明 / 1 必然先手**；
     * `NULL`（历史行 / 未填）按 **0** 读，落库与视图都归一成 0 / 1。
     *
     * 与 {@link #weaponDamage} 是同一种形状：不是 `CHAR_ATTR` 属性、**不进有效属性**；
     * 只服务先手排序第 1 步，且判定还要求「角色已装备该物品（`HELD` + 槽位非空）+ 本定义启用」
     * （{@link com.flyfish.prd.battle.BattleService}，§52.3）。
     */
    @Column(name = "FIRST_STRIKE")
    private Integer firstStrike;

    /**
     * 是否拥有复活效果（业务规则 §32 R4）：**1 有 / 0 无**；`NULL`（历史行 / 未填）按 **0** 读。
     *
     * 语义只有一条：**生命值归 0 的角色只可被拥有复活效果的技能与物品增加生命值**。
     * 唯一判点是「治疗一个生命值 ≤ 0 的目标」：
     * {@link ItemUseService#applyUse} 读到目标生命 ≤ 0 时，`revive_effect = 1` 才允许 `heal_amount`
     * 生效；`0` 时生命值不变（物品仍消耗，回执 `healAmount = 0`）。
     * 生命值 > 0 的普通治疗不看这一列。
     */
    @Column(name = "REVIVE_EFFECT")
    private Integer reviveEffect;

    /**
     * 武器攻击距离（契约 §59 / 应用层校验第 70 条）：**仅 {@code item_type = WEAPON} 可填**；
     * 空 = 1；1~99。非武器填非空 → {@code 40000}。
     *
     * 只服务 `WEAPON_DAMAGE` 行动的距离判定（{@link com.flyfish.prd.battle.BattleService}）：
     * 目标与本行动者的**切比雪夫距离**（契约 §60.1，邻格 = 8 邻）必须 ≤ 它；
     * 空手（未装备武器）= 1。
     * **契约 §77 只放开 `use_range` 的下界，本列仍是 1~99（不放开到 0）**。
     * 数据库不拦（条件跨两列），写入口在 {@link ItemService}。
     */
    @Column(name = "ATTACK_RANGE")
    private Integer attackRange;

    /**
     * 物品使用距离（契约 §59 / 应用层校验第 70 条；下界见契约 §77 / 业务规则 §34）：
     * 空 = 1；**0~99**，**任何物品类型都可填**。
     *
     * 只服务 `ITEM_USE` 行动的距离判定；对自身使用恒合法（距离 0）。
     * **`0 = 只可以作用于自身`**：释放点只能是使用者所在格，距离 ≥ 1 → `40949`。
     * 数据库不拦，写入口在 {@link ItemService}。
     */
    @Column(name = "USE_RANGE")
    private Integer useRange;

    /**
     * 作用距离（契约 §76.1 / 业务规则 §33 R1）：**0~99**；`NULL`（历史行 / 未填）按 **0** 读。
     * **任何物品类型都可填**（与 {@link #useRange} 同一条：它不是武器条件字段）。
     *
     * 语义：作用范围 = 与释放点**切比雪夫距离 `max(|行差|, |列差|)` ≤ 作用距离**的地图格
     * （0 = 只作用释放点这一格，即旧单目标行为；1 = 3×3；2 = 5×5）。
     * 只服务 `ITEM_USE` 的作用集合解析（{@code BattleService}）；数据库不拦，写入口在 {@link ItemService}。
     */
    @Column(name = "EFFECT_RANGE")
    private Integer effectRange;

    /**
     * 物品图标图片地址（默认素材通用规则 §25 R2 / R3）：**可空**，存的就是"用户填了什么"。
     *
     * 为空 / 空白 = 用默认物品图标；默认图**按 `item_type` 挑**（七个码值各一张，未知落通用兜底图），
     * 选图与补值都在读侧（{@link com.flyfish.prd.asset.DefaultAssets#itemIconUrl}，§25 R3）——
     * 否则以后换默认图或改映射，历史物品不会跟着变。列顺序在设计源里是 `use_range` 之后、`status` 之前。
     */
    @Column(name = "ICON_URL", length = 500)
    private String iconUrl;

    /** 取字典 {@code ENABLE_STATUS}（{@link ItemStatuses}）。新定义的默认值是启用。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ItemEntity() {
    }

    /** 新建一个物品定义：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static ItemEntity create(String itemId, LocalDateTime now) {
        ItemEntity item = new ItemEntity();
        item.itemId = itemId;
        item.createdAt = now;
        item.updatedAt = now;
        return item;
    }

    public String getItemId() {
        return itemId;
    }

    public String getCreatorId() {
        return creatorId;
    }

    public void setCreatorId(String creatorId) {
        this.creatorId = creatorId;
    }

    public String getItemName() {
        return itemName;
    }

    public void setItemName(String itemName) {
        this.itemName = itemName;
    }

    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public String getArmorPart() {
        return armorPart;
    }

    public void setArmorPart(String armorPart) {
        this.armorPart = armorPart;
    }

    public Integer getVolume() {
        return volume;
    }

    public void setVolume(Integer volume) {
        this.volume = volume;
    }

    public Integer getCapacity() {
        return capacity;
    }

    public void setCapacity(Integer capacity) {
        this.capacity = capacity;
    }

    public String getItemDesc() {
        return itemDesc;
    }

    public void setItemDesc(String itemDesc) {
        this.itemDesc = itemDesc;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
    }

    public Integer getHealAmount() {
        return healAmount;
    }

    public void setHealAmount(Integer healAmount) {
        this.healAmount = healAmount;
    }

    public Integer getWeaponDamage() {
        return weaponDamage;
    }

    public void setWeaponDamage(Integer weaponDamage) {
        this.weaponDamage = weaponDamage;
    }

    public String getHandHoldMode() {
        return handHoldMode;
    }

    public void setHandHoldMode(String handHoldMode) {
        this.handHoldMode = handHoldMode;
    }

    public Integer getStackable() {
        return stackable;
    }

    public void setStackable(Integer stackable) {
        this.stackable = stackable;
    }

    public Integer getIsCurrency() {
        return isCurrency;
    }

    public void setIsCurrency(Integer isCurrency) {
        this.isCurrency = isCurrency;
    }

    public Integer getFirstStrike() {
        return firstStrike;
    }

    public void setFirstStrike(Integer firstStrike) {
        this.firstStrike = firstStrike;
    }

    public Integer getReviveEffect() {
        return reviveEffect;
    }

    public void setReviveEffect(Integer reviveEffect) {
        this.reviveEffect = reviveEffect;
    }

    public Integer getAttackRange() {
        return attackRange;
    }

    public void setAttackRange(Integer attackRange) {
        this.attackRange = attackRange;
    }

    public Integer getUseRange() {
        return useRange;
    }

    public void setUseRange(Integer useRange) {
        this.useRange = useRange;
    }

    public Integer getEffectRange() {
        return effectRange;
    }

    public void setEffectRange(Integer effectRange) {
        this.effectRange = effectRange;
    }

    public String getIconUrl() {
        return iconUrl;
    }

    public void setIconUrl(String iconUrl) {
        this.iconUrl = iconUrl;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
