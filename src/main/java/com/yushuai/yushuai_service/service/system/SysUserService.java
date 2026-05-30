package com.yushuai.yushuai_service.service.system;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.mapper.system.SysUserMapper;
import org.springframework.stereotype.Service;

@Service
public class SysUserService extends ServiceImpl<SysUserMapper, User> {
}