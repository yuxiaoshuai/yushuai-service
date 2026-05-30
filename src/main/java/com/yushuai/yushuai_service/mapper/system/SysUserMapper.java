package com.yushuai.yushuai_service.mapper.system;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yushuai.yushuai_service.entity.system.User;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface SysUserMapper extends BaseMapper<User> {
}