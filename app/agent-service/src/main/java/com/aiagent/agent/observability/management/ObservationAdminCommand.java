package com.aiagent.agent.observability.management;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** 显式离线管理员运维，不提供匿名初始化、通用密码或前端自行扩权入口。 */
public final class ObservationAdminCommand {
    private static final Set<String> ACTIONS = Set.of("CREATE", "ROTATE", "DISABLE", "REVOKE");
    private ObservationAdminCommand() { }

    /** 1、解析动作；2、读取受限凭据；3、同事务变更和撤销会话；4、输出无秘密的审计编号。 */
    public static void main(String[] args) throws Exception {
        String action = System.getenv().getOrDefault("APP_OBSERVABILITY_ADMIN_ACTION", "CREATE")
            .toUpperCase(Locale.ROOT);
        String username = environment("APP_OBSERVABILITY_ADMIN_USERNAME");
        String tenant = environment("APP_OBSERVABILITY_TENANT_ID");
        String password = Set.of("CREATE", "ROTATE").contains(action)
            ? readPassword(Path.of(environment("APP_OBSERVABILITY_ADMIN_PASSWORD_FILE"))) : null;
        try (Connection connection = DriverManager.getConnection(environment("SPRING_DATASOURCE_URL"),
            environment("SPRING_DATASOURCE_USERNAME"), environment("SPRING_DATASOURCE_PASSWORD"))) {
            String auditId = execute(connection, action, username, tenant, password);
            System.out.println("管理员操作完成：" + action + "；审计编号：" + auditId);
        }
    }

    /** 密码文件必须为当前用户独占的普通文件，符号链接和公开权限均在读取前拒绝。 */
    static String readPassword(Path path) throws Exception {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 4096) {
            throw new IllegalArgumentException("管理员密码必须来自受限的非链接普通文件");
        }
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
        if (permissions.stream().anyMatch(permission -> permission.name().startsWith("GROUP_")
            || permission.name().startsWith("OTHERS_"))) {
            throw new IllegalArgumentException("管理员密码文件只能由当前用户访问");
        }
        String password = Files.readString(path).strip();
        validatePassword(password, System.getenv("SPRING_PROFILES_ACTIVE"));
        return password;
    }

    /** 事务覆盖账号、会话和审计；审计失败不能留下已经生效的密码或停用变更。 */
    static String execute(Connection connection, String action, String username, String tenant, String password)
        throws Exception {
        validate(action, username, tenant, password);
        connection.setAutoCommit(false);
        try {
            Account account = find(connection, username);
            if (account != null && !tenant.equals(account.tenant)) {
                throw new IllegalArgumentException("账号授权租户不一致，禁止通过运维动作扩权");
            }
            boolean reused = account != null && "CREATE".equals(action);
            if ("CREATE".equals(action)) {
                account = account == null ? create(connection, username, tenant, password) : account;
            } else {
                change(connection, account, action, password);
            }
            String auditId = audit(connection, account.id, username, tenant, action, reused ? "REUSED" : "SUCCEEDED");
            connection.commit();
            return auditId;
        } catch (Exception exception) {
            connection.rollback();
            throw exception;
        }
    }

    /** 账号与租户使用既有身份字符范围，并保护非命令行调用的密码长度。 */
    private static void validate(String action, String username, String tenant, String password) {
        if (!ACTIONS.contains(action) || username == null || !username.matches("[A-Za-z0-9._-]{3,64}")
            || tenant == null || !tenant.matches("[A-Za-z0-9._:@-]{1,64}")) {
            throw new IllegalArgumentException("管理员动作、账号或租户不合法");
        }
        if (Set.of("CREATE", "ROTATE").contains(action)) {
            validatePassword(password, System.getenv("SPRING_PROFILES_ACTIVE"));
        }
    }

    /** 仅独立本地环境允许用户自选六位密码，默认及混合配置仍保持原有长度限制。 */
    static void validatePassword(String password, String profiles) {
        boolean local = "observation-local".equals(profiles);
        int minimum = local ? 6 : 16;
        if (password == null || password.length() < minimum || password.length() > 256) {
            String range = local ? "六至二百五十六" : "十六至二百五十六";
            throw new IllegalArgumentException("管理员密码长度必须为" + range + "字符");
        }
    }

    /** 锁住已有账号，避免轮换、停用和撤销交错产生没有审计对应的状态。 */
    private static Account find(Connection connection, String username) throws Exception {
        try (PreparedStatement query = connection.prepareStatement(
            "SELECT id,tenant_id,status FROM admin_account WHERE username=? FOR UPDATE")) {
            query.setString(1, username);
            try (java.sql.ResultSet result = query.executeQuery()) {
                return result.next() ? new Account(result.getLong(1), result.getString(2), result.getString(3)) : null;
            }
        }
    }

    /** CREATE 幂等但不会重置已有密码，也不会重新启用已停用账号。 */
    private static Account create(Connection connection, String username, String tenant, String password)
        throws Exception {
        try (PreparedStatement insert = connection.prepareStatement(
            "INSERT INTO admin_account(username,password_hash,tenant_id,status,created_at) VALUES(?,?,?,'ACTIVE',?)")) {
            insert.setString(1, username);
            insert.setString(2, ObservationCrypto.password(password));
            insert.setString(3, tenant);
            insert.setTimestamp(4, Timestamp.from(Instant.now()));
            insert.executeUpdate();
        }
        return find(connection, username);
    }

    /** 轮换与停用撤销全部会话；单独撤销保留密码，轮换不能隐式恢复停用账号。 */
    private static void change(Connection connection, Account account, String action, String password)
        throws Exception {
        if (account == null) {
            throw new IllegalArgumentException("管理员账号不存在");
        }
        if ("ROTATE".equals(action)) {
            if (!"ACTIVE".equals(account.status)) {
                throw new IllegalArgumentException("已停用账号不能通过轮换重新启用");
            }
            update(connection, "UPDATE admin_account SET password_hash=? WHERE id=?",
                ObservationCrypto.password(password), account.id);
        } else if ("DISABLE".equals(action)) {
            update(connection, "UPDATE admin_account SET status=? WHERE id=?", "DISABLED", account.id);
        }
        try (PreparedStatement remove = connection.prepareStatement("DELETE FROM admin_session WHERE account_id=?")) {
            remove.setLong(1, account.id);
            remove.executeUpdate();
        }
    }

    /** 固定 SQL 使用参数绑定，密码和标识不拼接到命令文本。 */
    private static void update(Connection connection, String sql, String value, long id) throws Exception {
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            update.setString(1, value);
            update.setLong(2, id);
            update.executeUpdate();
        }
    }

    /** 只保存动作和目标摘要，同事务审计编号可用于追查离线操作。 */
    private static String audit(Connection connection, long id, String username, String tenant, String action,
        String result) throws Exception {
        String auditId = UUID.randomUUID().toString();
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO admin_audit"
            + "(id,account_id,tenant_id,action,target_hash,result,created_at) VALUES(?,?,?,?,?,?,?)")) {
            insert.setString(1, auditId);
            insert.setLong(2, id);
            insert.setString(3, tenant);
            insert.setString(4, "ADMIN_" + action);
            insert.setString(5, ObservationCrypto.hash("account|" + tenant + "|" + username));
            insert.setString(6, result);
            insert.setTimestamp(7, Timestamp.from(Instant.now()));
            insert.executeUpdate();
        }
        return auditId;
    }

    /** 从明确环境变量读取初始化配置，缺失时停止而非采用默认秘密。 */
    private static String environment(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少初始化配置：" + key);
        }
        return value;
    }

    /** JDBC 查询只保留运维需要的最小账号元数据。 */
    private static final class Account {
        private final long id;
        private final String tenant;
        private final String status;

        private Account(long id, String tenant, String status) {
            this.id = id;
            this.tenant = tenant;
            this.status = status;
        }
    }
}
