package com.yushuai.yushuai_service.mapper.system;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.yushuai.yushuai_service.entity.system.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface SysUserMapper extends BaseMapper<User> {

  @Select("SELECT * FROM sys_user WHERE email = #{email} FOR UPDATE")
  User selectByEmailForUpdate(@Param("email") String email);
}