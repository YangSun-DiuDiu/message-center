package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.CallbackTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface CallbackTaskMapper extends BaseMapper<CallbackTask> {

    @Select("""
            <script>
            SELECT * FROM t_callback_task
             WHERE (status = 0 OR (status = 2 AND next_retry_at &lt;= NOW(3)))
             ORDER BY id
             LIMIT #{limit}
            </script>
            """)
    List<CallbackTask> selectPending(@Param("limit") int limit);
}
