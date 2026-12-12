package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.Message;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface MessageMapper extends BaseMapper<Message> {

    /**
     * 原子抢占。返回 1 表示抢到，0 表示已被其他实例处理或状态已变化。
     * <p>不用 SELECT ... FOR UPDATE：单语句原子操作，无长事务、无锁等待。
     * <p>SENDING 状态必须带时间条件，否则会抢占「正在发送中」的消息导致重复投递。
     * <p>注意：本注解不是 {@code <script>} 形式，SQL 按纯文本下发，
     * 因此比较符必须写 {@code <}，写成 {@code &lt;} 会被 MySQL 当作 {@code & lt ;} 解析。
     */
    @Update("""
            UPDATE t_message
               SET status = 'SENDING',
                   worker_id = #{workerId},
                   dispatch_at = NOW(3),
                   updated_at = NOW(3)
             WHERE id = #{id}
               AND (status IN ('ACCEPTED', 'FAILED_RETRYABLE')
                    OR (status = 'SENDING'
                        AND dispatch_at < DATE_SUB(NOW(3), INTERVAL #{stuckSec} SECOND)))
            """)
    int tryClaim(@Param("id") Long id,
                 @Param("workerId") String workerId,
                 @Param("stuckSec") int stuckSec);

    /**
     * 捞取可发送的消息：
     * 1) 已受理但长时间未被本地队列消费（进程重启/队列满）
     * 2) 到达重试时间的失败消息
     * 3) SENDING 超时（进程崩溃导致卡死）
     */
    @Select("""
            <script>
            SELECT * FROM t_message
             WHERE (status = 'ACCEPTED'
                    AND created_at &lt; DATE_SUB(NOW(3), INTERVAL #{acceptedDelaySec} SECOND))
                OR (status = 'FAILED_RETRYABLE'
                    AND next_retry_at &lt;= NOW(3))
                OR (status = 'SENDING'
                    AND dispatch_at &lt; DATE_SUB(NOW(3), INTERVAL #{stuckSec} SECOND))
             ORDER BY id
             LIMIT #{limit}
            </script>
            """)
    List<Message> selectDispatchable(@Param("acceptedDelaySec") int acceptedDelaySec,
                                     @Param("stuckSec") int stuckSec,
                                     @Param("limit") int limit);

    /** 按状态分组统计，用于死信原因聚合 */
    @Select("""
            SELECT status AS status, COUNT(*) AS cnt
              FROM t_message
             WHERE created_at >= #{from}
             GROUP BY status
            """)
    List<java.util.Map<String, Object>> countByStatus(@Param("from") java.time.LocalDateTime from);
}
