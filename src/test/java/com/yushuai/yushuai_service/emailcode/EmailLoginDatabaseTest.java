package com.yushuai.yushuai_service.emailcode;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.mapper.system.SysUserMapper;
import com.yushuai.yushuai_service.service.system.EmailLoginService;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.LoginResultService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Actual mapper SQL and annotation-driven transactions against isolated in-memory H2. */
class EmailLoginDatabaseTest {
    private static final String EMAIL = "user@example.com";
    private static final Timestamp PREVIOUS_LOGIN = Timestamp.valueOf("2020-01-01 00:00:00");
    private final AtomicReference<String> deliveredCode = new AtomicReference<>();
    private Connection keepAlive;
    private JdbcTemplate jdbc;
    private SysUserMapper users;
    private EmailLoginService login;
    private JwtService jwt;
    private JwtProperties jwtProperties;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:email_login_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=0;LOCK_TIMEOUT=10000");
        // This connection owns the database lifetime; closing it disposes only this test DB.
        keepAlive = database.getConnection();
        jdbc = new JdbcTemplate(database);
        jdbc.execute("""
                CREATE TABLE sys_user (
                  id INT AUTO_INCREMENT PRIMARY KEY,
                  user_name VARCHAR(100) NOT NULL,
                  phone VARCHAR(32),
                  email VARCHAR(254) UNIQUE,
                  password_hash VARCHAR(255),
                  nick_name VARCHAR(100),
                  avatar_url VARCHAR(1000),
                  status INT,
                  is_deleted INT,
                  register_source VARCHAR(30),
                  last_login_time TIMESTAMP,
                  last_login_ip VARCHAR(64),
                  create_time TIMESTAMP,
                  update_time TIMESTAMP
                )
                """);
        jdbc.update("INSERT INTO sys_user (id,user_name,email,nick_name,status,is_deleted,register_source,last_login_time,last_login_ip)"
                        + " VALUES (?,?,?,?,1,0,?,?,?)",
                41, "existing-account", EMAIL, "测试用户", "phone_password", PREVIOUS_LOGIN, "192.0.2.1");

        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(database);
        factory.setConfiguration(configuration);
        factory.setTransactionFactory(new SpringManagedTransactionFactory());
        factory.afterPropertiesSet();
        factory.getObject().getConfiguration().addMapper(SysUserMapper.class);
        SqlSessionTemplate sessions = new SqlSessionTemplate(factory.getObject());
        users = sessions.getMapper(SysUserMapper.class);

        jwtProperties = new JwtProperties();
        byte[] secret = new byte[48];
        new SecureRandom().nextBytes(secret);
        jwtProperties.setSecret(Base64.getEncoder().encodeToString(secret));
        jwt = new JwtService(jwtProperties);
        EmailCodeService codes = new EmailCodeService(new MemoryCodeStore(new EmailCodeProperties(), Clock.systemUTC()),
                (recipient, code) -> deliveredCode.set(code));
        codes.send(EMAIL);

        EmailLoginService target = new EmailLoginService(codes, users, new LoginResultService(jwt));
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(database),
                new AnnotationTransactionAttributeSource()));
        login = (EmailLoginService) proxy.getProxy();
    }

    @AfterEach
    void closeDatabase() throws Exception {
        if (keepAlive != null) keepAlive.close();
    }

    @Test
    void realMapperMapsEmailCommitsLoginMetadataAndIssuesVerifiableJwt() {
        User loaded = users.selectById(41);
        assertEquals(EMAIL, loaded.getEmail());
        Map<String, Object> result = login.login("USER@EXAMPLE.COM", deliveredCode.get(), "192.0.2.12");
        assertEquals(41, jwt.getUserId((String) result.get("token")));
        assertEquals(EMAIL, ((Map<?, ?>) result.get("me")).get("email"));
        assertEquals("192.0.2.12", jdbc.queryForObject("SELECT last_login_ip FROM sys_user WHERE id=41", String.class));
        Timestamp updated = jdbc.queryForObject("SELECT last_login_time FROM sys_user WHERE id=41", Timestamp.class);
        assertNotNull(updated);
        assertTrue(updated.after(PREVIOUS_LOGIN));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Integer.class));
    }

    @Test
    void signingFailureRollsBackDatabaseButNeverRestoresConsumedCode() {
        jwtProperties.setSecret("");
        assertThrows(IllegalStateException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(PREVIOUS_LOGIN,
                jdbc.queryForObject("SELECT last_login_time FROM sys_user WHERE id=41", Timestamp.class));
        assertEquals("192.0.2.1", jdbc.queryForObject("SELECT last_login_ip FROM sys_user WHERE id=41", String.class));
        EmailCodeException replay = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, replay.getCode());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user", Integer.class));
    }

    @Test
    void nullableUniqueEmailSupportsUnboundAccountsAndRejectsDuplicateBindings() {
        jdbc.update("INSERT INTO sys_user (user_name,email,status,is_deleted) VALUES (?,NULL,1,0)", "unbound-one");
        jdbc.update("INSERT INTO sys_user (user_name,email,status,is_deleted) VALUES (?,NULL,1,0)", "unbound-two");
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE email IS NULL", Integer.class));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO sys_user (user_name,email,status,is_deleted) VALUES (?,?,1,0)",
                        "duplicate-email", EMAIL));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE email=?", Integer.class, EMAIL));
    }
}
