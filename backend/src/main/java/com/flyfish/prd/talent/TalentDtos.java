package com.flyfish.prd.talent;

import com.flyfish.prd.asset.DefaultAssets;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 天赋定义接口的传输对象（批次 29，契约 §36.3）。
 *
 * 与其它定义表一致的纪律：
 *
 * 1. **入参里没有 `status`**：新建恒启用，启停是独立的 `enable` / `disable` 端点；
 *    也没有 `talentId`（主键服务端生成），没有 `effects` 之外的推导字段。
 * 2. **不挂 Bean Validation**：字段错误统一报 `40000`，而「名称 → 描述 → 效果说明 → 类型 →
 *    等级 → 效果」是契约 §36.4 的顺序；交给 {@code @NotBlank} / {@code @Size} 会把顺序交给框架
 *    （与 {@code ItemDtos} / {@code RaceDtos} 同一条理由）。
 *
 * `effects` 的形状与物品定义同形（`{attrCode, numValue}`）：属性码取字典 {@code CHAR_ATTR}，
 * 数值可为负；落库在 {@code T_ATTR_VALUE}（{@code owner_type = TALENT}）。
 *
 * 天赋图标 `iconUrl`：**可选、≤ 500、空白 = 用默认天赋图标**。规则正本是
 * `docs/业务规则契约.md` **§25 默认素材的通用规则**（R1 上传或默认二选一 / R2 默认图随程序分发 /
 * R3 默认值不落库、读侧解析 / R4 是否默认必须可区分 / R5 由界面保证不强制必填）——库里的
 * {@code T_TALENT.icon_url} 只存用户填的值，{@code TalentView.iconUrl} 给的是**生效值**
 * （永不为 `null`），另用 {@code iconIsDefault} 说清楚"这个值是不是默认图"。
 * 前端靠这对字段决定「显示哪张图」与「按钮写'使用默认图标'还是'恢复默认'」。
 */
public final class TalentDtos {

    private TalentDtos() {
    }

    /** `effects` 的一项：属性码 + 数值（与物品定义 §26.2 同形）。 */
    public record EffectInput(String attrCode, Integer numValue) {
    }

    /** 出参里的一项效果（与入参同形）。 */
    public record EffectView(String attrCode, Integer numValue) {
    }

    /**
     * 建 / 改天赋定义（**POST 与 PUT 同一套字段**，契约 §36.3）。
     *
     * 因此 PUT 是**整体替换**：名称 / 类型 / 等级必填，描述 / 效果说明不传即清空，
     * `effects` 不传 = 这件天赋没有固有修正（清空），不是"这一项不改"。
     * 不收 `status`（启停走独立端点）。
     *
     * 批次 47（契约 §52.5）加 `firstStrike`：**可选、缺省 0**、只收 0 / 1（否则 `40000`，
     * 应用层校验第 68 条）；同一条「整体替换」语义——PUT 不传即回到 0（不声明必然先手）。
     *
     * `iconUrl` 落在 `firstStrike` 之后、`effects` 之前：它不参与任何校验联动，位置只影响可读性；
     * **但 PUT 是整体替换**，不传它就等于「改回默认天赋图标」（默认素材通用规则 §25 R1：
     * 用默认是可撤销的选择），这一点与 `firstStrike` 不传即回到 0 同源。
     */
    public record SaveTalentRequest(
            String talentName,
            String talentDesc,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            Integer firstStrike,
            /** 天赋图标地址，**可选**；不传 / `null` / 空串都等于「用默认天赋图标」（§25 R3 / R5）。 */
            String iconUrl,
            List<EffectInput> effects) {
    }

    /**
     * 天赋定义视图：字段顺序与契约 §36.3 的 `TalentView` 一致（10 项，`effects` 在其间）；
     * 批次 47（契约 §52.5）加 `firstStrike`（按列顺序落在 `effects` 与 `status` 之间），共 11 项；
     * 加 `iconUrl` + `iconIsDefault` 两项（落在 `effects` 之后、`firstStrike` 之前，接口形状见
     * `docs/接口契约.md` 的天赋定义端点），共 13 项。
     *
     * 接口契约 §68.2 加 `creatorId`，按列顺序**插在 `talentId` 之后**，共 **14 项**
     * （与 `ItemView` 的 `creatorId` 同一位置口径）。它是**可空**的：`null` = 归属列引入之前
     * 的历史天赋 / 平台官方内容，只有管理员能维护；前端据此决定是否显示「编辑 / 停用 / 启用」，
     * 判定口径是 `isAdmin || talent.creatorId === 当前用户 userId`（接口契约 §68.3 / 业务规则契约 §26 R1）。
     *
     * `iconUrl` 是**生效值**（默认素材通用规则 §25 R4：**永不为 null**），`iconIsDefault` 说它是不是默认图。
     * 逐字保留"生效值"这个措辞：它不是 `T_TALENT.icon_url` 的直读——库里为 `null` / 空串时，
     * 这里给的是 `DefaultAssets.defaultTalentIconUrl()`。两者分开，前端才知道该显示哪张图，
     * 以及"恢复默认"按钮要不要显示。
     */
    public record TalentView(
            String talentId,
            /** 创建者（存 `T_TALENT.creator_id`）；`null` = 历史天赋 / 平台官方内容，只有管理员能维护。 */
            String creatorId,
            String talentName,
            String talentDesc,
            String talentType,
            Integer talentLevel,
            String effectDesc,
            List<EffectView> effects,
            /** 图标**生效值**：自定义图标，或者服务端补上的默认天赋图标地址（永不为 `null`，§25 R4）。 */
            String iconUrl,
            /** `true` = 这个天赋**没有**自定义图标，`iconUrl` 是默认图（§25 R4）。 */
            boolean iconIsDefault,
            Integer firstStrike,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {

        static TalentView of(TalentEntity talent, List<EffectView> effects) {
            return new TalentView(
                    talent.getTalentId(), talent.getCreatorId(),
                    talent.getTalentName(), talent.getTalentDesc(),
                    talent.getTalentType(), talent.getTalentLevel(), talent.getEffectDesc(), effects,
                    // 生效值 + 是否默认（§25 R3 / R4）。**解析只走 DefaultAssets**，
                    // 不在这里重写"空白就补默认图"的判断——那正是 DefaultAssets 存在要消掉的东西。
                    DefaultAssets.talentIconUrl(talent.getIconUrl()),
                    DefaultAssets.isDefaultTalentIcon(talent.getIconUrl()),
                    // 视图口径：NULL（历史行 / 未填）→ 0，前端不必区分 null 与 0（契约 §52.5）
                    talent.getFirstStrike() == null ? 0 : talent.getFirstStrike(),
                    talent.getStatus(), talent.getCreatedAt(), talent.getUpdatedAt());
        }
    }
}
