package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.CallbackTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface CallbackTaskMapper extends BaseMapper<CallbackTask> {

    /**
     * 捞取待投递任务：首次待发(0)、到期重试(2)、以及投递中(4)但已卡死的。
     *
     * <p>最后一段是进程崩溃的兜底：抢占后进程被 kill，状态会永远停在 4；
     * 靠 {@code stuckSec} 把它重新放回队列，否则这条回调就永久丢失。
     *
     * <p>注意：本注解是 {@code <script>} 形式，比较符必须写 {@code &lt;}。
     */
    @Select("""
            <script>
            SELECT * FROM t_callback_task
             WHERE status = 0
                OR (status = 2 AND (next_retry_at IS NULL OR next_retry_at &lt;= NOW(3)))
                OR (status = 4 AND updated_at &lt; DATE_SUB(NOW(3), INTERVAL #{stuckSec} SECOND))
             ORDER BY id
             LIMIT #{limit}
            </script>
            """)
    List<CallbackTask> selectPending(@Param("limit") int limit, @Param("stuckSec") int stuckSec);

    /**
     * 原子抢占：把任务置为「投递中(4)」。返回 1 表示抢到，0 表示被其它实例抢走
     * 或状态已变化（例如另一实例刚投成功）。
     *
     * <p>这条语句是回调不重复投递的唯一保证——之前的实现是"查出来就发"，
     * 两个实例同时扫描到同一任务时会各发一次。
     */
    @Update("""
            <script>
            UPDATE t_callback_task
               SET status = 4,
                   updated_at = NOW(3)
             WHERE id = #{id}
               AND (status = 0
                    OR (status = 2 AND (next_retry_at IS NULL OR next_retry_at &lt;= NOW(3)))
                    OR (status = 4 AND updated_at &lt; DATE_SUB(NOW(3), INTERVAL #{stuckSec} SECOND)))
            </script>
            """)
    int tryClaim(@Param("id") Long id, @Param("stuckSec") int stuckSec);

    /**
     * 归还抢占：线程池拒绝或投递前发现不可恢复问题，把状态退回，避免任务卡在「投递中」。
     * <p>只有仍处于投递中(4)的任务才会被退回，不覆盖他人已完成的结果。
     */
    @Update("""
            UPDATE t_callback_task
               SET status = IF(retry_count = 0, 0, 2),
                   next_retry_at = IF(retry_count = 0, next_retry_at, NOW(3)),
                   updated_at = NOW(3)
             WHERE id = #{id}
               AND status = 4
            """)
    int releaseClaim(@Param("id") Long id);
}
