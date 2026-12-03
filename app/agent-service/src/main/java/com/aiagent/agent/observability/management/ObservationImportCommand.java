package com.aiagent.agent.observability.management;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 受控离线导入入口；凭据通过环境注入，文件只能由当前用户读取，不提供匿名 HTTP 写入口。 */
public final class ObservationImportCommand {
    private ObservationImportCommand() { }

    /** 1、读取受限文件；2、核对显式租户和来源摘要；3、事务导入与审计；4、只打印结果标识。 */
    public static void main(String[] args) throws Exception {
        Path path = Path.of(environment("APP_OBSERVABILITY_IMPORT_FILE"));
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path) || Files.size(path) > 16 * 1024 * 1024) {
            throw new IllegalArgumentException("导入文件必须为受限的普通文件且不超过十六 MiB");
        }
        java.util.Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
        if (permissions.stream().anyMatch(permission -> permission.name().startsWith("GROUP_")
            || permission.name().startsWith("OTHERS_"))) {
            throw new IllegalArgumentException("导入文件权限必须限制为当前用户");
        }
        DriverManagerDataSource source = new DriverManagerDataSource(environment("SPRING_DATASOURCE_URL"),
            environment("SPRING_DATASOURCE_USERNAME"), environment("SPRING_DATASOURCE_PASSWORD"));
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.setQueryTimeout(10);
        ObservationImportService service = new ObservationImportService(jdbc, new DataSourceTransactionManager(source));
        String target = service.importFile(Files.readAllBytes(path), environment("APP_OBSERVABILITY_IMPORT_SHA256"),
            environment("APP_OBSERVABILITY_IMPORT_TYPE"), environment("APP_OBSERVABILITY_TENANT_ID"),
            environment("APP_OBSERVABILITY_ADMIN_USERNAME"));
        System.out.println("受控导入完成，目标标识：" + target + "；原始正文与凭据未写入日志。");
    }

    /** 导入参数必须显式提供，禁止默认选择租户或来源。 */
    private static String environment(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少导入配置：" + key);
        }
        return value;
    }
}
