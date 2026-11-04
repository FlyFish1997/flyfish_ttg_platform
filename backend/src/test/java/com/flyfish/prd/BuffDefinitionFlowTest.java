package com.flyfish.prd;

import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.buff.BuffGroupGate;
import com.flyfish.prd.buff.BuffService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 增减益**定义模块**的端到端测试（接口契约 §70.3 / §70.4 / §70.5，业务规则契约 §28 R1–R3；
 * 批次 71 / D74）。
 *
 * 与同批另外两个测试类的分工：
 * - {@code MapCellBuffFlowTest}（地图格挂靠 + 组闸的**调用点**）与
 *   {@code CampaignBuffFlowTest}（战役施加 + 回合递减）守的是本批的模板层 / 实例层；
 * - 本类只守**定义层**：6 个端点、定义层校验（应用层校验**第 84 条**）、可见范围、
 *   以及组闸本体（第 85 条的**唯一实现**）。
 *
 * 每条判据都成对做（正控 + 负控）：本批最典型的坏实现是「一律放行」或「一律拒绝」，
 * 只测一头的话两种坏实现都能绿。
 *
 * ## 为什么组闸在本类直测组件
 *
 * 组闸的**唯一调用点**是地图模块的挂靠端点（契约 §70.5 末条：作用点只有一个），
 * 那个端点由另一个成员在同一批次里实现、测试也归他。本类如果去地图接口上验，
 * 验到的会是「地图模块有没有调它」而不是「这条规则判得对不对」——两件事分开测才对得上。
 * 所以这里直接注入 {@link BuffGroupGate} 打四种情形（同组 / 异组 / 管理员建 / 空归属），
 * 调用点的串联由 {@code MapCellBuffFlowTest} 覆盖。
 *
 * 数据用 {@link AbstractApiTest#suffix} 隔离（所有子类共用一个库）：只断言「我造的在 / 不在」。
 */
class BuffDefinitionFlowTest extends AbstractApiTest {

    @Autowired
    private BuffService buffService;

    @Autowired
    private BuffGroupGate buffGroupGate;

    // ==================== 建 + 查 + 改 ====================

    /**
     * 建 → 查 → 改的完整往返，重点是**`effects` 整体替换后旧行真的删干净了**。
     *
     * 只断言响应里的 `effects` 不够：删旧行漏掉时，响应也会是新的（视图按定义读的是新行），
     * 但库里会留下孤儿行——战役实例按定义展开效果时就会多算一份。所以直接数 `t_buff_effect` 的行数。
     */
    @Test
    void createReadUpdateReplacesEffectsWholly() {
        String shop = createShopInGroup("it_buff_c_" + suffix, null);
        String shopId = userIdOf(shop);

        // 建：两条效果行，一条即时结算（生命值）、一条持续修正（力量 +3）
        Map<String, Object> body = buffBody("毒沼-" + suffix, "DEBUFF");
        body.put("buffDesc", "踩上去就掉血");
        body.put("effectDesc", "每回合扣血");
        body.put("durationRounds", 3);
        body.put("effects", List.of(
                effect("HEALTH_POINT", null, -5),
                effect("ATTR", "STRENGTH", 3)));

        Map<String, Object> created = data(post("/api/buffs", body, shop));
        String buffId = created.get("buffId").toString();
        assertThat(created.get("creatorId")).as("新建时 creator_id = 调用者").isEqualTo(shopId);
        assertThat(created.get("buffName")).isEqualTo("毒沼-" + suffix);
        assertThat(created.get("buffCategory")).isEqualTo("DEBUFF");
        assertThat(created.get("buffCategoryLabel")).as("字典标签").isEqualTo("减益");
        assertThat(created.get("durationRounds")).isEqualTo(3);
        assertThat(created.get("status")).as("新建恒启用").isEqualTo("ENABLED");
        assertThat(created.get("buffDesc")).isEqualTo("踩上去就掉血");
        assertThat(created.get("effectDesc")).isEqualTo("每回合扣血");
        assertThat(effectsOf(created)).hasSize(2);
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_buff where buff_id = ?", String.class, buffId))
                .as("creator_id 必须真的落库").isEqualTo(shopId);

        // 详情：形状与创建响应一致（不是只在创建时塞值）
        Map<String, Object> detail = data(get("/api/buffs/" + buffId, shop));
        assertThat(detail.get("buffId")).isEqualTo(buffId);
        assertThat(effectsOf(detail)).hasSize(2);

        // 列表里也能看到（带 effects，不靠前端再打一次）
        Map<String, Object> listed = dataList(get("/api/buffs", shop)).stream()
                .filter(row -> buffId.equals(row.get("buffId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里应有刚建的增减益 " + buffId));
        assertThat(listed.get("creatorId")).isEqualTo(shopId);
        assertThat(effectsOf(listed)).hasSize(2);

        // 改：整体替换成一条完全不同的效果
        Map<String, Object> update = buffBody("毒沼改名-" + suffix, "BUFF");
        update.put("durationRounds", 7);
        update.put("effects", List.of(effect("SPIRIT_POINT", null, 4)));
        Map<String, Object> updated = data(put("/api/buffs/" + buffId, update, shop));
        assertThat(updated.get("buffName")).isEqualTo("毒沼改名-" + suffix);
        assertThat(updated.get("buffCategory")).isEqualTo("BUFF");
        assertThat(updated.get("durationRounds")).isEqualTo(7);
        assertThat(updated.get("buffDesc")).as("未传的描述被清空（整体替换）").isNull();
        assertThat(updated.get("effectDesc")).isNull();
        assertThat(effectsOf(updated)).hasSize(1);

        // 旧行必须删干净：库里只剩 1 行，且是新的那一条
        // 键名用大写：H2 把未加引号的标识符折成大写，`queryForMap` 的键是 `EFFECT_TARGET` 这种
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_buff_effect where buff_id = ?",
                Integer.class, buffId)).as("整体替换后不得留下孤儿效果行").isEqualTo(1);
        Map<String, Object> onlyRow = jdbc.queryForMap(
                "select effect_target, attr_code, effect_value from public.t_buff_effect"
                        + " where buff_id = ?", buffId);
        assertThat(onlyRow.get("EFFECT_TARGET")).isEqualTo("SPIRIT_POINT");
        assertThat(onlyRow.get("ATTR_CODE")).isNull();
        assertThat(onlyRow.get("EFFECT_VALUE")).isEqualTo(4);
    }

    /** 请求体里塞 `creatorId` / `status` / `buffId` 都不生效：归属只由令牌定（契约 §70.3）。 */
    @Test
    void requestBodyCannotForgeOwnershipOrStatus() {
        String shop = createShopInGroup("it_buff_forge_" + suffix, null);
        String shopId = userIdOf(shop);

        Map<String, Object> body = buffBody("伪造归属-" + suffix, "BUFF");
        body.put("creatorId", "someone_else_" + suffix);
        body.put("status", "DISABLED");
        body.put("buffId", "forced_id_" + suffix);
        Map<String, Object> created = data(post("/api/buffs", body, shop));

        assertThat(created.get("creatorId")).as("请求体的 creatorId 被忽略").isEqualTo(shopId);
        assertThat(created.get("status")).as("请求体的 status 被忽略，新建恒启用").isEqualTo("ENABLED");
        assertThat(created.get("buffId")).as("主键由服务端生成").isNotEqualTo("forced_id_" + suffix);
    }

    /** 启停幂等，且**停用不删除**：定义与效果行都还在，只是不能再被新引用（§70.4 第 6 条）。 */
    @Test
    void enableAndDisableAreIdempotentAndKeepEffects() {
        String shop = createShopInGroup("it_buff_toggle_" + suffix, null);
        String buffId = createBuff(shop, buffBody("可停用-" + suffix, "BUFF"));

        assertThat(data(post("/api/buffs/" + buffId + "/disable", null, shop)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(data(post("/api/buffs/" + buffId + "/disable", null, shop)).get("status"))
                .as("停用幂等").isEqualTo("DISABLED");

        // 停用后详情仍可读、效果行仍在（停用不是删除）
        Map<String, Object> disabled = data(get("/api/buffs/" + buffId, shop));
        assertThat(disabled.get("status")).isEqualTo("DISABLED");
        assertThat(effectsOf(disabled)).hasSize(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_buff_effect where buff_id = ?",
                Integer.class, buffId)).isEqualTo(1);

        assertThat(data(post("/api/buffs/" + buffId + "/enable", null, shop)).get("status"))
                .isEqualTo("ENABLED");

        // 默认列表不再返回停用项，`?status=DISABLED` 才返回（§70.3）
        post("/api/buffs/" + buffId + "/disable", null, shop);
        assertThat(buffIds(get("/api/buffs", shop))).doesNotContain(buffId);
        assertThat(buffIds(get("/api/buffs?status=DISABLED", shop))).contains(buffId);
    }

    // ==================== 定义层校验（应用层校验第 84 条） ====================

    /**
     * `effects` 的四条结构性判据（契约 §70.4 第 4 条），逐条负控：
     *
     * - 缺失 / 空数组 → `40000`（至少 1 条）；
     * - `effectValue = 0` → `40000`；
     * - `|effectValue| = 1000` → `40000`（上限 999）；
     * - `effectTarget = ATTR` 但没给 `attrCode` → `40000`；
     * - 同一增减益内重复 `(effectTarget, attrCode)` → `40000`。
     *
     * 每条都配一个正控（`-999` 与 `999` 都是合法边界），否则「一律 400」也能让负控全绿。
     */
    @Test
    void effectStructureIsValidated() {
        String shop = createShopInGroup("it_buff_val_" + suffix, null);
        String base = "/api/buffs";

        // effects 缺失 / 空数组
        Map<String, Object> noEffects = buffBody("无效果-" + suffix, "BUFF");
        noEffects.remove("effects");
        assertError(post(base, noEffects, shop), HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        Map<String, Object> emptyEffects = buffBody("空效果-" + suffix, "BUFF");
        emptyEffects.put("effects", List.of());
        assertError(post(base, emptyEffects, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // effectValue = 0 / 越界
        assertError(post(base, withEffects("数值0-" + suffix, effect("HEALTH_POINT", null, 0)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(post(base, withEffects("数值正超-" + suffix, effect("HEALTH_POINT", null, 1000)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(post(base, withEffects("数值负超-" + suffix, effect("HEALTH_POINT", null, -1000)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 正控：±999 都是合法边界
        assertThat(post(base, withEffects("数值上界-" + suffix, effect("HEALTH_POINT", null, 999)), shop)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(post(base, withEffects("数值下界-" + suffix, effect("HEALTH_POINT", null, -999)), shop)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        // ATTR 必须给 attrCode
        assertError(post(base, withEffects("属性无码-" + suffix, effect("ATTR", null, 2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertError(post(base, withEffects("属性空码-" + suffix, effect("ATTR", "   ", 2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 非 CHAR_ATTR 的码值（拼错的码）同样 40000
        assertError(post(base, withEffects("属性坏码-" + suffix, effect("ATTR", "STRANGE", 2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 重复 (effectTarget, attrCode)：非 ATTR 目标重复
        assertError(post(base, withEffects("重复非属性-" + suffix,
                        effect("HEALTH_POINT", null, -1), effect("HEALTH_POINT", null, -2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        // 重复 (ATTR, 同一属性码)
        assertError(post(base, withEffects("重复属性-" + suffix,
                        effect("ATTR", "STRENGTH", 1), effect("ATTR", "STRENGTH", 2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 正控：同一目标的不同属性码合法（这正是「一个增减益可同时改多项」的落点）
        ResponseEntity<Map> ok = post(base, withEffects("多属性-" + suffix,
                effect("ATTR", "STRENGTH", 1), effect("ATTR", "AGILITY", 2),
                effect("HEALTH_POINT", null, -3)), shop);
        assertThat(ok.getStatusCode()).as("多条不同效果应当合法：%s", ok.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(effectsOf(data(ok))).hasSize(3);

        // 无效的 effectTarget 码值
        assertError(post(base, withEffects("坏目标-" + suffix, effect("HP", null, 1)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    /**
     * **非 ATTR 目标给了真 `attrCode` → `40000`**（契约 §70.4 第 4 条：「其它目标 → `attrCode`
     * **必须为空**」）。
     *
     * 判据的分界线（Lead 2026-11-04 裁定，推翻「静默丢弃」）：
     *
     * | `attrCode` | 结论 |
     * |---|---|
     * | `null` / 空白串 | **归一为 `null`，保存成功**（「没填」的两种写法，不算错误） |
     * | 一个真属性码 | **`40000`**（填了另一个维度，「必须为空」是校验不是建议） |
     *
     * 为什么真码值不能静默丢弃：调用方会以为自己配了「生命值 +5 且力量 +2」，实际只有生命值，
     * **没有任何反馈**——那要等到某次战斗里才发现少算了一项。40000 让他在表单上当场看到。
     *
     * 所以本用例两头都钉：**给真码值必须被拒且一行都不落库**，**给空白串必须成功且库里是 NULL**。
     */
    @Test
    void nonAttrTargetWithRealAttrCodeIsRejectedButBlankIsNormalized() {
        String shop = createShopInGroup("it_buff_norm_" + suffix, null);

        // 负控：给了真属性码 → 40000，且**定义与效果行一行都不许落库**
        Map<String, Object> withRealCode = withEffects("真属性码-" + suffix,
                effect("HEALTH_POINT", "STRENGTH", 6));
        assertError(post("/api/buffs", withRealCode, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
        assertThat(jdbc.queryForObject(
                "select count(*) from public.t_buff where buff_name = ?",
                Integer.class, "真属性码-" + suffix))
                .as("被拒的请求不得留下定义行").isZero();

        // 同一条判据在 PUT 上也要生效（不是只有 POST 判）
        String existing = createBuff(shop, buffBody("待改定义-" + suffix, "BUFF"));
        assertError(put("/api/buffs/" + existing,
                        withEffects("改配真属性码-" + suffix, effect("SPIRIT_POINT", "AGILITY", 2)), shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 正控：空白串 = 「没填」→ 归一为 null 并保存成功，库里落 NULL
        Map<String, Object> withBlank = withEffects("空白属性码-" + suffix,
                effect("HEALTH_POINT", "   ", 6));
        Map<String, Object> created = data(post("/api/buffs", withBlank, shop));
        String buffId = created.get("buffId").toString();
        assertThat(effectsOf(created)).hasSize(1);
        assertThat(effectsOf(created).get(0).get("attrCode")).as("空白串归一为 null").isNull();

        // 键名用大写：H2 把未加引号的标识符折成大写（同 SkillFlowTest 的取法）
        Map<String, Object> row = jdbc.queryForMap(
                "select attr_code, effect_value, effect_target from public.t_buff_effect"
                        + " where buff_id = ?", buffId);
        assertThat(row.get("ATTR_CODE")).as("库里必须落 NULL，不能留脏码值").isNull();
        assertThat(row.get("EFFECT_VALUE")).isEqualTo(6);
        assertThat(row.get("EFFECT_TARGET")).isEqualTo("HEALTH_POINT");

        // 正控：ATTR 目标带真码值当然合法（否则上面那条 400 可能只是「attrCode 一律被拒」）
        Map<String, Object> attrOk = withEffects("ATTR带码-" + suffix, effect("ATTR", "STRENGTH", 6));
        assertThat(post("/api/buffs", attrOk, shop).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /** 名称 / 描述 / 类别 / 持续回合的字段判据（契约 §70.4 第 1–3 条）。 */
    @Test
    void nameCategoryAndDurationAreValidated() {
        String shop = createShopInGroup("it_buff_field_" + suffix, null);

        // 名称：空白 / 超长
        Map<String, Object> blankName = withEffects("x-" + suffix, effect("HEALTH_POINT", null, 1));
        blankName.put("buffName", "   ");
        assertError(post("/api/buffs", blankName, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> longName = withEffects("y-" + suffix, effect("HEALTH_POINT", null, 1));
        longName.put("buffName", "名".repeat(201));
        assertError(post("/api/buffs", longName, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 类别：必填 + 必须是字典 BUFF_CATEGORY 的启用码值
        Map<String, Object> noCategory = withEffects("类别缺-" + suffix, effect("HEALTH_POINT", null, 1));
        noCategory.remove("buffCategory");
        assertError(post("/api/buffs", noCategory, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> badCategory = withEffects("类别错-" + suffix, effect("HEALTH_POINT", null, 1));
        badCategory.put("buffCategory", "BUFFS");
        assertError(post("/api/buffs", badCategory, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 持续回合：缺省 1；0 / 100 越界
        Map<String, Object> noDuration = withEffects("回合缺省-" + suffix, effect("HEALTH_POINT", null, 1));
        noDuration.remove("durationRounds");
        assertThat(data(post("/api/buffs", noDuration, shop)).get("durationRounds"))
                .as("缺省 1（§70.4 第 3 条）").isEqualTo(1);

        Map<String, Object> zero = withEffects("回合0-" + suffix, effect("HEALTH_POINT", null, 1));
        zero.put("durationRounds", 0);
        assertError(post("/api/buffs", zero, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        Map<String, Object> over = withEffects("回合100-" + suffix, effect("HEALTH_POINT", null, 1));
        over.put("durationRounds", 100);
        assertError(post("/api/buffs", over, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        // 描述 / 效果说明：空白串归一为 null（不报错）
        Map<String, Object> blanks = withEffects("空白描述-" + suffix, effect("HEALTH_POINT", null, 1));
        blanks.put("buffDesc", "   ");
        blanks.put("effectDesc", "");
        Map<String, Object> saved = data(post("/api/buffs", blanks, shop));
        assertThat(saved.get("buffDesc")).as("空白串归一为 null").isNull();
        assertThat(saved.get("effectDesc")).isNull();

        // 描述超长
        Map<String, Object> longDesc = withEffects("长描述-" + suffix, effect("HEALTH_POINT", null, 1));
        longDesc.put("buffDesc", "描".repeat(2001));
        assertError(post("/api/buffs", longDesc, shop),
                HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);
    }

    // ==================== 写权归属（契约 §70.3 / §28 R1） ====================

    /**
     * 写权矩阵：
     *
     * - 店家改别家店建的 → `40302`（改 / 启 / 停三个入口都判）；
     * - `creator_id` 为空的历史定义对店家 → `40302`（空**不是**公共内容），管理员可改；
     * - 管理员改店家的 → 200（管理员放行全部）；
     * - 判序：不存在 `40432` → 归属 `40302` → 字段校验 `40000`
     *   （「改别人的东西不该先报参数错」，所以非法请求体改别人的仍报 40302）。
     */
    @Test
    void writePermissionFollowsCreator() {
        String admin = adminToken();
        String shopA = createShopInGroup("it_buff_wpa_" + suffix, null);
        String shopB = createShopInGroup("it_buff_wpb_" + suffix, null);

        String shopBBuff = createBuff(shopB, buffBody("别家店的-" + suffix, "BUFF"));
        Map<String, Object> validBody = buffBody("跨店改-" + suffix, "BUFF");

        // 店家改别家店建的 → 40302（三个写入口都判）
        assertError(put("/api/buffs/" + shopBBuff, validBody, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/buffs/" + shopBBuff + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/buffs/" + shopBBuff + "/enable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 判序：归属先于字段校验——非法请求体改别人的，仍 40302 而不是 40000
        assertError(put("/api/buffs/" + shopBBuff,
                        withEffects("   ", effect("HEALTH_POINT", null, 1)), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);

        // 判序第一步：不存在 → 40432（先于归属）
        assertError(put("/api/buffs/it_missing_buff_" + suffix, validBody, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);
        assertError(post("/api/buffs/it_missing_buff_" + suffix + "/disable", null, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);
        assertError(get("/api/buffs/it_missing_buff_" + suffix, shopA),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);

        // 管理员改店家的 → 200，也能启停
        Map<String, Object> adminEdit = buffBody("管理员改的-" + suffix, "DEBUFF");
        Map<String, Object> edited = data(put("/api/buffs/" + shopBBuff, adminEdit, admin));
        assertThat(edited.get("buffName")).isEqualTo("管理员改的-" + suffix);
        assertThat(data(post("/api/buffs/" + shopBBuff + "/disable", null, admin)).get("status"))
                .isEqualTo("DISABLED");
        assertThat(data(post("/api/buffs/" + shopBBuff + "/enable", null, admin)).get("status"))
                .isEqualTo("ENABLED");

        // 店家改自己的 → 200（正控：40302 是归属判出来的，不是「店家一律不能写」）
        String shopABuff = createBuff(shopA, buffBody("自己的-" + suffix, "BUFF"));
        assertThat(data(put("/api/buffs/" + shopABuff,
                buffBody("店家改自己的-" + suffix, "BUFF"), shopA)).get("buffName"))
                .isEqualTo("店家改自己的-" + suffix);

        // `creator_id` 为空的历史定义：店家一律 40302，管理员可改
        String legacyId = insertLegacyBuff("历史增减益-" + suffix);
        assertThat(jdbc.queryForObject(
                "select creator_id from public.t_buff where buff_id = ?", String.class, legacyId))
                .as("这条历史定义的 creator_id 是 NULL").isNull();
        assertError(put("/api/buffs/" + legacyId, buffBody("店家想改历史-" + suffix, "BUFF"), shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertError(post("/api/buffs/" + legacyId + "/disable", null, shopA),
                HttpStatus.FORBIDDEN, ErrorCode.NOT_OWNER);
        assertThat(data(put("/api/buffs/" + legacyId,
                buffBody("管理员改历史-" + suffix, "BUFF"), admin)).get("buffName"))
                .as("管理员能维护空归属的历史定义").isEqualTo("管理员改历史-" + suffix);

        // 玩家：角色不许（40300），与技能 / 天赋定义同一条
        String player = createUserAndLogin("it_buff_player_" + suffix, Roles.PLAYER);
        assertError(post("/api/buffs", buffBody("玩家想建-" + suffix, "BUFF"), player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertError(put("/api/buffs/" + shopABuff, buffBody("玩家想改-" + suffix, "BUFF"), player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
    }

    // ==================== 可见范围（契约 §70.5） ====================

    /**
     * 可见范围按组过滤（契约 §70.5 表格）：
     *
     * - **同组店家**：互相看得见（列表里在、详情 200）；
     * - **异组店家**：列表里不在、详情 `40432`（不区分「不存在」与「不可见」）；
     * - **无组店家**：只看得到无组店家建的（「只一侧 NULL 是不同组」，NULL 不是通配符）；
     * - **管理员建的对谁都可见**（§26 R3 的官方内容口径，§70.5 读侧的必要补充）；
     * - 玩家传 `?status=DISABLED` → `40300`。
     */
    @Test
    void visibilityIsFilteredByGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "增减益可见组A-" + suffix);
        String groupB = createShopGroup(admin, "增减益可见组B-" + suffix);
        String shopA = createShopInGroup("it_buff_vis_a_" + suffix, groupA);
        String shopA2 = createShopInGroup("it_buff_vis_a2_" + suffix, groupA);
        String shopB = createShopInGroup("it_buff_vis_b_" + suffix, groupB);
        String shopNoGroup = createShopInGroup("it_buff_vis_ng_" + suffix, null);

        String byAdmin = createBuff(admin, buffBody("官方增减益-" + suffix, "BUFF"));
        String byA = createBuff(shopA, buffBody("A组增减益-" + suffix, "BUFF"));
        String byB = createBuff(shopB, buffBody("B组增减益-" + suffix, "BUFF"));
        String byNoGroup = createBuff(shopNoGroup, buffBody("无组增减益-" + suffix, "BUFF"));
        String legacy = insertLegacyBuff("历史增减益可见-" + suffix);

        // 同组店家：A 组两人互见，且都看得见管理员建的和空归属的
        List<String> seenByA = buffIds(get("/api/buffs", shopA));
        assertThat(seenByA).as("同组店家互见").contains(byA, byAdmin, legacy);
        assertThat(seenByA).as("别组店家的看不见").doesNotContain(byB);
        assertThat(seenByA).as("只一侧无组是不同组，不是通配符").doesNotContain(byNoGroup);
        assertThat(buffIds(get("/api/buffs", shopA2))).as("同组另一店家也看得见").contains(byA);

        // 异组店家：列表里没有、详情 40432
        assertThat(buffIds(get("/api/buffs", shopB))).contains(byB).doesNotContain(byA);
        assertError(get("/api/buffs/" + byA, shopB),
                HttpStatus.NOT_FOUND, ErrorCode.BUFF_NOT_FOUND);
        // 正控：同组详情可读
        assertThat(get("/api/buffs/" + byA, shopA2).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 无组店家：只看得到无组店家建的 + 空归属的 + 管理员建的
        List<String> seenByNoGroup = buffIds(get("/api/buffs", shopNoGroup));
        assertThat(seenByNoGroup).contains(byNoGroup, byAdmin, legacy);
        assertThat(seenByNoGroup).as("有组的店家对无组调用方是不同组").doesNotContain(byA, byB);

        // 管理员看全部
        assertThat(buffIds(get("/api/buffs", admin))).contains(byAdmin, byA, byB, byNoGroup);

        // 玩家：`?status=DISABLED` → 40300（契约 §70.3：只有店家 / 管理员能查停用项）
        String player = createPlayerInGroup("it_buff_vis_p_" + suffix, groupA);
        assertError(get("/api/buffs?status=DISABLED", player),
                HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN);
        assertThat(get("/api/buffs", player).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 未登录：401（列表与详情都是 isAuthenticated）
        assertThat(get("/api/buffs", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== 内部入口（契约 §70.5 末条：不过滤） ====================

    /**
     * 三个内部入口的签名与语义（这几个会被地图 / 战役模块直接调用，签名一变就是它们编译不过）：
     *
     * - `findOrNull`：查不到返回 `null`，**停用的定义照样读得回来**（§70.4 第 6 条）；
     * - `requireExists`：不存在 → `40432`；
     * - `requireEnabled`：不存在 → `40432`、停用 → `40000`；
     * - `effectsOf`：按 `(effectTarget, attrCode)` 排序（顺序确定可重放）。
     *
     * **都不做可见范围过滤**：异组店家建的定义在内部链路里必须取得到（否则地图上挂着的
     * 别组增减益在编辑页会变成空白名字）。
     */
    @Test
    void internalEntrancesDoNotFilterVisibility() {
        String groupB = createShopGroup(adminToken(), "内部入口组B-" + suffix);
        String shopB = createShopInGroup("it_buff_int_b_" + suffix, groupB);
        String buffId = createBuff(shopB, withEffects("内部入口-" + suffix,
                effect("ATTR", "STRENGTH", 2), effect("HEALTH_POINT", null, -1)));

        // 停用后：findOrNull 仍取得到（视图回显要用），requireEnabled 拒绝
        post("/api/buffs/" + buffId + "/disable", null, shopB);
        assertThat(buffService.findOrNull(buffId)).as("停用的定义必须读得回来").isNotNull();
        assertThat(buffService.findOrNull("it_missing_buff_" + suffix)).isNull();
        assertThat(buffService.findOrNull(null)).isNull();

        assertThat(buffService.requireExists(buffId).getBuffId()).isEqualTo(buffId);
        assertThat(buffService.requireExists(buffId).getStatus()).isEqualTo("DISABLED");

        assertThatThrownBy(() -> buffService.requireExists("it_missing_buff_" + suffix))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode())
                        .isEqualTo(ErrorCode.BUFF_NOT_FOUND));
        assertThatThrownBy(() -> buffService.requireEnabled(buffId))
                .as("停用 → 40000").isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode())
                        .isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> buffService.requireEnabled("it_missing_buff_" + suffix))
                .as("不存在 → 40432").isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode())
                        .isEqualTo(ErrorCode.BUFF_NOT_FOUND));

        // 效果行顺序固定：ATTR 排在 HEALTH_POINT 之前（按 effect_target 升序）
        List<BuffDtos.BuffEffectView> effects = buffService.effectsOf(buffId);
        assertThat(effects).hasSize(2);
        assertThat(effects.get(0).effectTarget()).isEqualTo("ATTR");
        assertThat(effects.get(0).attrCode()).isEqualTo("STRENGTH");
        assertThat(effects.get(0).effectValue()).isEqualTo(2);
        assertThat(effects.get(1).effectTarget()).isEqualTo("HEALTH_POINT");
        assertThat(effects.get(1).attrCode()).isNull();
        assertThat(effects.get(1).effectValue()).isEqualTo(-1);

        // 同一份顺序也出现在对外详情里（视图装配只有一个来源，不会两处不同）
        List<Map<String, Object>> asView = effectsOf(data(get("/api/buffs/" + buffId, shopB)));
        assertThat(asView).hasSize(2);
        assertThat(asView.get(0).get("effectTarget")).isEqualTo("ATTR");

        // 空 id / 不存在的定义：空列表（不抛错——调用方拿到的是「这条不贡献任何效果」）
        assertThat(buffService.effectsOf(" ")).isEmpty();
        assertThat(buffService.effectsOf("it_missing_buff_" + suffix)).isEmpty();
    }

    // ==================== 组闸（应用层校验第 85 条） ====================

    /**
     * {@link BuffGroupGate#assertCellAttachable} 的四种情形（契约 §70.5）：
     *
     * 1. **同组** → 放行（否则功能等于被关掉）；
     * 2. **异组** → `40311`；
     * 3. **管理员建的定义** → 放行（官方内容对全平台开放）；
     * 4. **`creatorId` 为空** → 放行（历史定义不属于任何组）；
     * 5. 外加「**两侧都无组视为同组**」与「**只一侧无组是不同组**」两条边界。
     *
     * 组闸的**调用点**在地图模块（本批由另一个成员实现），这里只验判定本体——
     * 验的是「这条规则判得对不对」，串联由 {@code MapCellBuffFlowTest} 覆盖。
     */
    @Test
    void groupGateJudgesCreatorGroupAgainstMapOwnerGroup() {
        String admin = adminToken();
        String groupA = createShopGroup(admin, "组闸A-" + suffix);
        String groupB = createShopGroup(admin, "组闸B-" + suffix);
        String shopA = createShopInGroup("it_buff_gate_a_" + suffix, groupA);
        String shopB = createShopInGroup("it_buff_gate_b_" + suffix, groupB);
        String shopNoGroup = createShopInGroup("it_buff_gate_ng_" + suffix, null);
        String adminId = userIdOf(admin);
        String shopAId = userIdOf(shopA);
        String shopBId = userIdOf(shopB);
        String shopNoGroupId = userIdOf(shopNoGroup);

        // ① 同组 → 放行（两个方向都验：A 建的定义挂 A 的图，以及反过来）
        buffGroupGate.assertCellAttachable(shopAId, shopAId);
        String shopA2 = createShopInGroup("it_buff_gate_a2_" + suffix, groupA);
        buffGroupGate.assertCellAttachable(shopAId, userIdOf(shopA2));

        // ② 异组 → 40311
        assertGateMismatch(shopBId, shopAId);
        assertGateMismatch(shopAId, shopBId);

        // ③ 管理员建的定义 → 放行（管理员没有组，但不能因此把它锁死）
        buffGroupGate.assertCellAttachable(adminId, shopAId);
        buffGroupGate.assertCellAttachable(adminId, shopNoGroupId);

        // ④ creatorId 为空 → 放行
        buffGroupGate.assertCellAttachable(null, shopAId);
        buffGroupGate.assertCellAttachable("   ", shopAId);

        // ⑤ 两侧都无组 → 同组放行；只一侧无组 → 不同组
        buffGroupGate.assertCellAttachable(shopNoGroupId, shopNoGroupId);
        assertGateMismatch(shopNoGroupId, shopAId);
        assertGateMismatch(shopAId, shopNoGroupId);

        // 创建者账号物理缺失（脏数据）→ 按无组处理，不把存在的定义打成 500
        buffGroupGate.assertCellAttachable("it_ghost_user_" + suffix, shopNoGroupId);
    }

    /** 组闸的负控断言：必须抛 `40311`（而不是 `40432`——图与增减益都看得见，只是不许挂）。 */
    private void assertGateMismatch(String creatorId, String mapOwnerId) {
        assertThatThrownBy(() -> buffGroupGate.assertCellAttachable(creatorId, mapOwnerId))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).errorCode())
                        .isEqualTo(ErrorCode.BUFF_GROUP_MISMATCH));
    }

    // ==================== 夹具 ====================

    private String adminToken() {
        return createUserAndLogin("it_buff_admin_" + suffix, Roles.ADMIN);
    }

    private String createShopInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.SHOP, groupId);
        assertThat(user.getUserId()).as("造店家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String createPlayerInGroup(String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.PLAYER, groupId);
        assertThat(user.getUserId()).as("造玩家账号应当成功").isNotBlank();
        return login(loginName, DEFAULT_PASSWORD);
    }

    private String userIdOf(String token) {
        return data(get("/api/users/me", token)).get("userId").toString();
    }

    /** 建增减益的最小合法请求体：类别 + 一条效果（调用方按需覆盖字段）。 */
    private Map<String, Object> buffBody(String buffName, String category) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("buffName", buffName);
        body.put("buffCategory", category);
        body.put("effects", List.of(effect("HEALTH_POINT", null, -1)));
        return body;
    }

    /** 同 {@link #buffBody}，但把 `effects` 换成给定的一串。 */
    @SafeVarargs
    private final Map<String, Object> withEffects(String buffName, Map<String, Object>... effects) {
        Map<String, Object> body = buffBody(buffName, "BUFF");
        // 用 Arrays.asList 而不是 List.of：后者会把整个数组当成**单个**元素（定长重载优先），
        // 序列化出来就是嵌套数组，接口看到的 effects 就不是预期的那几条了
        body.put("effects", Arrays.asList(effects));
        return body;
    }

    /** 一条效果入参。`attrCode` 传 `null` 表示不传这一项之外的合法形态（非 ATTR 目标）。 */
    private Map<String, Object> effect(String effectTarget, String attrCode, int effectValue) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("effectTarget", effectTarget);
        row.put("attrCode", attrCode);
        row.put("effectValue", effectValue);
        return row;
    }

    private String createBuff(String token, Map<String, Object> body) {
        ResponseEntity<Map> resp = post("/api/buffs", body, token);
        assertThat(resp.getStatusCode()).as("建增减益应当成功：%s", resp.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(resp).get("buffId").toString();
    }

    /** `creator_id` 为空的历史定义（归属列引入之前的那一类）：可见范围恒可见、店家维护一律 40302。 */
    private String insertLegacyBuff(String name) {
        String buffId = newId("legacy_buff_");
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("insert into public.t_buff"
                        + " (buff_id, creator_id, buff_name, buff_category, duration_rounds, status,"
                        + " created_at, updated_at) values (?, null, ?, 'BUFF', 1, 'ENABLED', ?, ?)",
                buffId, name, now, now);
        jdbc.update("insert into public.t_buff_effect"
                        + " (buff_effect_id, buff_id, effect_target, attr_code, effect_value,"
                        + " created_at, updated_at) values (?, ?, 'HEALTH_POINT', null, 2, ?, ?)",
                newId("legacy_be_"), buffId, now, now);
        return buffId;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> effectsOf(Map<String, Object> view) {
        Object effects = view.get("effects");
        assertThat(effects).as("视图里应当有 effects 数组").isInstanceOf(List.class);
        return new ArrayList<>((List<Map<String, Object>>) effects);
    }

    private List<String> buffIds(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return dataList(resp).stream().map(row -> row.get("buffId").toString()).toList();
    }

    private String newId(String prefix) {
        return (prefix + UUID.randomUUID().toString().replace("-", "")).substring(0, 32);
    }

    private void assertError(ResponseEntity<Map> resp, HttpStatus status, ErrorCode code) {
        assertThat(resp.getStatusCode()).as("HTTP 状态码（body=%s）", resp.getBody()).isEqualTo(status);
        assertThat(resp.getBody()).as("统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).as("错误码（body=%s）", resp.getBody())
                .isEqualTo(code.code());
    }
}
