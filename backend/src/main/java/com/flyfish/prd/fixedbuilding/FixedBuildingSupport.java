package com.flyfish.prd.fixedbuilding;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「固定物建筑」判定与地图占格支持（D162，契约 §132）。
 *
 * <p>固定物建筑是 T_CHARACTER.character_kind = FIXED_BUILDING 的一种角色卡
 * （NPC 角色卡的特殊种类）。它在战役里的特殊语义全部落在这里，避免每个调用点各写一份 SQL：
 *
 * <ul>
 *   <li>不参与行动顺序、不写回合动作记录、不参战（见 BattleService）；</li>
 *   <li>不可被对话（SAY 目标校验）与不可被复活（物品 / 技能加血闸门）；</li>
 *   <li>所在格不受地图通行属性影响；<b>死亡后</b>其它角色可以通行它所占的格。</li>
 * </ul>
 *
 * <p>「死亡」沿用既有鬼魂态度量：本战役 combat_status = UNFIGHTABLE
 * （生命值归 0 时由伤害结算 / 增减益即时结算置位，与业务规则 §32 R1 同一口径）。
 * 固定物建筑由战役入口创建，现实里只会落在一个战役里。
 */
@Component
public class FixedBuildingSupport {

    /** 角色类别码值（与 CharacterKinds 同源，这里只用字面量避免包间依赖方向倒挂）。 */
    public static final String KIND = "FIXED_BUILDING";

    private final JdbcTemplate jdbc;

    public FixedBuildingSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 这张<b>战役角色卡</b>是不是固定物建筑。 */
    public boolean isFixedBuildingCampaignCharacter(String campaignCharacterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            return false;
        }
        List<String> kinds = jdbc.queryForList(
                "select c.character_kind from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " where cc.campaign_character_id = ?",
                String.class, campaignCharacterId);
        return !kinds.isEmpty() && KIND.equals(kinds.get(0));
    }

    /** 这张<b>角色卡</b>是不是固定物建筑。 */
    public boolean isFixedBuildingCharacter(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return false;
        }
        List<String> kinds = jdbc.queryForList(
                "select character_kind from public.t_character where character_id = ?",
                String.class, characterId);
        return !kinds.isEmpty() && KIND.equals(kinds.get(0));
    }

    /** 角色卡在给定战役里是不是「已死亡的固定物建筑」；campaignId 为空 = 任一战役不可战斗即算。 */
    public boolean isDeadFixedBuildingOf(String characterId, String campaignId) {
        if (characterId == null || characterId.isBlank()) {
            return false;
        }
        String sql = "select count(*) from public.t_campaign_character cc"
                + " join public.t_character c on c.character_id = cc.character_id"
                + " where cc.character_id = ? and c.character_kind = ?"
                + " and cc.combat_status = 'UNFIGHTABLE'"
                + (campaignId == null || campaignId.isBlank() ? "" : " and cc.campaign_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(characterId);
        args.add(KIND);
        if (campaignId != null && !campaignId.isBlank()) {
            args.add(campaignId);
        }
        Integer dead = jdbc.queryForObject(sql, Integer.class, args.toArray());
        return dead != null && dead > 0;
    }

    /** 这一格是不是「已死亡固定物建筑」所在格（对其它角色视为可通行、且不算被占）。 */
    public boolean isCellOfDeadFixedBuilding(String mapId, int rowNo, int colNo, String campaignId) {
        return deadBuildingCells(mapId, campaignId).contains(coordKey(rowNo, colNo));
    }

    /** 战役角色卡是不是「已死亡的固定物建筑」（= 固定物建筑 + 本战役不可战斗）。 */
    public boolean isDeadFixedBuilding(String campaignCharacterId) {
        if (!isFixedBuildingCampaignCharacter(campaignCharacterId)) {
            return false;
        }
        Integer dead = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character"
                        + " where campaign_character_id = ? and combat_status = 'UNFIGHTABLE'",
                Integer.class, campaignCharacterId);
        return dead != null && dead > 0;
    }

    /**
     * 本图上「已死亡的固定物建筑」所占的格子坐标键集合。
     *
     * <p>这些格子对<b>其它角色</b>视为可通行，并且不再计入「同格已被别的角色占着」；
     * 对移动者自己仍按普通占位处理（原地重放不该被自己判成占位）。
     */
    public Set<Long> deadBuildingCells(String mapId) {
        return deadBuildingCells(mapId, null);
    }

    /** 同上，可指定战役（null / 空白 = 任一战役里不可战斗即算）。 */
    public Set<Long> deadBuildingCells(String mapId, String campaignId) {
        if (mapId == null || mapId.isBlank()) {
            return Set.of();
        }
        String sql = "select p.row_no, p.col_no from public.t_character_position p"
                + " join public.t_character c on c.character_id = p.character_id"
                + " where p.map_id = ? and p.status = 'ON_MAP' and c.character_kind = ?"
                + " and exists (select 1 from public.t_campaign_character cc"
                + "   where cc.character_id = p.character_id and cc.combat_status = 'UNFIGHTABLE'"
                + (campaignId == null || campaignId.isBlank() ? "" : " and cc.campaign_id = ?") + ")";
        List<Object> args = new ArrayList<>();
        args.add(mapId);
        args.add(KIND);
        if (campaignId != null && !campaignId.isBlank()) {
            args.add(campaignId);
        }
        Set<Long> keys = new HashSet<>();
        jdbc.query(sql, (java.sql.ResultSet rs) -> {
            keys.add(coordKey(rs.getInt("row_no"), rs.getInt("col_no")));
        }, args.toArray());
        return keys;
    }

    /** 坐标键（与 MovementManager 的私有实现同构；行号在高 32 位）。 */
    public static long coordKey(int rowNo, int colNo) {
        return ((long) rowNo << 32) ^ (colNo & 0xffffffffL);
    }
}
