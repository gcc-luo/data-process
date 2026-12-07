package com.example.governance.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.util.AntPathMatcher;

/** Code-owned permission registry. Database rows describe these permissions; they do not create authority. */
public final class PermissionCatalog {
    public record Entry(String code, String moduleCode, String moduleName, String actionName, String description, int sortOrder) {}
    private record Route(String method, String pattern, String permission) {}
    private static final AntPathMatcher PATHS = new AntPathMatcher();
    private static final List<Entry> ENTRIES = buildEntries();
    private static final Set<String> CODES = ENTRIES.stream().map(Entry::code).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private static final List<Route> ROUTES = buildRoutes();

    private PermissionCatalog() {}

    public static List<Entry> entries() { return ENTRIES; }
    public static Set<String> codes() { return CODES; }

    public static String moduleForComponent(String component) {
        if (component == null) return null;
        return switch (component) {
            case "system/departments" -> "system.department";
            case "system/roles" -> "system.role";
            case "system/users" -> "system.user";
            case "system/menus" -> "system.menu";
            case "system/permissions" -> "system.permission";
            case "system/audit" -> "system.audit";
            case "assets", "assets/sources" -> "datasource.source";
            case "assets/drivers" -> "datasource.driver";
            case "assets/dictionary" -> "datasource.dictionary";
            case "assets/objects" -> "datasource.object";
            case "assets/master-data" -> "datasource.master_data";
            case "processing/tasks" -> "workflow.task";
            case "tasks" -> "workflow.workflow";
            case "realtime" -> "workflow.realtime";
            case "services", "services/manage" -> "service.definition";
            case "services/spaces" -> "service.space";
            case "bi", "bi/dashboards" -> "bi.dashboard";
            case "bi/screens" -> "bi.screen";
            case "bi/datasets" -> "bi.dataset";
            case "askdata", "askdata/chat" -> "askdata.chat";
            case "askdata/knowledge" -> "askdata.knowledge";
            case "askdata/models" -> "askdata.model";
            case "askdata/logs" -> "askdata.log";
            default -> null;
        };
    }

    public static Set<String> modulesForComponent(String component) {
        return switch (component == null ? "" : component) {
            case "assets" -> Set.of("datasource.source", "datasource.driver", "datasource.dictionary", "datasource.object", "datasource.object_directory", "datasource.master_data");
            case "assets/objects" -> Set.of("datasource.object", "datasource.object_directory");
            case "assets/master-data" -> Set.of("datasource.master_data");
            case "tasks" -> Set.of("workflow.task", "workflow.workflow", "workflow.schedule");
            case "services" -> Set.of("service.definition", "service.space");
            case "services/manage" -> Set.of("service.definition");
            case "services/spaces" -> Set.of("service.space");
            case "bi" -> Set.of("bi.dashboard", "bi.dataset", "bi.screen");
            case "askdata" -> Set.of("askdata.chat", "askdata.knowledge", "askdata.model", "askdata.log");
            default -> {
                String module = moduleForComponent(component);
                yield module == null ? Set.of() : Set.of(module);
            }
        };
    }

    public static String permissionFor(HttpMethod method, String path) {
        if (method == null || path == null) return null;
        return ROUTES.stream().filter(route -> route.method().equals(method.name()) && PATHS.match(route.pattern(), path))
                .map(Route::permission).findFirst().orElse(null);
    }

    private static List<Entry> buildEntries() {
        List<Entry> values = new ArrayList<>();
        add(values, "system.department", "部门管理", "查看", "读取部门列表与详情");
        add(values, "system.department", "部门管理", "新增", "创建部门");
        add(values, "system.department", "部门管理", "修改", "修改部门资料或层级");
        add(values, "system.department", "部门管理", "删除", "删除部门");
        add(values, "system.role", "角色管理", "查看", "读取角色及授权");
        add(values, "system.role", "角色管理", "新增", "创建角色");
        add(values, "system.role", "角色管理", "修改", "修改角色资料");
        add(values, "system.role", "角色管理", "删除", "删除角色");
        add(values, "system.role", "角色管理", "配置权限", "为角色分配操作权限");
        add(values, "system.user", "用户管理", "查看", "读取用户资料");
        add(values, "system.user", "用户管理", "新增", "创建用户");
        add(values, "system.user", "用户管理", "修改", "修改用户资料");
        add(values, "system.user", "用户管理", "删除", "删除用户");
        add(values, "system.user", "用户管理", "分配角色", "调整用户关联的角色");
        add(values, "system.user", "用户管理", "启停账号", "启用或停用用户账号");
        add(values, "system.user", "用户管理", "重置密码", "为用户设置新密码");
        add(values, "system.menu", "菜单管理", "查看", "读取菜单配置");
        add(values, "system.menu", "菜单管理", "新增", "新增菜单项");
        add(values, "system.menu", "菜单管理", "修改", "修改菜单项和图标");
        add(values, "system.menu", "菜单管理", "删除", "删除菜单项");
        add(values, "system.permission", "权限管理", "查看", "查看系统登记的模块与操作权限");
        add(values, "system.audit", "审计记录", "查看", "查询平台审计记录");
        add(values, "datasource.source", "数据源管理", "查看", "读取数据源配置");
        add(values, "datasource.source", "数据源管理", "新增", "创建数据源");
        add(values, "datasource.source", "数据源管理", "修改", "修改数据源配置");
        add(values, "datasource.source", "数据源管理", "删除", "删除数据源");
        add(values, "datasource.source", "数据源管理", "测试连接", "测试数据源连接并读取元数据");
        add(values, "datasource.driver", "驱动管理", "查看", "读取 JDBC 驱动列表");
        add(values, "datasource.driver", "驱动管理", "上传", "上传 JDBC 驱动 jar");
        add(values, "datasource.driver", "驱动管理", "删除", "删除上传的 JDBC 驱动");
        add(values, "datasource.dictionary", "数据字典", "查看", "查看数据字典");
        add(values, "datasource.dictionary", "数据字典", "新增", "新增目录和字典");
        add(values, "datasource.dictionary", "数据字典", "修改", "修改目录和字典");
        add(values, "datasource.dictionary", "数据字典", "删除", "删除目录和字典");
        add(values, "datasource.dictionary", "数据字典", "导入", "导入数据字典");
        add(values, "datasource.object_directory", "数据对象目录", "查看", "查看数据对象目录");
        add(values, "datasource.object_directory", "数据对象目录", "新增", "新增数据对象目录");
        add(values, "datasource.object_directory", "数据对象目录", "修改", "修改数据对象目录");
        add(values, "datasource.object_directory", "数据对象目录", "删除", "删除数据对象目录");
        add(values, "datasource.object", "数据对象", "查看", "查看数据对象");
        add(values, "datasource.object", "数据对象", "注册", "注册物理对象");
        add(values, "datasource.object", "数据对象", "建表", "创建物理表");
        add(values, "datasource.object", "数据对象", "修改", "修改对象信息");
        add(values, "datasource.object", "数据对象", "发布结构", "发布物理表结构");
        add(values, "datasource.object", "数据对象", "删除", "删除对象登记");
        add(values, "datasource.object", "数据对象", "预览", "预览对象数据");
        add(values, "datasource.object", "数据对象", "导出", "导出对象元数据");
        add(values, "datasource.master_data", "主数据", "查看", "查看所有已登记数据对象的记录");
        add(values, "datasource.master_data", "主数据", "新增", "新增主数据记录");
        add(values, "datasource.master_data", "主数据", "修改", "修改主数据记录");
        add(values, "datasource.master_data", "主数据", "删除", "删除主数据记录");
        add(values, "datasource.master_data", "主数据", "导入", "导入主数据记录");
        add(values, "datasource.master_data", "主数据", "导出", "导出主数据记录");
        add(values, "datasource.master_data", "主数据", "查看版本", "查看主数据记录版本历史");
        add(values, "workflow.task", "任务管理", "查看", "读取任务定义与运行记录");
        add(values, "workflow.task", "任务管理", "新增", "创建任务");
        add(values, "workflow.task", "任务管理", "修改", "保存任务草稿");
        add(values, "workflow.task", "任务管理", "发布", "校验并发布任务版本");
        add(values, "workflow.task", "任务管理", "执行", "运行任务");
        add(values, "workflow.task", "任务管理", "重试", "重试失败任务");
        add(values, "workflow.task", "任务管理", "删除", "删除任务");
        add(values, "workflow.workflow", "工作流管理", "查看", "读取工作流及运行记录");
        add(values, "workflow.workflow", "工作流管理", "新增", "创建工作流");
        add(values, "workflow.workflow", "工作流管理", "修改", "保存工作流版本");
        add(values, "workflow.workflow", "工作流管理", "执行", "运行工作流");
        add(values, "workflow.workflow", "工作流管理", "重试", "重试失败工作流");
        add(values, "workflow.workflow", "工作流管理", "校验", "校验工作流定义");
        add(values, "workflow.schedule", "调度管理", "查看", "读取调度配置");
        add(values, "workflow.schedule", "调度管理", "新增", "创建调度");
        add(values, "workflow.schedule", "调度管理", "修改", "启停或修改调度");
        add(values, "workflow.schedule", "调度管理", "补跑", "按日期补跑工作流");
        add(values, "workflow.realtime", "实时同步", "查看", "读取实时同步任务");
        add(values, "workflow.realtime", "实时同步", "新增", "创建实时同步任务");
        add(values, "workflow.realtime", "实时同步", "修改", "修改实时同步配置");
        add(values, "workflow.realtime", "实时同步", "启动", "启动实时同步任务");
        add(values, "workflow.realtime", "实时同步", "停止", "停止实时同步任务");
        add(values, "service.definition", "服务管理", "查看", "读取数据服务列表与定义");
        add(values, "service.definition", "服务管理", "新增", "创建数据服务草稿");
        add(values, "service.definition", "服务管理", "修改", "修改数据服务草稿");
        add(values, "service.definition", "服务管理", "调试", "在线调试服务草稿");
        add(values, "service.definition", "服务管理", "发布", "发布数据服务不可变版本");
        add(values, "service.definition", "服务管理", "下线", "下线已发布数据服务");
        add(values, "service.definition", "服务管理", "删除", "删除草稿或已下线服务");
        add(values, "service.space", "服务空间", "查看", "读取服务空间、密钥列表与授权");
        add(values, "service.space", "服务空间", "新增", "创建企业服务空间");
        add(values, "service.space", "服务空间", "修改", "修改服务空间联系信息");
        add(values, "service.space", "服务空间", "停用", "停用服务空间");
        add(values, "service.space", "服务空间", "删除", "删除已停用的服务空间");
        add(values, "service.space", "服务空间", "密钥管理", "创建与停用空间访问密钥");
        add(values, "service.space", "服务空间", "服务授权", "授权或撤销空间对服务的访问与限流");
        add(values, "service.space", "服务空间", "调用统计", "查看空间调用统计");
        add(values, "bi.dataset", "BI数据集", "查看", "读取数据集目录树、数据集定义与数据源列表");
        add(values, "bi.dataset", "BI数据集", "新增", "创建数据集目录与数据集");
        add(values, "bi.dataset", "BI数据集", "修改", "修改数据集目录、定义与字段配置");
        add(values, "bi.dataset", "BI数据集", "删除", "删除数据集目录与数据集");
        add(values, "bi.dataset", "BI数据集", "预览", "预览数据集、解析SQL列及校验计算字段");
        add(values, "bi.dashboard", "BI仪表板", "查看", "读取仪表板目录、定义与图表数据");
        add(values, "bi.dashboard", "BI仪表板", "新增", "创建仪表板目录与仪表板");
        add(values, "bi.dashboard", "BI仪表板", "修改", "编辑仪表板布局与图表配置");
        add(values, "bi.dashboard", "BI仪表板", "删除", "删除仪表板目录与仪表板");
        add(values, "bi.dashboard", "BI仪表板", "发布", "发布或撤回仪表板");
        add(values, "bi.screen", "BI大屏", "查看", "读取大屏目录、定义与图表数据");
        add(values, "bi.screen", "BI大屏", "新增", "创建大屏目录与大屏");
        add(values, "bi.screen", "BI大屏", "修改", "编辑大屏布局与图表配置");
        add(values, "bi.screen", "BI大屏", "删除", "删除大屏目录与大屏");
        add(values, "bi.screen", "BI大屏", "发布", "发布或撤回大屏");
        add(values, "askdata.chat", "智能问数", "使用", "发起自然语言提问、多轮追问与会话管理");
        add(values, "askdata.chat", "智能问数", "导出", "导出问数结果Excel或CSV");
        add(values, "askdata.knowledge", "问数知识库", "查看", "查看知识目录、条目及执行召回调试");
        add(values, "askdata.knowledge", "问数知识库", "新增", "新增知识目录与知识条目");
        add(values, "askdata.knowledge", "问数知识库", "修改", "修改知识目录、条目、启停与重建向量索引");
        add(values, "askdata.knowledge", "问数知识库", "删除", "删除知识目录与条目（含批量删除）");
        add(values, "askdata.knowledge", "问数知识库", "导入", "导入参考文档并触发自动切片索引");
        add(values, "askdata.model", "问数模型管理", "查看", "查看模型配置与连通测试状态");
        add(values, "askdata.model", "问数模型管理", "新增", "新增模型配置");
        add(values, "askdata.model", "问数模型管理", "修改", "修改模型、启停与切换默认模型");
        add(values, "askdata.model", "问数模型管理", "删除", "删除模型配置");
        add(values, "askdata.model", "问数模型管理", "测试连接", "执行模型连通性测试");
        add(values, "askdata.log", "问答日志", "查看", "查看全员问答审计日志与统计指标");
        add(values, "askdata.log", "问答日志", "处理反馈", "标记处理点踩反馈");
        add(values, "askdata.log", "问答日志", "沉淀知识", "将问答日志一键沉淀为知识库标准SQL样例");
        add(values, "askdata.log", "问答日志", "删除", "删除或批量清理问答日志");
        return List.copyOf(values);
    }

    private static void add(List<Entry> values, String module, String moduleName, String action, String description) {
        String actionCode = switch (action) {
            case "查看" -> "read"; case "查看版本" -> "history"; case "新增" -> "create"; case "修改" -> "update"; case "删除" -> "delete";
            case "配置权限" -> "assign_permissions"; case "分配角色" -> "assign_roles"; case "启停账号" -> "set_status"; case "重置密码" -> "reset_password";
            case "测试连接" -> "test"; case "上传" -> "upload"; case "导入" -> "import"; case "导出" -> "export"; case "注册" -> "register"; case "建表" -> "create_table"; case "发布结构" -> "publish_schema"; case "预览" -> "preview"; case "刷新" -> "refresh"; case "配置数据范围" -> "manage_policy"; case "查询" -> "read";
            case "执行", "运行" -> "execute"; case "重试" -> "retry"; case "校验" -> "validate"; case "发布" -> "publish"; case "调试" -> "debug"; case "下线" -> "offline";
            case "补跑" -> "backfill"; case "启动" -> "start"; case "停止" -> "stop";
            case "提交与撤回" -> "submit"; case "审批" -> "approve"; case "管理授权" -> "manage_grant"; case "停用" -> "disable";
            case "密钥管理" -> "manage_key"; case "服务授权" -> "manage_grant"; case "调用统计" -> "read_usage"; case "管理凭据" -> "manage";
            case "使用" -> "use"; case "处理反馈" -> "feedback"; case "沉淀知识" -> "promote";
            default -> throw new IllegalArgumentException("Unsupported permission action: " + action);
        };
        String code = module + "." + actionCode;
        values.add(new Entry(code, module, moduleName, action, description, values.size() + 1));
    }

    private static List<Route> buildRoutes() {
        List<Route> routes = new ArrayList<>();
        route(routes, "GET", "/api/organization/audit/catalog", "system.audit.read");
        route(routes, "GET", "/api/organization/audit/export", "system.audit.read");
        route(routes, "GET", "/api/organization/audit", "system.audit.read");
        route(routes, "GET", "/api/organization/online", "system.user.read");
        route(routes, "POST", "/api/organization/online/*/kick", "system.user.set_status");
        route(routes, "GET", "/api/organization/users/export", "system.user.read");
        route(routes, "POST", "/api/organization/users/import", "system.user.create");
        route(routes, "GET", "/api/organization/roles/*/users", "system.role.read");
        route(routes, "POST", "/api/organization/departments", "system.department.create");
        route(routes, "POST", "/api/organization/departments/*/parent", "system.department.update");
        route(routes, "POST", "/api/organization/departments/*", "system.department.update");
        route(routes, "DELETE", "/api/organization/departments/*", "system.department.delete");
        route(routes, "POST", "/api/organization/roles", "system.role.create");
        route(routes, "POST", "/api/organization/roles/*/permissions", "system.role.assign_permissions");
        route(routes, "POST", "/api/organization/roles/*", "system.role.update");
        route(routes, "DELETE", "/api/organization/roles/*", "system.role.delete");
        route(routes, "POST", "/api/organization/users", "system.user.create");
        route(routes, "POST", "/api/organization/users/*/roles", "system.user.assign_roles");
        route(routes, "POST", "/api/organization/users/*/enabled", "system.user.set_status");
        route(routes, "POST", "/api/organization/users/*/password", "system.user.reset_password");
        route(routes, "POST", "/api/organization/users/*", "system.user.update");
        route(routes, "DELETE", "/api/organization/users/*", "system.user.delete");
        route(routes, "POST", "/api/organization/menus", "system.menu.create");
        route(routes, "POST", "/api/organization/menus/*", "system.menu.update");
        route(routes, "DELETE", "/api/organization/menus/*", "system.menu.delete");

        route(routes, "GET", "/api/data-sources/profiles", "datasource.source.read");
        route(routes, "GET", "/api/data-sources", "datasource.source.read");
        route(routes, "POST", "/api/data-sources", "datasource.source.create");
        route(routes, "POST", "/api/data-sources/batch-delete", "datasource.source.delete");
        route(routes, "GET", "/api/data-sources/*/tables", "datasource.source.test");
        route(routes, "GET", "/api/data-sources/*/columns", "datasource.source.test");
        route(routes, "POST", "/api/data-sources/*/test", "datasource.source.test");
        route(routes, "POST", "/api/data-sources/test-config", "datasource.source.test");
        route(routes, "PUT", "/api/data-sources/*", "datasource.source.update");
        route(routes, "DELETE", "/api/data-sources/*", "datasource.source.delete");
        route(routes, "GET", "/api/drivers", "datasource.driver.read");
        route(routes, "GET", "/api/object-directories", "datasource.object_directory.read");
        route(routes, "POST", "/api/object-directories/sort", "datasource.object_directory.update");
        route(routes, "POST", "/api/object-directories", "datasource.object_directory.create");
        route(routes, "PUT", "/api/object-directories/*", "datasource.object_directory.update");
        route(routes, "DELETE", "/api/object-directories/*", "datasource.object_directory.delete");
        route(routes, "GET", "/api/data-objects", "datasource.object.read");
        route(routes, "GET", "/api/data-objects/discovery", "datasource.object.register");
        route(routes, "POST", "/api/data-objects/discovery-fields", "datasource.object.register");
        route(routes, "POST", "/api/data-objects/register", "datasource.object.register");
        route(routes, "GET", "/api/data-objects/export", "datasource.object.export");
        route(routes, "GET", "/api/data-objects/*", "datasource.object.read");
        route(routes, "GET", "/api/data-objects/*/preview", "datasource.object.preview");
        route(routes, "POST", "/api/data-objects/*/schema-preview", "datasource.object.publish_schema");
        route(routes, "GET", "/api/data-object-schema-operations", "datasource.object.publish_schema");
        route(routes, "GET", "/api/data-object-schema-operations/*/actual", "datasource.object.publish_schema");
        route(routes, "POST", "/api/data-object-schema-operations/*/acknowledge", "datasource.object.publish_schema");
        route(routes, "POST", "/api/data-object-schema-operations/*/execute", "datasource.object.publish_schema");
        route(routes, "DELETE", "/api/data-object-schema-operations/*", "datasource.object.publish_schema");
        route(routes, "PUT", "/api/data-objects/*", "datasource.object.update");
        route(routes, "DELETE", "/api/data-objects/*", "datasource.object.delete");
        route(routes, "POST", "/api/data-object-operations/create-preview", "datasource.object.create_table");
        route(routes, "GET", "/api/data-object-operations", "datasource.object.create_table");
        route(routes, "POST", "/api/data-object-operations/*/execute", "datasource.object.create_table");
        route(routes, "POST", "/api/data-object-operations/*/recover", "datasource.object.create_table");
        route(routes, "POST", "/api/data-object-operations/*/resolve-absent", "datasource.object.create_table");
        route(routes, "DELETE", "/api/data-object-operations/*", "datasource.object.create_table");

        route(routes, "GET", "/api/master-data/tree", "datasource.master_data.read");
        route(routes, "GET", "/api/master-data/objects/*/template", "datasource.master_data.import");
        route(routes, "POST", "/api/master-data/objects/*/import", "datasource.master_data.import");
        route(routes, "GET", "/api/master-data/objects/*/export", "datasource.master_data.export");
        route(routes, "GET", "/api/master-data/objects/*/history", "datasource.master_data.history");
        route(routes, "GET", "/api/master-data/history/*", "datasource.master_data.history");
        route(routes, "POST", "/api/master-data/objects/*/query", "datasource.master_data.read");
        route(routes, "POST", "/api/master-data/objects/*/records", "datasource.master_data.create");
        route(routes, "PUT", "/api/master-data/objects/*/records", "datasource.master_data.update");
        route(routes, "DELETE", "/api/master-data/objects/*/records", "datasource.master_data.delete");
        route(routes, "GET", "/api/master-data/objects/*", "datasource.master_data.read");
        route(routes, "GET", "/api/dictionary/**", "datasource.dictionary.read");
        route(routes, "POST", "/api/dictionary/directories/sort", "datasource.dictionary.update");
        route(routes, "POST", "/api/dictionary/import", "datasource.dictionary.import");
        route(routes, "POST", "/api/dictionary/**", "datasource.dictionary.create");
        route(routes, "PUT", "/api/dictionary/**", "datasource.dictionary.update");
        route(routes, "DELETE", "/api/dictionary/**", "datasource.dictionary.delete");
        route(routes, "POST", "/api/drivers", "datasource.driver.upload");
        route(routes, "DELETE", "/api/drivers/*", "datasource.driver.delete");

        route(routes, "POST", "/api/workflows/validate", "workflow.workflow.validate");
        route(routes, "GET", "/api/task-directories", "workflow.task.read");
        route(routes, "POST", "/api/task-directories", "workflow.task.create");
        route(routes, "POST", "/api/task-directories/sort", "workflow.task.update");
        route(routes, "PUT", "/api/task-directories/*", "workflow.task.update");
        route(routes, "DELETE", "/api/task-directories/*", "workflow.task.delete");
        route(routes, "GET", "/api/orch/components", "workflow.task.read");
        route(routes, "GET", "/api/tasks", "workflow.task.read");
        route(routes, "POST", "/api/tasks", "workflow.task.create");
        route(routes, "GET", "/api/tasks/*/draft", "workflow.task.read");
        route(routes, "PUT", "/api/tasks/*/draft", "workflow.task.update");
        route(routes, "POST", "/api/tasks/*/validate", "workflow.task.update");
        route(routes, "POST", "/api/tasks/*/publish", "workflow.task.publish");
        route(routes, "GET", "/api/tasks/*/versions", "workflow.task.read");
        route(routes, "GET", "/api/tasks/*/versions/*", "workflow.task.read");
        route(routes, "POST", "/api/tasks/*/copy", "workflow.task.create");
        route(routes, "PUT", "/api/tasks/*", "workflow.task.update");
        route(routes, "DELETE", "/api/tasks/*", "workflow.task.delete");
        route(routes, "POST", "/api/tasks/*/runs", "workflow.task.execute");
        route(routes, "GET", "/api/tasks/*/runs", "workflow.task.read");
        route(routes, "POST", "/api/tasks/*/runs/*/retry", "workflow.task.retry");
        route(routes, "POST", "/api/tasks/*/stop", "workflow.task.execute");
        route(routes, "GET", "/api/tasks/*/schedule", "workflow.task.read");
        route(routes, "PUT", "/api/tasks/*/schedule", "workflow.task.update");
        route(routes, "DELETE", "/api/tasks/*/schedule", "workflow.task.update");
        route(routes, "POST", "/api/orch/test-run", "workflow.task.execute");
        route(routes, "POST", "/api/orch/query-preview", "workflow.task.execute");
        route(routes, "POST", "/api/orch/schema", "workflow.task.read");
        route(routes, "POST", "/api/orch/validate", "workflow.task.update");
        route(routes, "GET", "/api/task-runs/*/logs", "workflow.task.read");
        route(routes, "GET", "/api/task-runs/*/nodes/*/preview", "workflow.task.read");
        route(routes, "GET", "/api/task-runs/*", "workflow.task.read");
        route(routes, "GET", "/api/workflows", "workflow.workflow.read");
        route(routes, "POST", "/api/workflows", "workflow.workflow.create");
        route(routes, "POST", "/api/workflows/*/versions", "workflow.workflow.update");
        route(routes, "GET", "/api/workflows/*/versions/*", "workflow.workflow.read");
        route(routes, "POST", "/api/workflows/*/runs", "workflow.workflow.execute");
        route(routes, "GET", "/api/workflows/*/runs", "workflow.workflow.read");
        route(routes, "POST", "/api/workflows/*/schedules", "workflow.schedule.create");
        route(routes, "POST", "/api/workflows/*/backfill", "workflow.schedule.backfill");
        route(routes, "GET", "/api/schedules", "workflow.schedule.read");
        route(routes, "POST", "/api/schedules/*/enabled", "workflow.schedule.update");
        route(routes, "GET", "/api/runs/*", "workflow.workflow.read");
        route(routes, "POST", "/api/runs/*/retry", "workflow.workflow.retry");

        route(routes, "GET", "/api/realtime-jobs", "workflow.realtime.read");
        route(routes, "POST", "/api/realtime-jobs", "workflow.realtime.create");
        route(routes, "PUT", "/api/realtime-jobs/*/settings", "workflow.realtime.update");
        route(routes, "POST", "/api/realtime-jobs/*/start", "workflow.realtime.start");
        route(routes, "POST", "/api/realtime-jobs/*/stop", "workflow.realtime.stop");

        route(routes, "GET", "/api/data-service-admin/services", "service.definition.read");
        route(routes, "POST", "/api/data-service-admin/services", "service.definition.create");
        route(routes, "GET", "/api/data-service-admin/services/*/grants", "service.definition.read");
        route(routes, "GET", "/api/data-service-admin/services/*/documentation", "service.definition.read");
        route(routes, "GET", "/api/data-service-admin/services/*", "service.definition.read");
        route(routes, "PUT", "/api/data-service-admin/services/*/draft", "service.definition.update");
        route(routes, "POST", "/api/data-service-admin/services/*/debug", "service.definition.debug");
        route(routes, "POST", "/api/data-service-admin/services/*/publish", "service.definition.publish");
        route(routes, "POST", "/api/data-service-admin/services/*/offline", "service.definition.offline");
        route(routes, "DELETE", "/api/data-service-admin/services/*", "service.definition.delete");
        route(routes, "GET", "/api/data-service-admin/spaces", "service.space.read");
        route(routes, "POST", "/api/data-service-admin/spaces", "service.space.create");
        route(routes, "GET", "/api/data-service-admin/spaces/*/keys", "service.space.read");
        route(routes, "GET", "/api/data-service-admin/spaces/*/services", "service.space.read");
        route(routes, "GET", "/api/data-service-admin/spaces/*/documentation", "service.space.read");
        route(routes, "GET", "/api/data-service-admin/spaces/*/usage", "service.space.read_usage");
        route(routes, "GET", "/api/data-service-admin/spaces/*", "service.space.read");
        route(routes, "PUT", "/api/data-service-admin/spaces/*", "service.space.update");
        route(routes, "DELETE", "/api/data-service-admin/spaces/*", "service.space.delete");
        route(routes, "POST", "/api/data-service-admin/spaces/*/disable", "service.space.disable");
        route(routes, "POST", "/api/data-service-admin/spaces/*/keys", "service.space.manage_key");
        route(routes, "POST", "/api/data-service-admin/spaces/*/keys/*/disable", "service.space.manage_key");
        route(routes, "PUT", "/api/data-service-admin/spaces/*/services/*", "service.space.manage_grant");
        route(routes, "DELETE", "/api/data-service-admin/spaces/*/services/*", "service.space.manage_grant");

        route(routes, "GET", "/api/bi/datasets/tree", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets/folders", "bi.dataset.create");
        route(routes, "PUT", "/api/bi/datasets/folders/*", "bi.dataset.update");
        route(routes, "DELETE", "/api/bi/datasets/folders/*", "bi.dataset.delete");
        route(routes, "GET", "/api/bi/datasets/sources", "bi.dataset.read");
        route(routes, "GET", "/api/bi/datasets/sources/*/tables", "bi.dataset.read");
        route(routes, "GET", "/api/bi/datasets/sources/*/columns", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets/preview", "bi.dataset.preview");
        route(routes, "POST", "/api/bi/datasets/sql/parse-fields", "bi.dataset.preview");
        route(routes, "POST", "/api/bi/datasets/calc-field/validate", "bi.dataset.preview");
        route(routes, "GET", "/api/bi/datasets/*", "bi.dataset.read");
        route(routes, "POST", "/api/bi/datasets", "bi.dataset.create");
        route(routes, "PUT", "/api/bi/datasets/*", "bi.dataset.update");
        route(routes, "DELETE", "/api/bi/datasets/*", "bi.dataset.delete");
        route(routes, "POST", "/api/bi/datasets/*/sync-fields", "bi.dataset.update");
        route(routes, "GET", "/api/bi/dashboards/tree", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/dashboards/folders", "bi.dashboard.create");
        route(routes, "PUT", "/api/bi/dashboards/folders/*", "bi.dashboard.update");
        route(routes, "DELETE", "/api/bi/dashboards/folders/*", "bi.dashboard.delete");
        route(routes, "POST", "/api/bi/dashboards/*/publish", "bi.dashboard.publish");
        route(routes, "POST", "/api/bi/dashboards/*/unpublish", "bi.dashboard.publish");
        route(routes, "GET", "/api/bi/dashboards/*/share", "bi.dashboard.read");
        route(routes, "PUT", "/api/bi/dashboards/*/share", "bi.dashboard.publish");
        route(routes, "DELETE", "/api/bi/dashboards/*/share", "bi.dashboard.publish");
        route(routes, "GET", "/api/bi/dashboards/*", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/dashboards", "bi.dashboard.create");
        route(routes, "PUT", "/api/bi/dashboards/*", "bi.dashboard.update");
        route(routes, "DELETE", "/api/bi/dashboards/*", "bi.dashboard.delete");
        route(routes, "GET", "/api/bi/screens/tree", "bi.screen.read");
        route(routes, "POST", "/api/bi/screens/folders", "bi.screen.create");
        route(routes, "PUT", "/api/bi/screens/folders/*", "bi.screen.update");
        route(routes, "DELETE", "/api/bi/screens/folders/*", "bi.screen.delete");
        route(routes, "POST", "/api/bi/screens/*/publish", "bi.screen.publish");
        route(routes, "POST", "/api/bi/screens/*/unpublish", "bi.screen.publish");
        route(routes, "GET", "/api/bi/screens/*/published", "bi.screen.read");
        route(routes, "GET", "/api/bi/screens/*/share", "bi.screen.read");
        route(routes, "PUT", "/api/bi/screens/*/share", "bi.screen.publish");
        route(routes, "DELETE", "/api/bi/screens/*/share", "bi.screen.publish");
        route(routes, "GET", "/api/bi/screens/*", "bi.screen.update");
        route(routes, "POST", "/api/bi/screens/*/restore", "bi.screen.update");
        route(routes, "POST", "/api/bi/screens", "bi.screen.create");
        route(routes, "PUT", "/api/bi/screens/*", "bi.screen.update");
        route(routes, "DELETE", "/api/bi/screens/*", "bi.screen.delete");
        route(routes, "POST", "/api/bi/screens/chart-data", "bi.screen.read");
        route(routes, "POST", "/api/bi/screens/field-values", "bi.screen.read");
        route(routes, "POST", "/api/bi/screens/export/excel", "bi.screen.read");
        route(routes, "GET", "/api/bi/charts/dashboard/*", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/charts/data", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/charts/field-values", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/charts/export/excel", "bi.dashboard.read");
        route(routes, "POST", "/api/bi/charts", "bi.dashboard.update");
        route(routes, "PUT", "/api/bi/charts/*", "bi.dashboard.update");
        route(routes, "DELETE", "/api/bi/charts/*", "bi.dashboard.update");

        route(routes, "GET", "/api/askdata/targets/sources/*/tables", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/targets", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/sessions/*/messages", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/sessions", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/sessions", "askdata.chat.use");
        route(routes, "PUT", "/api/askdata/sessions/*", "askdata.chat.use");
        route(routes, "DELETE", "/api/askdata/sessions/*", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/chat/stream", "askdata.chat.use");
        route(routes, "POST", "/api/askdata/messages/*/feedback", "askdata.chat.use");
        route(routes, "GET", "/api/askdata/messages/*/export", "askdata.chat.export");

        route(routes, "GET", "/api/askdata/knowledge/dirs", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/dirs/sort", "askdata.knowledge.update");
        route(routes, "POST", "/api/askdata/knowledge/dirs", "askdata.knowledge.create");
        route(routes, "PUT", "/api/askdata/knowledge/dirs/*", "askdata.knowledge.update");
        route(routes, "DELETE", "/api/askdata/knowledge/dirs/*", "askdata.knowledge.delete");
        route(routes, "POST", "/api/askdata/knowledge/import-doc", "askdata.knowledge.import");
        route(routes, "POST", "/api/askdata/knowledge/batch-delete", "askdata.knowledge.delete");
        route(routes, "POST", "/api/askdata/knowledge/reindex-all", "askdata.knowledge.update");
        route(routes, "POST", "/api/askdata/knowledge/test-sql", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/retrieval-debug", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge/*/reindex", "askdata.knowledge.update");
        route(routes, "GET", "/api/askdata/knowledge/targets", "askdata.knowledge.read");
        route(routes, "GET", "/api/askdata/knowledge", "askdata.knowledge.read");
        route(routes, "POST", "/api/askdata/knowledge", "askdata.knowledge.create");
        route(routes, "PUT", "/api/askdata/knowledge/*", "askdata.knowledge.update");
        route(routes, "DELETE", "/api/askdata/knowledge/*", "askdata.knowledge.delete");

        route(routes, "POST", "/api/askdata/models/test-draft", "askdata.model.test");
        route(routes, "POST", "/api/askdata/models/*/test", "askdata.model.test");
        route(routes, "POST", "/api/askdata/models/*/default", "askdata.model.update");
        route(routes, "GET", "/api/askdata/models", "askdata.model.read");
        route(routes, "POST", "/api/askdata/models", "askdata.model.create");
        route(routes, "PUT", "/api/askdata/models/*", "askdata.model.update");
        route(routes, "DELETE", "/api/askdata/models/*", "askdata.model.delete");

        route(routes, "GET", "/api/askdata/logs/stats", "askdata.log.read");
        route(routes, "GET", "/api/askdata/logs/*", "askdata.log.read");
        route(routes, "POST", "/api/askdata/logs/*/promote", "askdata.log.promote");
        route(routes, "PUT", "/api/askdata/logs/*/feedback-status", "askdata.log.feedback");
        route(routes, "GET", "/api/askdata/logs", "askdata.log.read");
        route(routes, "POST", "/api/askdata/logs/batch-delete", "askdata.log.delete");
        route(routes, "DELETE", "/api/askdata/logs", "askdata.log.delete");
        route(routes, "DELETE", "/api/askdata/logs/*", "askdata.log.delete");
        return List.copyOf(routes);
    }

    private static void route(List<Route> routes, String method, String pattern, String permission) {
        if (!CODES.contains(permission)) throw new IllegalStateException("Unregistered API permission: " + permission);
        routes.add(new Route(method, pattern, permission));
    }
}
