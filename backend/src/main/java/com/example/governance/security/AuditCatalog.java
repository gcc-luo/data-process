package com.example.governance.security;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Code-owned audit display registry: rows keep stable codes, Chinese labels are centralized here. */
public final class AuditCatalog {
    public record Entry(String code, String label) {}

    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("auth.login", "登录"),
            Map.entry("department.create", "新增部门"), Map.entry("department.update", "修改部门"), Map.entry("department.move", "移动部门"), Map.entry("department.delete", "删除部门"),
            Map.entry("role.create", "新增角色"), Map.entry("role.update", "修改角色"), Map.entry("role.delete", "删除角色"), Map.entry("role.permissions", "配置角色权限"), Map.entry("role.menus", "配置角色菜单"),
            Map.entry("user.create", "新增用户"), Map.entry("user.update", "修改用户"), Map.entry("user.delete", "删除用户"), Map.entry("user.roles", "分配用户角色"), Map.entry("user.enabled", "启停用户账号"), Map.entry("user.password", "重置用户密码"), Map.entry("user.password.self", "修改本人密码"), Map.entry("user.kick", "踢出在线会话"),
            Map.entry("menu.create", "新增菜单"), Map.entry("menu.update", "修改菜单"), Map.entry("menu.delete", "删除菜单"), Map.entry("menu.reorder", "菜单排序"),
            Map.entry("datasource.create", "新增数据源"), Map.entry("datasource.update", "修改数据源"), Map.entry("datasource.delete", "删除数据源"),
            Map.entry("driver.upload", "上传驱动"), Map.entry("driver.delete", "删除驱动"),
            Map.entry("object.directory.sort", "数据对象目录排序"), Map.entry("object.directory.create", "新增数据对象目录"), Map.entry("object.directory.update", "修改数据对象目录"), Map.entry("object.directory.delete", "删除数据对象目录"), Map.entry("object.register", "注册数据对象"), Map.entry("object.create_table", "创建数据对象物理表"), Map.entry("object.publish_schema", "发布数据对象结构"), Map.entry("object.update", "修改数据对象"), Map.entry("object.delete", "删除数据对象登记"), Map.entry("object.preview", "预览数据对象"), Map.entry("object.export", "导出数据对象"), Map.entry("object.classification.update", "配置字段分级"), Map.entry("object.lineage.update", "配置字段血缘"),
            Map.entry("dictionary.directory.sort", "字典目录排序"), Map.entry("dictionary.directory.create", "新增字典目录"), Map.entry("dictionary.directory.update", "修改字典目录"), Map.entry("dictionary.directory.delete", "删除字典目录"),
            Map.entry("dictionary.create", "新增数据字典"), Map.entry("dictionary.update", "修改数据字典"), Map.entry("dictionary.delete", "删除数据字典"), Map.entry("dictionary.import", "导入数据字典"),
            Map.entry("master_data.create", "新增主数据记录"), Map.entry("master_data.update", "修改主数据记录"), Map.entry("master_data.delete", "删除主数据记录"), Map.entry("master_data.import", "导入主数据"), Map.entry("master_data.export", "导出主数据"), Map.entry("master_data.template", "下载主数据模板"), Map.entry("master_data.history", "查看主数据版本记录"),
            Map.entry("dataset.create", "登记数据集"), Map.entry("dataset.delete", "删除数据集"), Map.entry("dataset.refresh", "刷新数据集"), Map.entry("dataset.policy", "配置数据范围"), Map.entry("dataset.policy.revoke", "撤销数据范围"),
            Map.entry("task.create", "新增任务"), Map.entry("task.update", "修改任务信息"), Map.entry("task.draft", "保存任务草稿"), Map.entry("task.publish", "发布任务"), Map.entry("task.version", "保存任务版本"), Map.entry("task.copy", "复制任务"), Map.entry("task.delete", "删除任务"), Map.entry("task.run", "执行任务"), Map.entry("task.stop", "停止任务"), Map.entry("task.retry", "重试任务"), Map.entry("task.schedule", "配置任务定时"), Map.entry("task.schedule.delete", "删除任务定时"), Map.entry("task.schedule.fire", "任务调度触发"),
            Map.entry("directory.create", "新增任务目录"), Map.entry("directory.update", "修改任务目录"), Map.entry("directory.delete", "删除任务目录"), Map.entry("directory.sort", "任务目录排序"),
            Map.entry("workflow.create", "新增工作流"), Map.entry("workflow.version", "保存工作流版本"), Map.entry("workflow.run", "执行工作流"), Map.entry("workflow.retry", "重试工作流"), Map.entry("workflow.backfill", "补跑工作流"), Map.entry("workflow.schedule.fire", "调度触发"),
            Map.entry("schedule.create", "新增调度"),
            Map.entry("realtime.create", "新增实时同步"), Map.entry("realtime.settings", "修改实时同步配置"), Map.entry("realtime.start", "启动实时同步"), Map.entry("realtime.stop", "停止实时同步"),
            Map.entry("service.create", "新增数据服务"), Map.entry("service.draft", "保存服务草稿"), Map.entry("service.debug", "调试数据服务"), Map.entry("service.publish", "发布数据服务"), Map.entry("service.offline", "下线数据服务"), Map.entry("service.delete", "删除数据服务"),
            Map.entry("service.submit", "提交发布申请"), Map.entry("service.withdraw", "撤回发布申请"), Map.entry("service.approve", "审批发布申请"), Map.entry("service.grant", "授予调用方访问"), Map.entry("service.revoke", "撤销调用方访问"), Map.entry("service.caller.create", "新增调用方"), Map.entry("service.caller.disable", "停用调用方"),
            Map.entry("service.space.create", "新增服务空间"), Map.entry("service.space.update", "修改服务空间"), Map.entry("service.space.disable", "停用服务空间"), Map.entry("service.space.delete", "删除服务空间"), Map.entry("service.space.key.create", "创建空间密钥"), Map.entry("service.space.key.disable", "停用空间密钥"), Map.entry("service.space.grant", "授权服务空间"), Map.entry("service.space.revoke", "撤销空间授权"),
            Map.entry("report.create", "新增报表"), Map.entry("report.update", "修改报表"), Map.entry("report.delete", "删除报表"),
            Map.entry("dashboard.create", "新增看板"), Map.entry("dashboard.update", "修改看板"), Map.entry("dashboard.delete", "删除看板"),
            Map.entry("bi.dataset.folder.create", "新增BI数据集目录"),
            Map.entry("bi.dataset.folder.update", "修改BI数据集目录"),
            Map.entry("bi.dataset.folder.delete", "删除BI数据集目录"),
            Map.entry("bi.dataset.create", "新增BI数据集"),
            Map.entry("bi.dataset.update", "修改BI数据集"),
            Map.entry("bi.dataset.delete", "删除BI数据集"),
            Map.entry("bi.dataset.sync", "同步BI数据集字段"),
            Map.entry("bi.dashboard.folder.create", "新增BI仪表板目录"),
            Map.entry("bi.screen.folder.create", "新增BI大屏目录"),
            Map.entry("bi.dashboard.folder.update", "修改BI仪表板目录"),
            Map.entry("bi.screen.folder.update", "修改BI大屏目录"),
            Map.entry("bi.dashboard.folder.delete", "删除BI仪表板目录"),
            Map.entry("bi.screen.folder.delete", "删除BI大屏目录"),
            Map.entry("bi.dashboard.create", "新增BI仪表板"),
            Map.entry("bi.screen.create", "新增BI大屏"),
            Map.entry("bi.dashboard.update", "修改BI仪表板"),
            Map.entry("bi.screen.update", "修改BI大屏"),
            Map.entry("bi.dashboard.delete", "删除BI仪表板"),
            Map.entry("bi.screen.delete", "删除BI大屏"),
            Map.entry("bi.dashboard.publish", "发布BI仪表板"),
            Map.entry("bi.screen.restore", "恢复BI大屏草稿"),
            Map.entry("bi.screen.publish", "发布BI大屏"),
            Map.entry("bi.dashboard.unpublish", "撤回BI仪表板"),
            Map.entry("bi.screen.unpublish", "撤回BI大屏"),
            Map.entry("bi.screen.share.save", "配置BI大屏分享"),
            Map.entry("bi.screen.share.delete", "取消BI大屏分享"),
            Map.entry("bi.dashboard.share.save", "配置BI仪表板分享"),
            Map.entry("bi.dashboard.share.delete", "取消BI仪表板分享"),
            Map.entry("bi.chart.create", "新增BI图表"),
            Map.entry("bi.chart.update", "修改BI图表"),
            Map.entry("bi.chart.delete", "删除BI图表"),
            Map.entry("askdata.model.create", "新增问数模型"),
            Map.entry("askdata.model.update", "修改问数模型"),
            Map.entry("askdata.model.default", "切换默认问数模型"),
            Map.entry("askdata.model.test", "测试问数模型连通性"),
            Map.entry("askdata.model.delete", "删除问数模型"),
            Map.entry("askdata.knowledge_dir.create", "新增问数知识目录"),
            Map.entry("askdata.knowledge_dir.update", "修改问数知识目录"),
            Map.entry("askdata.knowledge_dir.delete", "删除问数知识目录"),
            Map.entry("askdata.knowledge_dir.sort", "问数知识目录排序"),
            Map.entry("askdata.knowledge.create", "新增问数知识"),
            Map.entry("askdata.knowledge.update", "修改问数知识"),
            Map.entry("askdata.knowledge.delete", "删除问数知识"),
            Map.entry("askdata.knowledge.import", "导入问数知识文档"),
            Map.entry("askdata.knowledge.reindex", "重建问数知识索引"),
            Map.entry("askdata.knowledge.reindex_all", "全量重建问数知识索引"),
            Map.entry("askdata.chat.ask", "智能问数提问"),
            Map.entry("askdata.chat.session_create", "新建问数会话"),
            Map.entry("askdata.chat.session_update", "修改问数会话"),
            Map.entry("askdata.chat.session_delete", "删除问数会话"),
            Map.entry("askdata.chat.feedback", "提交问数反馈"),
            Map.entry("askdata.chat.export", "导出问数结果"),
            Map.entry("askdata.log.feedback_status", "更新问答反馈状态"),
            Map.entry("askdata.log.promote", "问答沉淀为知识"),
            Map.entry("askdata.log.delete", "删除问答日志"),
            Map.entry("audit.purge", "审计清理"));

    private static final Map<String, String> OBJECT_TYPES = Map.ofEntries(
            Map.entry("user", "用户"), Map.entry("account", "账号"), Map.entry("department", "部门"), Map.entry("role", "角色"), Map.entry("menu", "菜单"), Map.entry("dictionary", "数据字典"), Map.entry("dictionary_directory", "字典目录"), Map.entry("data_object", "数据对象"), Map.entry("object_directory", "数据对象目录"), Map.entry("master_data_record", "主数据记录"),
            Map.entry("datasource", "数据源"), Map.entry("driver", "JDBC 驱动"), Map.entry("dataset", "数据集"), Map.entry("task", "任务"), Map.entry("task_directory", "任务目录"), Map.entry("task_run", "任务运行"), Map.entry("workflow", "工作流"), Map.entry("run", "运行实例"),
            Map.entry("schedule", "调度"), Map.entry("realtime", "实时同步"), Map.entry("service", "数据服务"), Map.entry("caller", "调用方"), Map.entry("service_space", "服务空间"), Map.entry("service_key", "空间密钥"), Map.entry("report", "报表"), Map.entry("dashboard", "看板"),
            Map.entry("bi_dataset_folder", "BI数据集目录"),
            Map.entry("bi_dataset", "BI数据集"),
            Map.entry("bi_dashboard_folder", "BI仪表板目录"),
            Map.entry("bi_screen_folder", "BI大屏目录"),
            Map.entry("bi_dashboard", "BI仪表板"),
            Map.entry("bi_screen", "BI大屏"),
            Map.entry("bi_chart", "BI图表"),
            Map.entry("askdata_model", "问数模型"),
            Map.entry("askdata_knowledge", "问数知识"),
            Map.entry("askdata_knowledge_dir", "问数知识目录"),
            Map.entry("askdata_session", "问数会话"),
            Map.entry("askdata_message", "问数消息"),
            Map.entry("askdata_log", "问答日志"));

    private static final Map<String, String> RESULTS = Map.of("SUCCESS", "成功", "FAILURE", "失败");

    private AuditCatalog() {}

    public static String actionLabel(String code) { return ACTIONS.getOrDefault(code, code); }
    public static String objectTypeLabel(String code) { return OBJECT_TYPES.getOrDefault(code, code); }
    public static String resultLabel(String code) { return RESULTS.getOrDefault(code, code); }

    public static List<Entry> actions() { return entries(ACTIONS); }
    public static List<Entry> objectTypes() { return entries(OBJECT_TYPES); }
    public static List<Entry> results() { return entries(RESULTS); }

    private static List<Entry> entries(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> new Entry(entry.getKey(), entry.getValue())).sorted(Comparator.comparing(Entry::code)).toList();
    }
}
