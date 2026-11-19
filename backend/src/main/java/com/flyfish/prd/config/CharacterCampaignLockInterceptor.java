package com.flyfish.prd.config;

import com.flyfish.prd.character.CharacterCampaignLockService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 战役中的角色卡：战役外的管理界面不得改 **物品 / 装备 / 技能 / 天赋**（2026-11-14，D122 / 契约 §91.9）。
 *
 * <p>只做**贴标签**：路径与方法在这类算「卡级管理写」，再把判定交给
 * {@link CharacterCampaignLockService#assertAdjustable(String, String)}——四条锁住条件与放行口径
 * 都在那个类里，避免两处各写一份。
 *
 * <p><b>锁哪些写</b>（都是 POST，卡级写端点没有 PUT / DELETE）：
 * <ul>
 *   <li>`POST /api/characters/{id}/items`（加物品）；</li>
 *   <li>`POST /api/characters/{id}/items/{ci}/equip|unequip|remove`；</li>
 *   <li>`POST /api/characters/{id}/skills`（授予）；</li>
 *   <li>`POST /api/characters/{id}/skills/{cs}/revoke`（解除授予，契约 §94 起替代 equip / unequip）；</li>
 *   <li>`POST /api/characters/{id}/talents`（授予）；</li>
 *   <li>`POST /api/characters/{id}/talents/{ct}/revoke`（解除授予，契约 §94 起替代 enable / disable）；</li>
 *   <li>`POST /api/characters/{id}/abilities/refresh`（刷新同步也是改天赋 / 技能行）。</li>
 * </ul>
 *
 * <p><b>批次 110 追加</b>：`.../skills/{cs}/revoke`、`.../talents/{ct}/revoke`（**解除授予**）走**更严的**判定——
 * 玩家卡在战役中时**即使带匹配的 campaignId 也拒绝**（用户口径：战役中不允许解除天赋、技能；
 * 契约 §102 / 业务规则 §54）。
 *
 * <p><b>刻意不锁</b>：`/items/{ci}/use` 与 `/skills/{cs}/cast`——它们是**使用**（消耗 / 施放），
 * 不是「调整」；战役内的正确路径本来就是战役动作 `ITEM_USE` / `SKILL_CAST`（D122 第一部分）。
 * 把头两个也锁住会把「战役外使用」的语义偷偷改掉，超出本批范围。
 *
 * <p>立绘不在拦截器里：它要比较请求体里的 `portraitUrl` 与库里的值，拦不到 body——
 * 判定落在 {@code CharacterService#updateOfKind}。
 */
@Component
public class CharacterCampaignLockInterceptor implements HandlerInterceptor {

    /**
     * `/api/characters/{characterId}/{items|skills|talents}[/{rowId}[/{action}]]`。
     *
     * <p>`action` 只认管理动作：`equip|unequip|remove|enable|disable|revoke`。同一层级的
     * `use` / `cast` 因此不会命中（它们是「使用」而非「调整」）。
     */
    private static final Pattern LOCKED_CARD_WRITE = Pattern.compile(
            "^/api/characters/([^/]+)/(items|skills|talents)(?:/[^/]+)?"
                    + "(?:/(equip|unequip|remove|enable|disable|revoke))?$");

    /** `/api/characters/{characterId}/abilities/refresh`（刷新同步会改行）。 */
    private static final Pattern LOCKED_ABILITY_REFRESH = Pattern.compile(
            "^/api/characters/([^/]+)/abilities/refresh$");

    /**
     * **解除授予**（批次 110 / 契约 §102 / 业务规则 §54）：玩家卡在战役中时，即使带匹配的 `campaignId`
     * 也不放行——所以单独一条更严的路径，走
     * {@link CharacterCampaignLockService#assertAdjustableIgnoringCampaign(String)}。
     */
    private static final Pattern STRICT_REVOKE = Pattern.compile(
            "^/api/characters/([^/]+)/(skills|talents)/[^/]+/revoke$");

    private final CharacterCampaignLockService lockService;

    public CharacterCampaignLockInterceptor(CharacterCampaignLockService lockService) {
        this.lockService = lockService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!"POST".equals(request.getMethod())) {
            return true;
        }
        String uri = request.getRequestURI();
        // 解除授予：战役内也不放行（不认 campaignId）——必须先于通用匹配判
        Matcher strictRevoke = STRICT_REVOKE.matcher(uri);
        if (strictRevoke.matches()) {
            lockService.assertAdjustableIgnoringCampaign(strictRevoke.group(1));
            return true;
        }
        String characterId = matchedCharacterId(uri);
        if (characterId == null) {
            return true;
        }
        // 战役上下文 = 查询参数 campaignId（战役页传、战役外的管理界面不传）
        lockService.assertAdjustable(characterId, request.getParameter("campaignId"));
        return true;
    }

    /** 这条路径算不算卡级管理写；算就返回 `{characterId}`，不算返回 `null`。 */
    private static String matchedCharacterId(String uri) {
        Matcher cardWrite = LOCKED_CARD_WRITE.matcher(uri);
        if (cardWrite.matches()) {
            return cardWrite.group(1);
        }
        Matcher refresh = LOCKED_ABILITY_REFRESH.matcher(uri);
        if (refresh.matches()) {
            return refresh.group(1);
        }
        return null;
    }
}
