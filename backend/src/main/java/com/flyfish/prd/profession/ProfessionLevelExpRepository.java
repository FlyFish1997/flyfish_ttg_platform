package com.flyfish.prd.profession;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 职业等级经验曲线的查询（批次 44，契约 §50.2）。
 *
 * 与 {@link ProfessionRepository} 同一条纪律：**过滤与排序写在方法名里**，不靠调用方查出来再筛。
 * 「按 `profession_level` 升序」是契约 §50.2 第一行的对外行为，放在方法名里就没有
 * 「调用方忘了排序」的机会。
 *
 * 「按 id + 职业 id 定位」也是刻意的：路径里同时给了 {@code professionId} 与 {@code levelExpId}，
 * 两者对不上就是 {@code 40429}（§50.2）——所以查行必须**同时带两个条件**，
 * 不能先按 id 查出来再在内存里比职业。
 */
public interface ProfessionLevelExpRepository extends JpaRepository<ProfessionLevelExpEntity, String> {

    /** 某职业某状态的曲线行（默认查启用；管理员可查停用），按等级升序。 */
    List<ProfessionLevelExpEntity> findByProfessionIdAndStatusOrderByProfessionLevelAsc(
            String professionId, String status);

    /** 按「行 id + 职业 id」取一行：不属于该职业时查不到（调用方据此报 `40429`）。 */
    Optional<ProfessionLevelExpEntity> findByProfessionLevelExpIdAndProfessionId(
            String professionLevelExpId, String professionId);

    /**
     * 同一职业同一等级是否已有行（**任意状态都算占用**）。
     *
     * 与库内唯一索引 {@code uq_t_profession_level_exp (profession_id, profession_level)} 同口径：
     * 索引不看状态，所以判重也不能加 {@code status = ENABLED} 的条件——否则
     * 「停用第 N 级 → 再建第 N 级 → 数据库报 500」（与批次 28 字典判重同一条道理，§50.3）。
     */
    boolean existsByProfessionIdAndProfessionLevel(String professionId, Integer professionLevel);
}
