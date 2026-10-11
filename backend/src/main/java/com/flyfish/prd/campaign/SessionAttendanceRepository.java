package com.flyfish.prd.campaign;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 出勤仓储。
 *
 * `(session_id, user_id)` 上有唯一约束，所以「记出勤」是 upsert（见
 * {@link SessionAttendanceEntity}）。批量查询按"一组场次"取，给出勤概况用。
 */
public interface SessionAttendanceRepository extends JpaRepository<SessionAttendanceEntity, String> {

    List<SessionAttendanceEntity> findBySessionIdOrderByCreatedAtAsc(String sessionId);

    Optional<SessionAttendanceEntity> findBySessionIdAndUserId(String sessionId, String userId);

    List<SessionAttendanceEntity> findBySessionIdIn(Collection<String> sessionIds);

    /** 我在所有场次里的出勤——「我在这场里的出勤」与「历史对局里我的出勤」都从这里来。 */
    List<SessionAttendanceEntity> findByUserIdOrderByCreatedAtDesc(String userId);
}
