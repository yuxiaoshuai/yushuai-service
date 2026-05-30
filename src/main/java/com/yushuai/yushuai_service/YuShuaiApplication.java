package com.yushuai.yushuai_service;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@MapperScan("com.yushuai.yushuai_service.mapper")
@SpringBootApplication
public class YuShuaiApplication {

	public static void main(String[] args) {
		SpringApplication.run(YuShuaiApplication.class, args);
	}

}
