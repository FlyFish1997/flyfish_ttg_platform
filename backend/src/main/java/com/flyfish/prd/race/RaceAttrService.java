package com.flyfish.prd.race;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 种族数值（`T_RACE_ATTR`，契约 §25.5）。
 *
 * 三条口径都在这里落地：
 *
 * 1. **读**：`GET /api/race-attrs` 返回 **`T_RACE` 全表**，每个种族配自己的五项；
 *    没有数值行或列为 NULL → 响应里是 `null`（不是 0）。
 * 2. **写**：`PUT /api/race-attrs/{raceId}` 是**整体替换**——请求缺省的项写成 NULL，
 *    不是「不改那一项」。所以这里没有 `if (x != null) set` 那种「只改非空项」的写法。
 * 3. **建卡校验用的读口径**：{@link #raceValues(String)} 把「行 / 列缺失」折成 0，
 *    与响应里的 `null` 是**两个不同的读法**，各自对各自的契约（§25.1 与 §25.5）。
 */
@Service
public class RaceAttrService {

    private final RaceRepository raceRepository;
    private final RaceAttrRepository raceAttrRepository;

    public RaceAttrService(RaceRepository raceRepository, RaceAttrRepository raceAttrRepository) {
        this.raceRepository = raceRepository;
        this.raceAttrRepository = raceAttrRepository;
    }

    /** 全部种族 + 五项数值（契约 §25.5 的 GET）。顺序按 `race_id`，见 {@link RaceRepository}。 */
    @Transactional(readOnly = true)
    public List<RaceAttrDtos.RaceAttrView> listAll() {
        Map<String, RaceAttrEntity> attrs = new HashMap<>();
        raceAttrRepository.findAll().forEach(attr -> attrs.put(attr.getRaceId(), attr));

        return raceRepository.findAllByOrderByRaceIdAsc().stream()
                .map(race -> RaceAttrDtos.RaceAttrView.of(
                        race.getRaceId(), race.getRaceName(), attrs.get(race.getRaceId())))
                .toList();
    }

    /**
     * 整体替换一个种族的五项数值（契约 §25.5 的 PUT）。
     *
     * 顺序：**先判种族存在**（不存在 → {@code 40400}），再判负数（→ {@code 40000}）。
     * 契约把这两个错误码分开列了，但没写它们之间的先后；这里选「先存在性」——
     * 与项目里其它写接口同一条习惯（引用校验在前，字段值校验在后）。
     */
    @Transactional
    public RaceAttrDtos.RaceAttrView replace(String raceId,
                                             Integer strength,
                                             Integer constitution,
                                             Integer spirit,
                                             Integer agility,
                                             Integer charm) {
        RaceEntity race = raceRepository.findById(raceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "种族不存在"));

        requireNonNegative("力量", strength);
        requireNonNegative("体质", constitution);
        requireNonNegative("精神", spirit);
        requireNonNegative("敏捷", agility);
        requireNonNegative("魅力", charm);

        LocalDateTime now = LocalDateTime.now();
        // upsert：有行就改那一行，没有就开一行。一种族一行由主键 race_id 保证。
        RaceAttrEntity attr = raceAttrRepository.findById(raceId)
                .orElseGet(() -> RaceAttrEntity.create(raceId, now));

        // 整体替换：请求里没给（null）就写 NULL，不保留旧值
        attr.setStrength(strength);
        attr.setConstitution(constitution);
        attr.setSpirit(spirit);
        attr.setAgility(agility);
        attr.setCharm(charm);
        attr.setUpdatedAt(now);
        raceAttrRepository.save(attr);

        return RaceAttrDtos.RaceAttrView.of(race.getRaceId(), race.getRaceName(), attr);
    }

    /**
     * **建卡校验专用**的读法：五项都折成 0（契约 §25.1「行不存在或列为 NULL 按 0 读」）。
     *
     * `raceId` 为空（不引用种族）时同样是全 0 —— 于是「没种族」与「种族没配数值」
     * 在建卡校验里是同一件事，不需要建卡那边分两支。
     */
    @Transactional(readOnly = true)
    public RaceAttrs raceValues(String raceId) {
        if (raceId == null || raceId.isBlank()) {
            return RaceAttrs.ZERO;
        }
        return raceAttrRepository.findById(raceId)
                .map(RaceAttrs::of)
                .orElse(RaceAttrs.ZERO);
    }

    private void requireNonNegative(String name, Integer value) {
        if (value != null && value < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, name + "种族值不得为负");
        }
    }
}
