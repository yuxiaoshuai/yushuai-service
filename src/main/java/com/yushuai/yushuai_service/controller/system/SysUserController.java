package com.yushuai.yushuai_service.controller.system;

import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/sys/user")
public class SysUserController {

  @Autowired
  private SysUserService sysUserService;

  /**
   * 新增用户（插入数据库）
   */
  @PostMapping("/add")
  public String add(@RequestBody User sysUser) {
    boolean save = sysUserService.save(sysUser);
    return save ? "插入成功" : "插入失败";
  }

  /**
   * 查询所有用户
   */
  @GetMapping("/list")
  public List<User> list() {
    return sysUserService.list();
  }
}
