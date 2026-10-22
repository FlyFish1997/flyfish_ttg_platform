package com.flyfish.prd.worldview;

import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 剧本世界观快照的写与读（批次 35 / D31，契约 §42.4.3）。
 *
 * 与 {@link ScenarioWorldviewService} 分成两个类是有意的：{@code ScenarioService.publish}
 * 需要**写**快照，而 {@link ScenarioWorldviewService} 需要 {@code ScenarioService} 判剧本归属——
 * 合成一个类就会让 {@code ScenarioService} ↔ 本模块成环。本类只依赖两个仓储。
 *
 * 口径：
 * - **只在剧本首次发布（草稿 → 已发布）时写**，同一事务；`unarchive` 不重拍；
 * - 已存在的快照**永不更新**（一行都改不到，唯一约束 `scenario_id` 兜底）；
 * - 写入时**不再校验**世界观的启用 / 授权状态（"已挂剧本继续可用"，§42.4.6）；
 * - 快照存在 = 世界观冻结（换挂 / 解挂的拦截判据，§42.4.2）。
 */
@Service
public class ScenarioWorldviewSnapshotService {

    private final ScenarioWorldviewSnapshotRepository snapshotRepository;
    private final WorldviewRepository worldviewRepository;

    public ScenarioWorldviewSnapshotService(ScenarioWorldviewSnapshotRepository snapshotRepository,
                                            WorldviewRepository worldviewRepository) {
        this.snapshotRepository = snapshotRepository;
        this.worldviewRepository = worldviewRepository;
    }

    /**
     * 首次发布时抄一份快照；**幂等**——已有快照 / 未挂世界观时什么都不做。
     *
     * 世界观行理论上一定在（不物理删除），找不到时**静默跳过**而不是让发布失败：
     * 发布不该因为历史脏数据被卡死，且本方法不承担引用校验（挂载时已经校验过）。
     */
    @Transactional
    public void writeSnapshotIfAbsent(ScenarioEntity scenario) {
        String worldviewId = scenario.getWorldviewId();
        if (worldviewId == null) {
            return;
        }
        if (snapshotRepository.existsByScenarioId(scenario.getScenarioId())) {
            return;
        }
        WorldviewEntity worldview = worldviewRepository.findById(worldviewId).orElse(null);
        if (worldview == null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        ScenarioWorldviewSnapshotEntity snapshot = new ScenarioWorldviewSnapshotEntity();
        snapshot.setSnapshotId(UserService.newId());
        snapshot.setScenarioId(scenario.getScenarioId());
        snapshot.setWorldviewId(worldview.getWorldviewId());
        snapshot.setWorldviewTitle(worldview.getWorldviewTitle());
        snapshot.setWorldviewContent(worldview.getWorldviewContent());
        snapshot.setCreatorId(worldview.getCreatorId());
        // 版本时间 = 快照那一刻世界观的 updated_at；之后世界观怎么改都不影响它
        snapshot.setWorldviewUpdatedAt(worldview.getUpdatedAt());
        snapshot.setCreatedAt(now);
        snapshot.setUpdatedAt(now);
        snapshotRepository.save(snapshot);
    }

    @Transactional(readOnly = true)
    public Optional<ScenarioWorldviewSnapshotEntity> findByScenarioId(String scenarioId) {
        return snapshotRepository.findByScenarioId(scenarioId);
    }

    /**
     * **冻结判定的唯一入口**：快照存在即冻结——不看剧本当前状态（回退草稿也不解冻，§42.4.2）。
     */
    @Transactional(readOnly = true)
    public boolean isFrozen(String scenarioId) {
        return snapshotRepository.existsByScenarioId(scenarioId);
    }
}
