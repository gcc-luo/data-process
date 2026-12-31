package com.example.governance.agent.tools.system;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.organization.OrganizationService;
import com.example.governance.organization.OrganizationService.Department;
import com.example.governance.organization.OrganizationService.Role;
import com.example.governance.organization.OrganizationService.User;
import com.example.governance.security.AccountCredentials;
import com.example.governance.security.AuditLog;
import com.example.governance.security.PasswordPolicy;
import com.example.governance.security.PermissionGrantDeniedException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** System administration tools for departments, roles, users, and audit logs. */
@Configuration
public class SystemTools {

    private static final String DOMAIN = "system";
    private static final long DEFAULT_ADMIN_ID = 1L;

    private static final String PERM_DEPT_READ = "system.department.read";
    private static final String PERM_ROLE_READ = "system.role.read";
    private static final String PERM_USER_READ = "system.user.read";
    private static final String PERM_USER_CREATE = "system.user.create";
    private static final String PERM_USER_UPDATE = "system.user.update";
    private static final String PERM_USER_SET_STATUS = "system.user.set_status";
    private static final String PERM_USER_ASSIGN_ROLES = "system.user.assign_roles";
    private static final String PERM_USER_DELETE = "system.user.delete";
    private static final String PERM_AUDIT_READ = "system.audit.read";

    private static final String KEYWORD_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"可选的关键字过滤\"}"
                    + "}}";

    private static final String USER_LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"按账号、姓名、邮箱或手机模糊筛选\"},"
                    + "\"departmentId\":{\"type\":\"integer\",\"description\":\"按部门 ID 筛选\"},"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"按启用状态筛选\"}"
                    + "}}";

    private static final String AUDIT_SEARCH_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"action\":{\"type\":\"string\",\"description\":\"操作码精确筛选\"},"
                    + "\"actor\":{\"type\":\"string\",\"description\":\"操作者账号精确筛选\"},"
                    + "\"result\":{\"type\":\"string\",\"description\":\"SUCCESS 或 FAILURE\"},"
                    + "\"from\":{\"type\":\"string\",\"description\":\"开始时间（yyyy-MM-ddTHH:mm 或 yyyy-MM-dd）\"},"
                    + "\"to\":{\"type\":\"string\",\"description\":\"结束时间（yyyy-MM-ddTHH:mm 或 yyyy-MM-dd）\"},"
                    + "\"beforeId\":{\"type\":\"integer\",\"description\":\"仅返回小于该 ID 的记录\"},"
                    + "\"offset\":{\"type\":\"integer\",\"description\":\"偏移量，默认 0\",\"default\":0},"
                    + "\"limit\":{\"type\":\"integer\",\"description\":\"返回条数 (1-100)，默认 20\",\"default\":20}"
                    + "}}";

    private static final String USER_CREATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"username\":{\"type\":\"string\",\"description\":\"登录账号\"},"
                    + "\"nickname\":{\"type\":\"string\",\"description\":\"显示姓名\"},"
                    + "\"email\":{\"type\":\"string\",\"description\":\"邮箱\"},"
                    + "\"phone\":{\"type\":\"string\",\"description\":\"手机号\"},"
                    + "\"password\":{\"type\":\"string\",\"description\":\"初始密码（至少8位且满足复杂度要求）\"},"
                    + "\"departmentId\":{\"type\":\"integer\",\"description\":\"所属部门 ID\"},"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"是否启用，默认 true\",\"default\":true},"
                    + "\"roles\":{\"type\":\"array\",\"description\":\"可选角色 ID 列表\",\"items\":{\"type\":\"integer\"}}"
                    + "},"
                    + "\"required\":[\"username\",\"password\",\"departmentId\"]}";

    private static final String USER_UPDATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"用户 ID\"},"
                    + "\"username\":{\"type\":\"string\",\"description\":\"登录账号（省略则保持不变）\"},"
                    + "\"nickname\":{\"type\":\"string\",\"description\":\"显示姓名（省略则保持不变）\"},"
                    + "\"email\":{\"type\":\"string\",\"description\":\"邮箱（省略则保持不变）\"},"
                    + "\"phone\":{\"type\":\"string\",\"description\":\"手机号（省略则保持不变）\"},"
                    + "\"departmentId\":{\"type\":\"integer\",\"description\":\"部门 ID（省略则保持不变）\"},"
                    + "\"enabled\":{\"type\":\"boolean\",\"description\":\"是否启用（需 system.user.set_status 权限）\"},"
                    + "\"roles\":{\"type\":\"array\",\"description\":\"角色 ID 列表（需 system.user.assign_roles 权限）\",\"items\":{\"type\":\"integer\"}}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String USER_ID_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"目标用户 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private final OrganizationService organizationService;
    private final AccountCredentials accountCredentials;
    private final AuditLog auditLog;

    public SystemTools(
            OrganizationService organizationService,
            AccountCredentials accountCredentials,
            AuditLog auditLog) {
        this.organizationService = organizationService;
        this.accountCredentials = accountCredentials;
        this.auditLog = auditLog;
    }

    @Bean
    public PlatformAgentTool systemDeptListTool() {
        return new SystemDeptListTool();
    }

    @Bean
    public PlatformAgentTool systemRoleListTool() {
        return new SystemRoleListTool();
    }

    @Bean
    public PlatformAgentTool systemUserListTool() {
        return new SystemUserListTool();
    }

    @Bean
    public PlatformAgentTool systemAuditSearchTool() {
        return new SystemAuditSearchTool();
    }

    @Bean
    public PlatformAgentTool systemUserCreateTool() {
        return new SystemUserCreateTool();
    }

    @Bean
    public PlatformAgentTool systemUserUpdateTool() {
        return new SystemUserUpdateTool();
    }

    @Bean
    public PlatformAgentTool systemUserDisableTool() {
        return new SystemUserDisableTool();
    }

    @Bean
    public PlatformAgentTool systemUserDeleteTool() {
        return new SystemUserDeleteTool();
    }

    /** Explicit allow-list projection: never emits password hashes, security versions, or tokens. */
    private static Map<String, Object> toSafeUserView(User u) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", u.id());
        map.put("username", u.username());
        map.put("nickname", u.nickname());
        map.put("email", u.email());
        map.put("phone", u.phone());
        map.put("departmentId", u.departmentId());
        map.put("enabled", u.enabled());
        map.put("roles", u.roles());
        map.put("createdAt", u.createdAt() == null ? null : u.createdAt().toString());
        map.put("lastLoginAt", u.lastLoginAt() == null ? null : u.lastLoginAt().toString());
        return map;
    }

    private Optional<User> findUser(long id) {
        return organizationService.allUsers().stream()
                .filter(u -> u.id() == id)
                .findFirst();
    }

    private static Long parsePositiveLong(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            return null;
        }
        long val = node.asLong();
        return val >= 1 ? val : null;
    }

    private static boolean isInvalidPositiveLong(JsonNode args, String field) {
        return args != null && args.hasNonNull(field) && parsePositiveLong(args, field) == null;
    }

    private static String optionalText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field) || !args.get(field).isTextual()) {
            return null;
        }
        String value = args.get(field).asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static boolean containsIgnoreCase(String value, String kw) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(kw);
    }

    private static Set<Long> parseRoleIds(JsonNode rolesNode) {
        if (rolesNode == null || rolesNode.isNull()) {
            return null;
        }
        if (!rolesNode.isArray()) {
            throw new IllegalArgumentException("roles 必须为整数数组");
        }
        Set<Long> roleIds = new LinkedHashSet<>();
        for (JsonNode n : rolesNode) {
            if (!n.isIntegralNumber() || !n.canConvertToLong() || n.asLong() < 1) {
                throw new IllegalArgumentException("roles 数组中包含无效的角色 ID");
            }
            roleIds.add(n.asLong());
        }
        return roleIds;
    }

    private static LocalDateTime parseDateTime(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        if (s.length() == 10) {
            LocalDate date = LocalDate.parse(s);
            return endOfDay ? date.atTime(23, 59, 59) : date.atStartOfDay();
        }
        if (s.length() == 16) {
            s = s + ":00";
        }
        return LocalDateTime.parse(s);
    }

    private static List<Map<String, Object>> refreshUser(long userId) {
        return List.of(Map.of("type", "refresh", "target", "system-user", "id", userId));
    }

    private final class SystemDeptListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.dept.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询平台组织部门列表，可按名称或负责人关键字筛选";
        }

        @Override
        public String inputSchemaJson() {
            return KEYWORD_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_DEPT_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String rawKw = optionalText(args, "keyword");
            String kw = rawKw == null ? "" : rawKw.toLowerCase(Locale.ROOT);
            List<Department> items = organizationService.snapshot(Set.of(PERM_DEPT_READ)).departments().stream()
                    .filter(d -> kw.isEmpty() || containsIgnoreCase(d.name(), kw) || containsIgnoreCase(d.leader(), kw))
                    .toList();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 个部门", data);
        }
    }

    private final class SystemRoleListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.role.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询平台角色列表及其授权权限码，可按关键字筛选";
        }

        @Override
        public String inputSchemaJson() {
            return KEYWORD_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_ROLE_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String rawKw = optionalText(args, "keyword");
            String kw = rawKw == null ? "" : rawKw.toLowerCase(Locale.ROOT);
            List<Role> items = organizationService.snapshot(Set.of(PERM_ROLE_READ)).roles().stream()
                    .filter(r -> kw.isEmpty()
                            || containsIgnoreCase(r.name(), kw)
                            || containsIgnoreCase(r.roleKey(), kw)
                            || containsIgnoreCase(r.description(), kw))
                    .toList();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 个角色", data);
        }
    }

    private final class SystemUserListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.user.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询平台用户列表（仅返回非敏感资料，绝不包含密码哈希或会话令牌）";
        }

        @Override
        public String inputSchemaJson() {
            return USER_LIST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_USER_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String rawKw = optionalText(args, "keyword");
            String kw = rawKw == null ? "" : rawKw.toLowerCase(Locale.ROOT);
            if (isInvalidPositiveLong(args, "departmentId")) {
                return ToolResult.fail("departmentId 必须为正整数");
            }
            Long deptId = parsePositiveLong(args, "departmentId");
            Boolean enabled = null;
            if (args != null && args.hasNonNull("enabled")) {
                if (!args.get("enabled").isBoolean()) {
                    return ToolResult.fail("enabled 必须为布尔值");
                }
                enabled = args.get("enabled").asBoolean();
            }
            Boolean enabledFilter = enabled;
            List<Map<String, Object>> items = organizationService.allUsers().stream()
                    .filter(u -> deptId == null || u.departmentId() == deptId)
                    .filter(u -> enabledFilter == null || u.enabled() == enabledFilter)
                    .filter(u -> kw.isEmpty()
                            || containsIgnoreCase(u.username(), kw)
                            || containsIgnoreCase(u.nickname(), kw)
                            || containsIgnoreCase(u.email(), kw)
                            || containsIgnoreCase(u.phone(), kw))
                    .map(SystemTools::toSafeUserView)
                    .toList();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 个用户", data);
        }
    }

    private final class SystemAuditSearchTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.audit.search";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "分页检索平台安全审计日志";
        }

        @Override
        public String inputSchemaJson() {
            return AUDIT_SEARCH_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_AUDIT_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String action = optionalText(args, "action");
            String actor = optionalText(args, "actor");
            String result = optionalText(args, "result");
            if (result != null) {
                result = result.toUpperCase(Locale.ROOT);
                if (!Set.of("SUCCESS", "FAILURE").contains(result)) {
                    return ToolResult.fail("result 参数仅支持 SUCCESS 或 FAILURE");
                }
            }
            if (isInvalidPositiveLong(args, "beforeId")) {
                return ToolResult.fail("beforeId 必须为正整数");
            }
            Long beforeId = parsePositiveLong(args, "beforeId");
            int offset = 0;
            if (args != null && args.hasNonNull("offset")) {
                if (!args.get("offset").isIntegralNumber() || !args.get("offset").canConvertToInt()) {
                    return ToolResult.fail("offset 必须为整数");
                }
                offset = args.get("offset").asInt();
                if (offset < 0 || offset > 100000) {
                    return ToolResult.fail("offset 必须在 0-100000 之间");
                }
            }
            int limit = 20;
            if (args != null && args.hasNonNull("limit")) {
                if (!args.get("limit").isIntegralNumber() || !args.get("limit").canConvertToInt()) {
                    return ToolResult.fail("limit 必须为整数");
                }
                limit = args.get("limit").asInt();
                if (limit < 1 || limit > 100) {
                    return ToolResult.fail("limit 必须在 1-100 之间");
                }
            }
            try {
                LocalDateTime from = parseDateTime(optionalText(args, "from"), false);
                LocalDateTime to = parseDateTime(optionalText(args, "to"), true);
                AuditLog.Filter filter = new AuditLog.Filter(action, actor, result, from, to, beforeId);
                int total = auditLog.count(filter);
                List<AuditLog.Event> events = auditLog.list(filter, offset, limit);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("items", events);
                data.put("total", total);
                data.put("offset", offset);
                data.put("limit", limit);
                return ToolResult.ok("共查询到 " + total + " 条审计记录（本次返回 " + events.size() + " 条）", data);
            } catch (RuntimeException ex) {
                return ToolResult.fail("审计查询参数无效: " + ex.getMessage());
            }
        }
    }

    private final class SystemUserCreateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.user.create";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "创建新平台用户账号，强制校验密码复杂度且返回值绝不包含密码";
        }

        @Override
        public String inputSchemaJson() {
            return USER_CREATE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_USER_CREATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String username = optionalText(args, "username");
            if (username == null) {
                return ToolResult.fail("缺少有效的 username 参数");
            }
            if (args == null || !args.hasNonNull("password") || !args.get("password").isTextual()) {
                return ToolResult.fail("缺少有效的 password 参数");
            }
            String password = args.get("password").asText();
            try {
                PasswordPolicy.validate(password, username);
            } catch (IllegalArgumentException ex) {
                return ToolResult.fail("密码不符合安全策略: " + ex.getMessage());
            }
            Long departmentId = parsePositiveLong(args, "departmentId");
            if (departmentId == null) {
                return ToolResult.fail("缺少有效的 departmentId 参数");
            }
            String nickname = optionalText(args, "nickname");
            String email = optionalText(args, "email");
            String phone = optionalText(args, "phone");

            boolean enabled = true;
            if (args.hasNonNull("enabled")) {
                if (!args.get("enabled").isBoolean()) {
                    return ToolResult.fail("enabled 必须为布尔值");
                }
                enabled = args.get("enabled").asBoolean();
                if (!enabled && !ctx.permissions().contains(PERM_USER_SET_STATUS)) {
                    return ToolResult.fail("设置停用状态需要 " + PERM_USER_SET_STATUS + " 权限");
                }
            }

            Set<Long> roles;
            try {
                Set<Long> parsedRoles = parseRoleIds(args.get("roles"));
                roles = parsedRoles == null ? Set.of() : parsedRoles;
            } catch (IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            }
            if (!roles.isEmpty() && !ctx.permissions().contains(PERM_USER_ASSIGN_ROLES)) {
                return ToolResult.fail("分配角色需要 " + PERM_USER_ASSIGN_ROLES + " 权限");
            }

            try {
                long id = organizationService.createUser(
                        username,
                        nickname == null ? username : nickname,
                        email,
                        phone,
                        password,
                        departmentId,
                        enabled,
                        roles,
                        ctx.permissions());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("username", username);
                data.put("nickname", nickname == null ? username : nickname);
                data.put("email", email);
                data.put("phone", phone);
                data.put("departmentId", departmentId);
                data.put("enabled", enabled);
                data.put("roles", roles);
                return ToolResult.okWithUi(
                        "已创建用户: " + username + " (ID=" + id + ")",
                        data,
                        refreshUser(id));
            } catch (IllegalArgumentException | IllegalStateException | PermissionGrantDeniedException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (DataIntegrityViolationException ex) {
                return ToolResult.fail("账号已存在或关联部门/角色无效");
            }
        }
    }

    private final class SystemUserUpdateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.user.update";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "更新用户资料（省略字段保持原值不变；变更角色或启停状态需对应子权限）";
        }

        @Override
        public String inputSchemaJson() {
            return USER_UPDATE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_USER_UPDATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            if (args == null || !args.isObject()) {
                return ToolResult.fail("参数必须为 JSON 对象");
            }
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            Optional<User> existingOpt = findUser(id);
            if (existingOpt.isEmpty()) {
                return ToolResult.fail("用户不存在: " + id);
            }
            User existing = existingOpt.get();

            String username = existing.username();
            if (args.has("username")) {
                String parsedUsername = optionalText(args, "username");
                if (parsedUsername == null) {
                    return ToolResult.fail("username 必须为非空字符串");
                }
                username = parsedUsername;
            }
            String nickname = args.has("nickname") ? optionalText(args, "nickname") : existing.nickname();
            String email = args.has("email") ? optionalText(args, "email") : existing.email();
            String phone = args.has("phone") ? optionalText(args, "phone") : existing.phone();

            long departmentId = existing.departmentId();
            if (args.hasNonNull("departmentId")) {
                Long parsedDept = parsePositiveLong(args, "departmentId");
                if (parsedDept == null) {
                    return ToolResult.fail("departmentId 必须为正整数");
                }
                departmentId = parsedDept;
            }

            boolean enabled = existing.enabled();
            if (args.hasNonNull("enabled")) {
                if (!args.get("enabled").isBoolean()) {
                    return ToolResult.fail("enabled 必须为布尔值");
                }
                boolean requestedEnabled = args.get("enabled").asBoolean();
                if (existing.enabled() && !requestedEnabled) {
                    return ToolResult.fail("停用账号属于高危操作，请使用 system.user.disable 工具发起确认");
                }
                if (requestedEnabled != existing.enabled() && !ctx.permissions().contains(PERM_USER_SET_STATUS)) {
                    return ToolResult.fail("修改账号启停状态需要 " + PERM_USER_SET_STATUS + " 权限");
                }
                enabled = requestedEnabled;
            }

            Set<Long> roles = existing.roles();
            if (args.hasNonNull("roles")) {
                Set<Long> parsedRoles;
                try {
                    parsedRoles = parseRoleIds(args.get("roles"));
                } catch (IllegalArgumentException ex) {
                    return ToolResult.fail(ex.getMessage());
                }
                if (!parsedRoles.equals(existing.roles()) && !ctx.permissions().contains(PERM_USER_ASSIGN_ROLES)) {
                    return ToolResult.fail("调整用户角色需要 " + PERM_USER_ASSIGN_ROLES + " 权限");
                }
                roles = parsedRoles;
            }

            try {
                organizationService.updateUser(
                        id, username, nickname, email, phone, departmentId, enabled, roles, ctx.permissions());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("username", username);
                data.put("nickname", nickname);
                data.put("email", email);
                data.put("phone", phone);
                data.put("departmentId", departmentId);
                data.put("enabled", enabled);
                data.put("roles", roles);
                return ToolResult.okWithUi("已更新用户: " + username, data, refreshUser(id));
            } catch (IllegalArgumentException | IllegalStateException | PermissionGrantDeniedException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (DataIntegrityViolationException ex) {
                return ToolResult.fail("账号名冲突或关联部门/角色无效");
            }
        }
    }

    private final class SystemUserDisableTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.user.disable";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "停用指定用户账号并立即吊销其登录会话（高风险操作，禁止停用自己和默认管理员）";
        }

        @Override
        public String inputSchemaJson() {
            return USER_ID_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_USER_SET_STATUS);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return new ToolPreview("停用用户", "缺少有效的用户 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<User> found = findUser(id);
            if (found.isEmpty()) {
                return new ToolPreview("停用用户", "用户不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的用户"));
            }
            User user = found.get();
            List<String> warnings = new ArrayList<>();
            warnings.add("停用后该账号的现有会话将立即失效，且无法继续登录");
            if (id == ctx.userId()) {
                warnings.add("禁止停用当前登录账号");
            } else if (id == DEFAULT_ADMIN_ID) {
                warnings.add("默认管理员账号不能停用");
            } else if (!user.enabled()) {
                warnings.add("该账号当前已处于停用状态");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", user.id());
            row.put("账号", user.username());
            row.put("姓名", user.nickname());
            row.put("当前状态", user.enabled() ? "启用" : "停用");
            return new ToolPreview(
                    "停用用户：" + user.username(),
                    "即将停用用户「" + user.username() + "」（" + user.nickname() + "）",
                    List.of("ID", "账号", "姓名", "当前状态"),
                    List.of(row),
                    warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            if (id == ctx.userId()) {
                return ToolResult.fail("禁止停用当前登录账号");
            }
            if (id == DEFAULT_ADMIN_ID) {
                return ToolResult.fail("默认管理员账号不能停用");
            }
            Optional<User> found = findUser(id);
            if (found.isEmpty()) {
                return ToolResult.fail("用户不存在: " + id);
            }
            try {
                accountCredentials.setEnabled(id, false);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("username", found.get().username());
                data.put("enabled", false);
                return ToolResult.okWithUi(
                        "已停用用户: " + found.get().username(),
                        data,
                        refreshUser(id));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }
    }

    private final class SystemUserDeleteTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "system.user.delete";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "删除指定用户账号并解除角色关联（高风险操作，禁止删除自己和默认管理员）";
        }

        @Override
        public String inputSchemaJson() {
            return USER_ID_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_USER_DELETE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return new ToolPreview("删除用户", "缺少有效的用户 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<User> found = findUser(id);
            if (found.isEmpty()) {
                return new ToolPreview("删除用户", "用户不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的用户"));
            }
            User user = found.get();
            List<String> warnings = new ArrayList<>();
            warnings.add("删除后账号将被停用、标记删除并解除全部角色关联，会话立即失效");
            if (id == ctx.userId()) {
                warnings.add("禁止删除当前登录账号");
            } else if (id == DEFAULT_ADMIN_ID) {
                warnings.add("不能删除默认管理员账号");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", user.id());
            row.put("账号", user.username());
            row.put("姓名", user.nickname());
            row.put("部门ID", user.departmentId());
            row.put("角色数", user.roles().size());
            return new ToolPreview(
                    "删除用户：" + user.username(),
                    "即将删除用户「" + user.username() + "」（" + user.nickname() + "，关联 " + user.roles().size() + " 个角色）",
                    List.of("ID", "账号", "姓名", "部门ID", "角色数"),
                    List.of(row),
                    warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            if (id == ctx.userId()) {
                return ToolResult.fail("禁止删除当前登录账号");
            }
            if (id == DEFAULT_ADMIN_ID) {
                return ToolResult.fail("不能删除默认管理员账号");
            }
            Optional<User> found = findUser(id);
            if (found.isEmpty()) {
                return ToolResult.fail("用户不存在: " + id);
            }
            try {
                organizationService.deleteUser(id, ctx.username());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("username", found.get().username());
                data.put("deleted", true);
                return ToolResult.okWithUi(
                        "已删除用户: " + found.get().username(),
                        data,
                        refreshUser(id));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }
    }
}
