package com.itxinfei.eldercare.upgrade;

import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本次依赖升级的落地取证测试（不需要 DB/Redis/云凭证，可离线运行）。
 * 目的不是重复验证业务逻辑，而是证明"运行时真正加载的就是升级后的那批 jar"，
 * 并且这些 jar 在 JDK 25 上可正常装载——避免 pom 改了、实际却因版本冲突加载到旧包这类静默失效。
 *
 * <p>版本依据（2026-11-09 复核）：以 {@code mvn -o -pl itxinfei-eldercare-web -am dependency:tree} 的
 * 完整 reactor 解析结果为准，并逐个在本机 Maven 仓库
 * （{@code settings.localRepository = D:\devops\repository}）中核对了 jar 名与入口类。
 * 注意：{@code $USERPROFILE\.m2\repository} 在本机是另一套历史残留，
 * 不能据其文件名推断运行时版本；单独执行 {@code -pl itxinfei-eldercare-web} 也会因兄弟模块未纳入
 * reactor 而得到不完整的依赖树，必须带 {@code -am}。
 */
class DependencyUpgradeSmokeTest {

    /** FQCN -> 期望承载它的构件名前缀 */
    private static final Map<String, String> EXPECTED_ARTIFACTS = new LinkedHashMap<>();

    static {
        EXPECTED_ARTIFACTS.put("com.mysql.cj.jdbc.Driver", "mysql-connector-j-8.0.33");
        EXPECTED_ARTIFACTS.put("com.alibaba.fastjson.JSON", "fastjson-2.0.57");
        EXPECTED_ARTIFACTS.put("org.redisson.Redisson", "redisson-4.8.0");
        EXPECTED_ARTIFACTS.put("com.aliyun.oss.OSSClientBuilder", "aliyun-sdk-oss-3.17.4");
        EXPECTED_ARTIFACTS.put("com.xxl.job.core.executor.impl.XxlJobSpringExecutor", "xxl-job-core-3.5.0");
        EXPECTED_ARTIFACTS.put("com.auth0.jwt.JWT", "java-jwt-4.4.0");
        EXPECTED_ARTIFACTS.put("com.github.pagehelper.PageInterceptor", "pagehelper-6.1.1");
        // 持久层构件来自 mybatis-plus-spring-boot4-starter 3.5.17 的传递依赖，
        // 精确版本由 starter + Boot 4.1.1 BOM 解析，不是根 pom 中"只纳管未被依赖"的旧版 starter。
        EXPECTED_ARTIFACTS.put("org.apache.ibatis.session.SqlSessionFactory", "mybatis-3.5.19");
        EXPECTED_ARTIFACTS.put("org.mybatis.spring.SqlSessionFactoryBean", "mybatis-spring-4.0.0");
        EXPECTED_ARTIFACTS.put("com.alibaba.druid.pool.DruidDataSource", "druid-1.2.28");
        EXPECTED_ARTIFACTS.put("cn.hutool.core.util.StrUtil", "hutool-all-5.8.48");
        EXPECTED_ARTIFACTS.put("oshi.SystemInfo", "oshi-core-6.6.5");
        // 工作流引擎已由 Activiti 换成 Flowable，入口类与构件名同时变更。
        EXPECTED_ARTIFACTS.put("org.flowable.engine.ProcessEngineConfiguration", "flowable-engine-7.2.0");
        EXPECTED_ARTIFACTS.put("com.wechat.pay.contrib.apache.httpclient.util.PemUtil", "wechatpay-apache-httpclient-0.4.7");
        EXPECTED_ARTIFACTS.put("com.google.zxing.qrcode.QRCodeWriter", "core-3.5.3");
        // Spring Security 未在本工程 pom 显式定版，由 Spring Boot 4.1.1 BOM 解析为 7.1.1。
        EXPECTED_ARTIFACTS.put("org.springframework.security.web.FilterChainProxy", "spring-security-web-7.1.1");
        // 接口文档已由 Knife4j 3.x + springfox 迁移到 springdoc-openapi 3.1.1。
        EXPECTED_ARTIFACTS.put("org.springdoc.core.properties.SpringDocConfigProperties", "springdoc-openapi-starter-common-3.1.1");
    }

    @Test
    @DisplayName("被升级组件的入口类均可在 JDK 25 下装载，且来自期望版本的 jar")
    void upgradedEntryClassesLoadFromExpectedArtifacts() {
        for (Map.Entry<String, String> entry : EXPECTED_ARTIFACTS.entrySet()) {
            Class<?> clazz = assertDoesNotLoadFailure(entry.getKey());
            String location = clazz.getProtectionDomain().getCodeSource().getLocation().toString();
            assertTrue(location.contains(entry.getValue()),
                    entry.getKey() + " 实际由 " + location + " 提供，期望构件 " + entry.getValue());
        }
    }

    @Test
    @DisplayName("MySQL 驱动坐标已切换：cj 驱动可装载并受理本工程 URL，旧类名只能由新构件提供")
    void mysqlDriverCoordinatesAreSwapped() throws SQLException {
        Class<?> driverClass = assertDoesNotLoadFailure("com.mysql.cj.jdbc.Driver");
        Driver driver = assertInstanceOfDriver(driverClass);
        assertTrue(driver.acceptsURL(
                        "127.0.0.1:3306itxinfei_eldercare_auth?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"),
                "新驱动不受理 application.yml 里的数据源 URL 形态");

        // Connector/J 8.0.x 自带 com.mysql.jdbc.Driver 兼容壳类（会打 deprecation 告警），
        // 所以这里断言的不是"旧类名不存在"，而是"它只能由新构件提供"——若类路径上还挂着
        // mysql:mysql-connector-java 旧 jar，就会出现两份驱动、按顺序随机命中其中一份。
        Class<?> legacy = assertDoesNotLoadFailure("com.mysql.jdbc.Driver");
        String legacyLocation = legacy.getProtectionDomain().getCodeSource().getLocation().toString();
        assertTrue(legacyLocation.contains("mysql-connector-j-8.0.33"),
                "com.mysql.jdbc.Driver 由 " + legacyLocation + " 提供，说明类路径上仍有旧坐标 mysql-connector-java 残留");
    }

    @Test
    @DisplayName("Redisson 连接层适配模块与运行时 spring-data-redis 4.1 唯一配对")
    void redissonSpringDataAdapterMatchesRuntimeSpringDataVersion() throws Exception {
        Class<?> factory = assertDoesNotLoadFailure("org.redisson.spring.data.connection.RedissonConnectionFactory");
        String adapter = factory.getProtectionDomain().getCodeSource().getLocation().toString();
        assertTrue(adapter.contains("redisson-spring-data-41"),
                "RedissonConnectionFactory 由 " + adapter + " 提供；"
                        + "Spring Boot 4.1.1 / spring-data-redis 4.1.1 应配对 redisson-spring-data-41");

        // 类路径上只允许存在一份适配模块。曾出现 starter 传递 -41、工程又显式依赖 -33 的情况：
        // 两者都提供 org.redisson.spring.data.connection.*，加载顺序不确定，且 -33 面向
        // Spring Data Redis 3.3.x，与 4.1 不配对，可能在运行期抛 AbstractMethodError。
        Enumeration<URL> resources = Thread.currentThread().getContextClassLoader()
                .getResources("org/redisson/spring/data/connection/RedissonConnectionFactory.class");
        List<String> adapterJars = new ArrayList<>();
        while (resources.hasMoreElements()) {
            adapterJars.add(resources.nextElement().toString());
        }
        assertEquals(1, adapterJars.size(),
                "类路径上存在多份 Redisson 适配模块（重复类）：" + adapterJars);

        Class<?> connectionFactory = assertDoesNotLoadFailure("org.springframework.data.redis.connection.RedisConnectionFactory");
        String springData = connectionFactory.getProtectionDomain().getCodeSource().getLocation().toString();
        assertTrue(springData.contains("spring-data-redis-4.1."),
                "运行时 spring-data-redis 构件为 " + springData + "，适配模块选型以它为准");

        // Spring Data Redis 4.1 中这两个类型已存在；旧版用"必须不存在"作为 2.7 的配对判据，此处反向校验。
        assertDoesNotLoadFailure("org.springframework.data.redis.connection.zset.Tuple");
        assertDoesNotLoadFailure("org.springframework.data.redis.connection.Limit");
    }

    @Test
    @DisplayName("RedissonConnection 覆盖 spring-data-redis 4.1 的 RedisConnection 全部接口方法（防运行期 AbstractMethodError）")
    void redissonConnectionImplementsAllRedisCommandsOfRuntime() throws ClassNotFoundException {
        Class<?> connection = Class.forName("org.springframework.data.redis.connection.RedisConnection", false,
                Thread.currentThread().getContextClassLoader());
        Class<?> impl = Class.forName("org.redisson.spring.data.connection.RedissonConnection", false,
                Thread.currentThread().getContextClassLoader());

        List<String> unimplemented = new ArrayList<>();
        for (Method required : connection.getMethods()) {
            if (Modifier.isStatic(required.getModifiers()) || required.isBridge() || required.isSynthetic()) {
                continue;
            }
            try {
                impl.getMethod(required.getName(), required.getParameterTypes());
            } catch (NoSuchMethodException e) {
                if (!required.isDefault()) {
                    unimplemented.add("缺少实现：" + required);
                }
            } catch (Throwable t) {
                // 参数/返回类型本身解析不了（NoClassDefFoundError），比缺实现更严重
                unimplemented.add("签名无法解析：" + required + " -> " + t);
            }
        }
        assertTrue(unimplemented.isEmpty(), () -> String.join(System.lineSeparator(), unimplemented));
    }

    @Test
    @DisplayName("Druid 1.2.28 SQL 解析器能吃下本项目的 SQL 形态（数据权限注入 + 分页 limit）")
    void druidParsesProjectSqlShapes() {
        String dataScopeSql = "select u.* from sys_user u left join sys_dept d on u.dept_no = d.dept_no"
                + " where u.is_delete = 0 and (d.dept_no = 'D001' or d.parent_id = 100) order by u.create_time desc";
        List<SQLStatement> parsed = SQLUtils.parseStatements(dataScopeSql, DbType.mysql);
        assertEquals(1, parsed.size());
        assertInstanceOfSelect(parsed.get(0));

        String formatted = SQLUtils.formatMySql(dataScopeSql);
        assertTrue(formatted.toLowerCase().contains("is_delete"), "格式化后条件丢失：" + formatted);

        String pagingSql = "select count(0) from (select b.* from bed b where b.status in (1,2)) tbl_limit_1";
        assertEquals(1, SQLUtils.parseStatements(pagingSql, DbType.mysql).size(),
                "PageHelper 生成的 count SQL 无法解析会影响所有分页接口");
    }

    private Class<?> assertDoesNotLoadFailure(String fqcn) {
        try {
            return Class.forName(fqcn, false, Thread.currentThread().getContextClassLoader());
        } catch (Throwable t) {
            throw new AssertionError(fqcn + " 在 JDK 25 下装载失败：" + t, t);
        }
    }

    private Driver assertInstanceOfDriver(Class<?> clazz) {
        try {
            Object instance = clazz.getDeclaredConstructor().newInstance();
            assertTrue(instance instanceof Driver, clazz.getName() + " 未实现 java.sql.Driver");
            return (Driver) instance;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("无法实例化驱动 " + clazz.getName() + "：" + e, e);
        }
    }

    private void assertInstanceOfSelect(SQLStatement statement) {
        assertNotNull(statement);
        assertTrue(statement instanceof SQLSelectStatement, "解析结果不是查询语句：" + statement.getClass());
    }
}
