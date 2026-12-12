package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.MessageAttempt;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MessageAttemptMapper extends BaseMapper<MessageAttempt> {
}
