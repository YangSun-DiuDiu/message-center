package com.enterprise.messagecenter.domain.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enterprise.messagecenter.domain.entity.RateLimitRule;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface RateLimitRuleMapper extends BaseMapper<RateLimitRule> {
}
