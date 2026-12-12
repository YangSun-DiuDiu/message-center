package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.MessageOpLog;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MessageOpLogMapper extends BaseMapper<MessageOpLog> {
}
