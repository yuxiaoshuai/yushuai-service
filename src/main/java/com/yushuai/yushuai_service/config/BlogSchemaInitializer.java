package com.yushuai.yushuai_service.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;
import javax.sql.DataSource;

@Component
public class BlogSchemaInitializer implements InitializingBean {
  private final DataSource dataSource;
  private final boolean enabled;

  public BlogSchemaInitializer(DataSource dataSource, @Value("${yushuai.blog.schema-auto-init:true}") boolean enabled) {
    this.dataSource = dataSource;
    this.enabled = enabled;
  }

  @Override public void afterPropertiesSet() {
    if (enabled) {
      ResourceDatabasePopulator populator = new ResourceDatabasePopulator(new ClassPathResource("db/migration/blog.sql"));
      populator.setSqlScriptEncoding("UTF-8");
      populator.execute(dataSource);
    }
  }
}
