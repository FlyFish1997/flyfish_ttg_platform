package com.flyfish.prd.ai.decision;

import com.flyfish.prd.battle.BattleActionTypes;
import com.flyfish.prd.battle.BattleDtos;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.SkillCastService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 决策协议 v2.0 的 AI 行动执行入口（PRD-08）：把模型返回的工具名 + 参数对象校验并映射为
 * {@link BattleDtos.BattleActionRequest}，再交给 {@link BattleService#executeAiCampaignAction}。
 *
 * <p>本类不开启事务；行动引擎方法自带 {@code @Transactional}，业务拒绝时该事务整体回滚，
 * 本类在事务外捕获 {@link BizException} 并返回可读失败结果，供决策循环生成 feedback。
 * AI 操作者固定为 {@code SYSTEM}，不记为店家代打。
 */
@Service
public class AiDecisionActionExecutor {

    private static final String SYSTEM_OPERATOR = com.flyfish.prd.operationlog.OperationLogActions.SYSTEM_OPERATOR;

    private final BattleService battleService;
    private final JdbcTemplate jdbc;
    private final SkillCastService skillCastService;

    public AiDecisionActionExecutor(BattleService battleService, JdbcTemplate jdbc, SkillCastService skillCastService) {
        this.battleService = battleService;
        this.jdbc = jdbc;
        this.skillCastService = skillCastService;
    }

    public record AiActionResult(boolean success, String actionId, String actionType,
                                 Integer errorCode, String message) {
        public static AiActionResult ok(BattleDtos.BattleActionView view) {
            return new AiActionResult(true, view.actionId(), view.actionType(), null, null);
        }

        public static AiActionResult fail(Integer code, String message) {
            return new AiActionResult(false, null, null, code, message);
        }
    }

    /** 执行一个工具调用；任何参数或规则拒绝均转为失败结果，不向调用方抛出业务异常。 */
    public AiActionResult execute(String campaignId, String actorCampaignCharacterId,
                                  String toolName, Map<String, Object> arguments) {
        try {
            BattleDtos.BattleActionRequest request = mapRequest(actorCampaignCharacterId, toolName, arguments);
            BattleDtos.BattleActionView view = battleService.executeAiCampaignAction(
                    campaignId, actorCampaignCharacterId, request);
            return AiActionResult.ok(view);
        } catch (BizException e) {
            return AiActionResult.fail(e.errorCode().code(), e.getMessage());
        } catch (RuntimeException e) {
            return AiActionResult.fail(ErrorCode.INTERNAL.code(),
                    "AI 行动执行异常：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    private BattleDtos.BattleActionRequest mapRequest(String actor, String toolName, Map<String, Object> rawArgs) {
        if (toolName == null || toolName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "工具名不能为空");
        }
        Map<String, Object> args = rawArgs == null ? Map.of() : rawArgs;
        return switch (toolName) {
            case "move" -> mapMove(actor, args);
            case "attack" -> mapAttack(actor, args);
            case "use_item" -> mapUseItem(actor, args);
            case "use_skill" -> mapUseSkill(actor, args);
            case "dialogue" -> mapDialogue(actor, args);
            case "explore" -> mapNoArg(actor, BattleActionTypes.EXPLORE, args, "explore");
            case "give_item" -> mapGiveItem(actor, args);
            case "end_turn" -> mapNoArg(actor, BattleActionTypes.END_TURN, args, "end_turn");
            default -> throw new BizException(ErrorCode.PARAM_INVALID, "工具不在本次支持的范围内：" + toolName);
        };
    }

    private BattleDtos.BattleActionRequest mapMove(String actor, Map<String, Object> args) {
        onlyKeys(args, "move", Set.of("toRowNo", "toColNo"));
        return request(BattleActionTypes.MOVE, actor, requiredInt(args, "toRowNo", "move"),
                requiredInt(args, "toColNo", "move"), null, null, null, null, null, null, null, null);
    }

    private BattleDtos.BattleActionRequest mapAttack(String actor, Map<String, Object> args) {
        onlyKeys(args, "attack", Set.of("targetCampaignCharacterId", "characterItemId"));
        String target = requiredText(args, "targetCampaignCharacterId", "attack");
        String item = optionalText(args, "characterItemId", "attack");
        return request(BattleActionTypes.WEAPON_DAMAGE, actor, null, null, target, null, item, null,
                null, null, null, null);
    }

    private BattleDtos.BattleActionRequest mapUseItem(String actor, Map<String, Object> args) {
        onlyKeys(args, "use_item", Set.of("characterItemId", "targetCampaignCharacterId", "releaseRowNo", "releaseColNo"));
        String item = requiredText(args, "characterItemId", "use_item");
        String target = optionalText(args, "targetCampaignCharacterId", "use_item");
        int[] release = releasePair(args, "use_item");
        return request(BattleActionTypes.ITEM_USE, actor, null, null, target, null, item, null,
                release == null ? null : release[0], release == null ? null : release[1], null, null);
    }

    private BattleDtos.BattleActionRequest mapUseSkill(String actor, Map<String, Object> args) {
        onlyKeys(args, "use_skill", Set.of("skillId", "targetCampaignCharacterId", "releaseRowNo", "releaseColNo", "costItems"));
        String skillId = requiredText(args, "skillId", "use_skill");
        String target = optionalText(args, "targetCampaignCharacterId", "use_skill");
        int[] release = releasePair(args, "use_skill");
        List<CharacterAbilityDtos.CostItemChoice> costItems = costItems(args);
        String actionType = resolveSkillActionType(skillId, target, release);
        return request(actionType, actor, null, null, target, skillId, null, null,
                release == null ? null : release[0], release == null ? null : release[1], costItems, null);
    }

    /** 纯伤害、无物品消耗、无增减益 / 属性状态效果且明确给了目标的技能走 SKILL_DAMAGE；其余（含范围显式点、带消耗或增益）走统一的 SKILL_CAST。 */
    private String resolveSkillActionType(String skillId, String target, int[] release) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select damage_value from public.t_skill where skill_id = ?", skillId);
        if (rows.isEmpty()) {
            return BattleActionTypes.SKILL_CAST;    // 交由引擎报 40423
        }
        Object rawDamage = rows.get(0).get("DAMAGE_VALUE");
        int damage = rawDamage instanceof Number n ? n.intValue() : 0;
        if (damage <= 0 || target == null || target.isBlank()) {
            return BattleActionTypes.SKILL_CAST;
        }
        if (skillCastService.hasBuffRows(skillId)) {
            return BattleActionTypes.SKILL_CAST;
        }
        Integer attrEffects = jdbc.queryForObject(
                "select count(*) from public.t_attr_value where owner_type = 'SKILL' and owner_id = ? and status = 'ENABLED'",
                Integer.class, skillId);
        if (attrEffects != null && attrEffects > 0) {
            return BattleActionTypes.SKILL_CAST;
        }
        Integer costRows = jdbc.queryForObject(
                "select count(*) from public.t_skill_cost where skill_id = ?", Integer.class, skillId);
        return costRows != null && costRows > 0 ? BattleActionTypes.SKILL_CAST : BattleActionTypes.SKILL_DAMAGE;
    }

    private BattleDtos.BattleActionRequest mapDialogue(String actor, Map<String, Object> args) {
        onlyKeys(args, "dialogue", Set.of("sayText", "targetCampaignCharacterId"));
        Object raw = args.get("sayText");
        if (!(raw instanceof String sayText)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "dialogue 参数 sayText 必须是字符串");
        }
        String target = optionalText(args, "targetCampaignCharacterId", "dialogue");
        return request(BattleActionTypes.SAY, actor, null, null, target, null, null, sayText,
                null, null, null, null);
    }

    private BattleDtos.BattleActionRequest mapGiveItem(String actor, Map<String, Object> args) {
        onlyKeys(args, "give_item", Set.of("characterItemId", "targetCampaignCharacterId", "quantity"));
        String item = requiredText(args, "characterItemId", "give_item");
        String target = requiredText(args, "targetCampaignCharacterId", "give_item");
        int quantity = requiredInt(args, "quantity", "give_item");
        return request(BattleActionTypes.GIVE_ITEM, actor, null, null, target, null, item, null,
                null, null, null, quantity);
    }

    private BattleDtos.BattleActionRequest mapNoArg(String actor, String actionType, Map<String, Object> args, String toolName) {
        onlyKeys(args, toolName, Set.of());
        return request(actionType, actor, null, null, null, null, null, null, null, null, null, null);
    }

    private BattleDtos.BattleActionRequest request(String actionType, String actor, Integer toRow, Integer toCol,
                                                   String target, String skillId, String characterItemId, String sayText,
                                                   Integer releaseRow, Integer releaseCol,
                                                   List<CharacterAbilityDtos.CostItemChoice> costItems, Integer quantity) {
        return new BattleDtos.BattleActionRequest(actionType, actor, toRow, toCol, target, skillId,
                characterItemId, sayText, false, null, releaseRow, releaseCol, costItems, quantity);
    }

    private void onlyKeys(Map<String, Object> args, String toolName, Set<String> allowed) {
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        toolName + " 不接受参数 " + key);
            }
        }
    }

    private String requiredText(Map<String, Object> args, String key, String toolName) {
        Object raw = args.get(key);
        if (!(raw instanceof String value) || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    toolName + " 必填字符串参数 " + key + " 缺失或不合法");
        }
        return value.trim();
    }

    private String optionalText(Map<String, Object> args, String key, String toolName) {
        Object raw = args.get(key);
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String value)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    toolName + " 参数 " + key + " 必须是字符串");
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private int requiredInt(Map<String, Object> args, String key, String toolName) {
        if (!args.containsKey(key) || args.get(key) == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    toolName + " 必填整数参数 " + key + " 缺失");
        }
        return intValue(args.get(key), toolName + " 参数 " + key);
    }

    private Integer optionalInt(Map<String, Object> args, String key, String toolName) {
        Object raw = args.get(key);
        return raw == null ? null : intValue(raw, toolName + " 参数 " + key);
    }

    private int intValue(Object raw, String label) {
        if (raw instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isFinite(d) && d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                return (int) d;
            }
        }
        throw new BizException(ErrorCode.PARAM_INVALID, label + " 必须是整数");
    }

    private int[] releasePair(Map<String, Object> args, String toolName) {
        Integer row = optionalInt(args, "releaseRowNo", toolName);
        Integer col = optionalInt(args, "releaseColNo", toolName);
        if ((row == null) != (col == null)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "releaseRowNo / releaseColNo 必须成对给");
        }
        return row == null ? null : new int[] {row, col};
    }

    private List<CharacterAbilityDtos.CostItemChoice> costItems(Map<String, Object> args) {
        Object raw = args.get("costItems");
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof List<?> list)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "costItems 必须是数组");
        }
        List<CharacterAbilityDtos.CostItemChoice> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> rawMap)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "costItems 的每一项必须是对象");
            }
            Map<String, Object> map = new LinkedHashMap<>();
            rawMap.forEach((k, v) -> map.put(String.valueOf(k), v));
            onlyKeys(map, "costItems", Set.of("skillCostId", "characterItemId"));
            String skillCostId = requiredText(map, "skillCostId", "costItems");
            String characterItemId = requiredText(map, "characterItemId", "costItems");
            result.add(new CharacterAbilityDtos.CostItemChoice(skillCostId, characterItemId));
        }
        return result;
    }
}
