package com.flyfish.prd.worldview;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * 剧本侧的世界观：挂载 / 换挂 / 解挂 + 读取（批次 35 / D31，契约 §42.3 / §42.4.2 / §42.4.4）。
 *
 * 判定顺序（写）严格按 §42.4.2：
 * **剧本归属（40302）→ 已冻结（40940）→ 世界观存在（40425）→ 启用（40939）→ 授权（40306）**。
 *
 * 冻结判据只看「快照是否存在」，**不看剧本当前状态**——所以剧本回退草稿后换挂 / 解挂仍然 40940。
 *
 * 读取（{@code GET}）的 `source`（Lead 修订后的口径，§42.4.4）：
 * 未挂 → `NONE`；**快照存在 → `SNAPSHOT`（与剧本状态无关）**；无快照且已挂 → `LIVE`（实时）。
 */
@Service
public class ScenarioWorldviewService {

    private final ScenarioService scenarioService;
    private final WorldviewService worldviewService;
    private final WorldviewRepository worldviewRepository;
    private final ScenarioWorldviewSnapshotService snapshotService;

    public ScenarioWorldviewService(ScenarioService scenarioService,
                                    WorldviewService worldviewService,
                                    WorldviewRepository worldviewRepository,
                                    ScenarioWorldviewSnapshotService snapshotService) {
        this.scenarioService = scenarioService;
        this.worldviewService = worldviewService;
        this.worldviewRepository = worldviewRepository;
        this.snapshotService = snapshotService;
    }

    /**
     * 挂载 / 换挂 / 解挂。`worldviewId = null` 表示解挂；同值重复提交 200 且**不写库**。
     *
     * 已冻结（存在快照）→ 无论要换挂、重挂还是解挂，一律 `40940`（回退草稿也不解冻）。
     *
     * 判定顺序：剧本归属 → 已冻结 → **同值幂等（直接 200，不写库）** → 解挂 → 新挂校验。
     * 同值放在新挂校验之前是有意的：它不改变任何状态，不属于「新挂 / 换挂」，
     * 所以**停用 / 转让都不该让它失败**（§42.4.6「停用只拦新挂载」；§42.4.4 挂载关系不因停用 / 转让断开）。
     */
    @Transactional
    public ScenarioEntity setWorldview(String scenarioId, String userId, String worldviewId) {
        // ① 剧本归属：不存在 → 40401；不是作者 → 40302
        ScenarioEntity scenario = scenarioService.requireOwnedBy(scenarioId, userId);

        // ② 已冻结：快照存在即冻结，不看剧本当前状态；重挂同一个也拦
        if (snapshotService.isFrozen(scenarioId)) {
            throw new BizException(ErrorCode.WORLDVIEW_LOCKED);
        }

        // ③ 同值重复提交：200，不写库（含 null → null，即未挂剧本再解挂）
        String currentWorldviewId = scenario.getWorldviewId();
        boolean unchanged = worldviewId == null
                ? currentWorldviewId == null
                : worldviewId.equals(currentWorldviewId);
        if (unchanged) {
            return scenario;
        }

        // ④ 解挂：不受停用影响
        if (worldviewId == null) {
            scenario.setWorldviewId(null);
            scenario.setUpdatedAt(LocalDateTime.now());
            return scenario;
        }

        // ⑤ 新挂 / 换挂：世界观存在(40425) → 启用(40939) → 创建者或有效授权(40306)
        worldviewService.requireMountable(worldviewId, userId);
        scenario.setWorldviewId(worldviewId);
        scenario.setUpdatedAt(LocalDateTime.now());
        return scenario;
    }

    /** 读取入口：能看该剧本的人（沿用 {@code requireVisibleBy}，§42.3）。 */
    @Transactional(readOnly = true)
    public WorldviewDtos.ScenarioWorldviewView get(String scenarioId, String viewerId) {
        return viewOf(scenarioService.requireVisibleBy(scenarioId, viewerId));
    }

    /**
     * 组装视图。
     *
     * `source` 三态（Lead 修订口径）：
     * - `worldview_id` 为空 → `NONE`；
     * - **快照存在 → `SNAPSHOT`**（即使剧本已回退草稿，也不再实时读——冻结与状态解耦）；
     * - 无快照且已挂 → `LIVE`（实时读 `T_WORLDVIEW`，含已停用 / 已转让的，§42.4.4）。
     */
    @Transactional(readOnly = true)
    public WorldviewDtos.ScenarioWorldviewView viewOf(ScenarioEntity scenario) {
        String worldviewId = scenario.getWorldviewId();
        if (worldviewId == null) {
            return WorldviewDtos.ScenarioWorldviewView.none();
        }
        var snapshot = snapshotService.findByScenarioId(scenario.getScenarioId());
        if (snapshot.isPresent()) {
            return WorldviewDtos.ScenarioWorldviewView.snapshot(snapshot.get());
        }
        return worldviewRepository.findById(worldviewId)
                .map(WorldviewDtos.ScenarioWorldviewView::live)
                .orElseGet(WorldviewDtos.ScenarioWorldviewView::none);
    }
}
