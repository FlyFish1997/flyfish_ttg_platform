package com.flyfish.prd.profession;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 职业定义查询（批次 20，契约 §27.2）。
 *
 * 与 {@code RaceRepository} / {@code ItemRepository} 同一条纪律：**过滤与排序写在方法名里**，
 * 不靠调用方查出来再筛。列表默认只出启用项是契约的对外行为，放在方法名里就没有
 * 「调用方忘了过滤」的机会。
 */
public interface ProfessionRepository extends JpaRepository<ProfessionEntity, String> {

    /** 某状态的职业定义（默认查启用；管理员可查停用）；`created_at` 降序、主键升序兜底。 */
    List<ProfessionEntity> findByStatusOrderByCreatedAtDescProfessionIdAsc(String status);

    /** 演示数据用：按职业名判断是否已存在（`T_PROFESSION` 没有唯一约束，名称唯一性未定口径）。 */
    boolean existsByProfessionName(String professionName);

    /**
     * 演示数据用：按职业名取一条（批次 44，契约 §50.5 要按名找到演示职业的 id 再补曲线）。
     *
     * 用 `findFirst…OrderBy` 而不是 `Optional<T> findByProfessionName`：名称没有唯一约束
     * （§27 未定口径），重名时直接 `findBy` 会抛「结果不唯一」；这里固定取创建最早的一条，
     * 让「同一份库反复播种」拿到同一个 id。
     */
    Optional<ProfessionEntity> findFirstByProfessionNameOrderByCreatedAtAscProfessionIdAsc(
            String professionName);
}
