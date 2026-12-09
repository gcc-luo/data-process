package com.example.governance.home;

import com.example.governance.security.AuditCatalog;
import com.example.governance.security.PermissionCatalog;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class HomeOverviewService {
    private static final DateTimeFormatter DATE_LABEL_FMT = DateTimeFormatter.ofPattern("MM-dd");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record UserProfile(String username, String nickname, List<String> roles) {}

    public record TypeCount(String type, long count) {}

    public record AssetsSummary(
            long dataSources,
            long drivers,
            long dictionaries,
            long dataObjects,
            List<TypeCount> sourceTypeDistribution) {}

    public record ProcessingTrendPoint(String date, long success, long failed, Double rate) {}

    public record RecentTaskRun(
            long id,
            String name,
            int currentVersion,
            String directoryName,
            String latestState,
            String latestRunAt,
            String errorMessage) {}

    public record ProcessingSummary(
            long totalTasks,
            long publishedTasks,
            long scheduledTasks,
            long runsInRange,
            long successRunsInRange,
            long failedRunsInRange,
            Double successRate,
            List<ProcessingTrendPoint> trend,
            List<RecentTaskRun> recentRuns) {}

    public record RecentRealtimeJob(
            long id,
            String name,
            String sourceName,
            String targetName,
            String state,
            long processed,
            int intervalSeconds,
            String lastSuccess,
            String lastError) {}

    public record RealtimeSummary(
            long totalJobs,
            long runningJobs,
            long stoppedJobs,
            long errorJobs,
            List<RecentRealtimeJob> recentJobs) {}

    public record ServiceTrendPoint(String date, long calls, long avgLatencyMs, Double successRate) {}

    public record RecentServiceItem(
            long id,
            String name,
            String state,
            Long publishedVersion,
            String method,
            String path,
            long callsInRange,
            long avgLatencyMs) {}

    public record ServicesSummary(
            long totalServices,
            long publishedServices,
            long draftServices,
            long offlineServices,
            long spaces,
            long callsInRange,
            Double successRate,
            long avgLatencyMs,
            List<ServiceTrendPoint> trend,
            List<RecentServiceItem> recentServices) {}

    public record BiSummary(
            long datasets,
            long dashboards,
            long publishedDashboards,
            long screens,
            long publishedScreens,
            long shares) {}

    public record AskDataTrendPoint(String date, long total, long success) {}

    public record AskDataSummary(
            long models,
            long knowledgeItems,
            long pendingKnowledgeItems,
            long sessionsInRange,
            long queriesInRange,
            long successQueriesInRange,
            long sqlErrorCount,
            long llmErrorCount,
            long blockedCount,
            List<AskDataTrendPoint> trend) {}

    public record RecentAuditItem(
            long id,
            String occurredAt,
            String username,
            String action,
            String actionLabel,
            String objectType,
            String objectTypeLabel,
            String objectId,
            String result,
            String resultLabel) {}

    public record SystemSummary(
            long users,
            long departments,
            long roles,
            boolean canReadAudit,
            List<RecentAuditItem> recentAudits) {}

    public record AttentionItem(
            String module,
            String level,
            String title,
            String description,
            String actionLabel,
            String targetSection,
            String targetChild) {}

    public record OverviewResponse(
            int days,
            UserProfile user,
            List<String> allowedModules,
            AssetsSummary assets,
            ProcessingSummary processing,
            RealtimeSummary realtime,
            ServicesSummary services,
            BiSummary bi,
            AskDataSummary askdata,
            SystemSummary system,
            List<AttentionItem> attentionItems) {}

    private final JdbcTemplate jdbc;

    public HomeOverviewService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public OverviewResponse overview(String username, int days) {
        int normalizedDays = days == 30 ? 30 : 7;
        UserProfile user = loadUserProfile(username);
        Set<String> granted = loadGrantedPermissions(username);

        List<String> allowedModules = resolveAllowedModules(granted);
        Set<String> moduleSet = new HashSet<>(allowedModules);

        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(normalizedDays - 1L);
        Timestamp rangeStart = Timestamp.valueOf(startDate.atStartOfDay());

        List<AttentionItem> attentionItems = new ArrayList<>();

        AssetsSummary assets = moduleSet.contains("assets") ? loadAssets() : null;
        ProcessingSummary processing = moduleSet.contains("processing")
                ? loadProcessing(startDate, today, rangeStart, attentionItems) : null;
        RealtimeSummary realtime = moduleSet.contains("realtime")
                ? loadRealtime(attentionItems) : null;
        ServicesSummary services = moduleSet.contains("services")
                ? loadServices(startDate, today, rangeStart, attentionItems) : null;
        BiSummary bi = moduleSet.contains("bi")
                ? loadBi(attentionItems) : null;
        AskDataSummary askdata = moduleSet.contains("askdata")
                ? loadAskData(startDate, today, rangeStart, attentionItems) : null;
        SystemSummary system = moduleSet.contains("system")
                ? loadSystem(granted.contains("system.audit.read")) : null;

        return new OverviewResponse(
                normalizedDays,
                user,
                allowedModules,
                assets,
                processing,
                realtime,
                services,
                bi,
                askdata,
                system,
                attentionItems);
    }

    private UserProfile loadUserProfile(String username) {
        List<Map<String, Object>> users = jdbc.queryForList(
                "SELECT username, nickname FROM users WHERE username=? AND deleted=FALSE", username);
        String resolvedUsername = username;
        String nickname = username;
        if (!users.isEmpty()) {
            Object u = users.get(0).get("username");
            Object n = users.get(0).get("nickname");
            if (u != null) resolvedUsername = String.valueOf(u);
            if (n != null && !String.valueOf(n).isBlank()) nickname = String.valueOf(n);
        }
        List<String> roles = jdbc.queryForList(
                "SELECT r.name FROM roles r "
                        + "JOIN user_roles ur ON ur.role_id=r.id "
                        + "JOIN users u ON u.id=ur.user_id "
                        + "WHERE u.username=? AND u.deleted=FALSE AND r.enabled=TRUE "
                        + "ORDER BY r.sort_order, r.id",
                String.class, username);
        return new UserProfile(resolvedUsername, nickname, roles);
    }

    private Set<String> loadGrantedPermissions(String username) {
        Set<String> granted = new HashSet<>(jdbc.queryForList(
                "SELECT DISTINCT rp.permission FROM role_permissions rp "
                        + "JOIN user_roles ur ON ur.role_id=rp.role_id "
                        + "JOIN roles r ON r.id=ur.role_id AND r.enabled=TRUE "
                        + "JOIN users u ON u.id=ur.user_id "
                        + "WHERE u.username=? AND u.enabled=TRUE AND u.deleted=FALSE",
                String.class, username));
        granted.retainAll(PermissionCatalog.codes());
        return granted;
    }

    private List<String> resolveAllowedModules(Set<String> granted) {
        List<String> modules = new ArrayList<>();
        if (hasAnyPrefix(granted, "datasource.")) modules.add("assets");
        if (hasAnyPrefix(granted, "workflow.task.")) modules.add("processing");
        if (hasAnyPrefix(granted, "workflow.realtime.")) modules.add("realtime");
        if (hasAnyPrefix(granted, "service.")) modules.add("services");
        if (hasAnyPrefix(granted, "bi.")) modules.add("bi");
        if (hasAnyPrefix(granted, "askdata.")) modules.add("askdata");
        if (hasAnyPrefix(granted, "system.")) modules.add("system");
        return modules;
    }

    private boolean hasAnyPrefix(Set<String> granted, String prefix) {
        return granted.stream().anyMatch(code -> code.startsWith(prefix));
    }

    private AssetsSummary loadAssets() {
        long dataSources = queryCount("SELECT COUNT(*) FROM data_sources");
        long drivers = queryCount("SELECT COUNT(*) FROM jdbc_drivers");
        long dictionaries = queryCount("SELECT COUNT(*) FROM dictionary_entries");
        long dataObjects = queryCount("SELECT COUNT(*) FROM data_objects");
        List<TypeCount> distribution = jdbc.query(
                "SELECT source_type, COUNT(*) AS cnt FROM data_sources GROUP BY source_type ORDER BY cnt DESC, source_type ASC",
                (rs, row) -> new TypeCount(rs.getString(1), rs.getLong(2)));
        return new AssetsSummary(dataSources, drivers, dictionaries, dataObjects, distribution);
    }

    private ProcessingSummary loadProcessing(
            LocalDate startDate, LocalDate today, Timestamp rangeStart, List<AttentionItem> attentionItems) {
        long totalTasks = queryCount("SELECT COUNT(*) FROM processing_tasks");
        long publishedTasks = queryCount("SELECT COUNT(*) FROM processing_tasks WHERE current_version > 0");
        long scheduledTasks = queryCount("SELECT COUNT(*) FROM task_schedules WHERE enabled = TRUE");

        Map<LocalDate, long[]> buckets = initDateBuckets(startDate, today, 2);
        List<Object[]> runRows = jdbc.query(
                "SELECT created_at, state FROM task_runs WHERE created_at >= ?",
                (rs, row) -> new Object[]{rs.getTimestamp(1), rs.getString(2)},
                rangeStart);

        long runsInRange = 0;
        long successRuns = 0;
        long failedRuns = 0;
        for (Object[] row : runRows) {
            Timestamp ts = (Timestamp) row[0];
            String state = row[1] == null ? "" : String.valueOf(row[1]);
            runsInRange++;
            boolean ok = "SUCCEEDED".equals(state);
            boolean fail = "FAILED".equals(state) || "INTERRUPTED".equals(state);
            if (ok) successRuns++;
            if (fail) failedRuns++;
            if (ts != null) {
                LocalDate d = ts.toLocalDateTime().toLocalDate();
                long[] counts = buckets.get(d);
                if (counts != null) {
                    if (ok) counts[0]++;
                    if (fail) counts[1]++;
                }
            }
        }

        List<ProcessingTrendPoint> trend = new ArrayList<>();
        for (Map.Entry<LocalDate, long[]> entry : buckets.entrySet()) {
            long ok = entry.getValue()[0];
            long fail = entry.getValue()[1];
            long finished = ok + fail;
            Double rate = finished == 0 ? null : round1(ok * 100.0 / finished);
            trend.add(new ProcessingTrendPoint(entry.getKey().format(DATE_LABEL_FMT), ok, fail, rate));
        }

        long finishedTotal = successRuns + failedRuns;
        Double overallRate = finishedTotal == 0 ? null : round1(successRuns * 100.0 / finishedTotal);

        List<RecentTaskRun> recentRuns = jdbc.query(
                "SELECT t.id, t.name, t.current_version, d.name AS dir_name, "
                        + "r.state, r.started_at, r.finished_at, r.created_at, r.error_message "
                        + "FROM processing_tasks t "
                        + "LEFT JOIN task_directories d ON d.id = t.directory_id "
                        + "LEFT JOIN ("
                        + "  SELECT tr.task_id, tr.state, tr.started_at, tr.finished_at, tr.created_at, tr.error_message "
                        + "  FROM task_runs tr "
                        + "  WHERE tr.id IN (SELECT MAX(id) FROM task_runs GROUP BY task_id)"
                        + ") r ON r.task_id = t.id "
                        + "ORDER BY CASE WHEN r.created_at IS NULL THEN 1 ELSE 0 END, r.created_at DESC, t.id DESC",
                (rs, row) -> {
                    Timestamp ts = rs.getTimestamp("finished_at");
                    if (ts == null) ts = rs.getTimestamp("started_at");
                    if (ts == null) ts = rs.getTimestamp("created_at");
                    return new RecentTaskRun(
                            rs.getLong("id"),
                            rs.getString("name"),
                            rs.getInt("current_version"),
                            rs.getString("dir_name") == null ? "任务目录" : rs.getString("dir_name"),
                            rs.getString("state"),
                            formatTimestamp(ts),
                            rs.getString("error_message"));
                });

        int failedAttentionCount = 0;
        for (RecentTaskRun run : recentRuns) {
            if (("FAILED".equals(run.latestState()) || "INTERRUPTED".equals(run.latestState())) && failedAttentionCount < 3) {
                String desc = run.directoryName()
                        + (run.latestRunAt() != null ? " · " + run.latestRunAt() : "")
                        + (run.errorMessage() != null && !run.errorMessage().isBlank() ? " · " + run.errorMessage() : "");
                attentionItems.add(new AttentionItem(
                        "processing",
                        "danger",
                        "处理任务「" + run.name() + "」最近运行异常",
                        desc,
                        "去排查",
                        "processing",
                        "tasks"));
                failedAttentionCount++;
            }
        }

        List<RecentTaskRun> limitedRuns = recentRuns.size() > 8 ? recentRuns.subList(0, 8) : recentRuns;
        return new ProcessingSummary(
                totalTasks,
                publishedTasks,
                scheduledTasks,
                runsInRange,
                successRuns,
                failedRuns,
                overallRate,
                trend,
                limitedRuns);
    }

    private RealtimeSummary loadRealtime(List<AttentionItem> attentionItems) {
        List<RecentRealtimeJob> allJobs = jdbc.query(
                "SELECT j.id, j.name, s.name AS source_name, t.name AS target_name, "
                        + "j.state, j.processed, j.interval_seconds, j.last_success, j.last_error "
                        + "FROM realtime_jobs j "
                        + "LEFT JOIN data_sources s ON s.id = j.source_id "
                        + "LEFT JOIN data_sources t ON t.id = j.target_id "
                        + "ORDER BY CASE WHEN j.state='ERROR' OR (j.last_error IS NOT NULL AND TRIM(j.last_error) <> '') THEN 0 "
                        + "WHEN j.state='RUNNING' THEN 1 ELSE 2 END, j.id DESC",
                (rs, row) -> new RecentRealtimeJob(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("source_name") == null ? "—" : rs.getString("source_name"),
                        rs.getString("target_name") == null ? "—" : rs.getString("target_name"),
                        rs.getString("state"),
                        rs.getLong("processed"),
                        rs.getInt("interval_seconds"),
                        formatTimestamp(rs.getTimestamp("last_success")),
                        rs.getString("last_error")));

        long total = allJobs.size();
        long running = 0;
        long stopped = 0;
        long error = 0;
        int attCount = 0;
        for (RecentRealtimeJob job : allJobs) {
            boolean hasErr = "ERROR".equals(job.state()) || "FAILED".equals(job.state())
                    || (job.lastError() != null && !job.lastError().isBlank());
            if (hasErr) {
                error++;
                if (attCount < 3) {
                    attentionItems.add(new AttentionItem(
                            "realtime",
                            "danger",
                            "实时同步「" + job.name() + "」存在异常",
                            job.sourceName() + " → " + job.targetName()
                                    + (job.lastError() != null && !job.lastError().isBlank() ? " · " + job.lastError() : ""),
                            "去处理",
                            "realtime",
                            null));
                    attCount++;
                }
            } else if ("RUNNING".equals(job.state())) {
                running++;
            } else {
                stopped++;
            }
        }

        List<RecentRealtimeJob> limited = allJobs.size() > 8 ? allJobs.subList(0, 8) : allJobs;
        return new RealtimeSummary(total, running, stopped, error, limited);
    }

    private ServicesSummary loadServices(
            LocalDate startDate, LocalDate today, Timestamp rangeStart, List<AttentionItem> attentionItems) {
        long totalServices = queryCount("SELECT COUNT(*) FROM object_services");
        long publishedServices = queryCount("SELECT COUNT(*) FROM object_services WHERE state='PUBLISHED'");
        long draftServices = queryCount("SELECT COUNT(*) FROM object_services WHERE state='DRAFT'");
        long offlineServices = queryCount("SELECT COUNT(*) FROM object_services WHERE state='OFFLINE'");
        long spaces = queryCount("SELECT COUNT(*) FROM service_spaces");

        // [calls, success, durationSum, durationCount]
        Map<LocalDate, long[]> dateBuckets = initDateBuckets(startDate, today, 4);
        Map<Long, long[]> perServiceStats = new HashMap<>();

        List<Object[]> invRows = jdbc.query(
                "SELECT service_id, started_at, outcome, duration_ms FROM object_service_invocations WHERE started_at >= ?",
                (rs, row) -> new Object[]{
                        rs.getLong(1),
                        rs.getTimestamp(2),
                        rs.getString(3),
                        rs.getObject(4) == null ? null : rs.getLong(4)
                },
                rangeStart);

        long totalCalls = 0;
        long totalSuccess = 0;
        long totalDurationSum = 0;
        long totalDurationCnt = 0;

        for (Object[] row : invRows) {
            long serviceId = (Long) row[0];
            Timestamp ts = (Timestamp) row[1];
            String outcome = row[2] == null ? "" : String.valueOf(row[2]);
            Long dur = (Long) row[3];

            totalCalls++;
            boolean ok = "SUCCESS".equals(outcome);
            if (ok) totalSuccess++;
            if (dur != null && dur >= 0) {
                totalDurationSum += dur;
                totalDurationCnt++;
            }

            if (ts != null) {
                LocalDate d = ts.toLocalDateTime().toLocalDate();
                long[] b = dateBuckets.get(d);
                if (b != null) {
                    b[0]++;
                    if (ok) b[1]++;
                    if (dur != null && dur >= 0) {
                        b[2] += dur;
                        b[3]++;
                    }
                }
            }

            long[] ps = perServiceStats.computeIfAbsent(serviceId, k -> new long[3]);
            ps[0]++;
            if (dur != null && dur >= 0) {
                ps[1] += dur;
                ps[2]++;
            }
        }

        List<ServiceTrendPoint> trend = new ArrayList<>();
        for (Map.Entry<LocalDate, long[]> entry : dateBuckets.entrySet()) {
            long[] b = entry.getValue();
            long calls = b[0];
            long avgLat = b[3] == 0 ? 0 : Math.round((double) b[2] / b[3]);
            Double rate = calls == 0 ? null : round1(b[1] * 100.0 / calls);
            trend.add(new ServiceTrendPoint(entry.getKey().format(DATE_LABEL_FMT), calls, avgLat, rate));
        }

        Double overallSuccessRate = totalCalls == 0 ? null : round1(totalSuccess * 100.0 / totalCalls);
        long overallAvgLatency = totalDurationCnt == 0 ? 0 : Math.round((double) totalDurationSum / totalDurationCnt);

        List<RecentServiceItem> serviceRows = jdbc.query(
                "SELECT s.id, s.name, s.state, s.published_version, v.method, v.path "
                        + "FROM object_services s "
                        + "LEFT JOIN object_service_versions v ON v.service_id = s.id AND v.version = s.published_version "
                        + "ORDER BY s.updated_at DESC, s.id DESC",
                (rs, row) -> {
                    long id = rs.getLong("id");
                    long[] ps = perServiceStats.getOrDefault(id, new long[3]);
                    long calls = ps[0];
                    long avgMs = ps[2] == 0 ? 0 : Math.round((double) ps[1] / ps[2]);
                    return new RecentServiceItem(
                            id,
                            rs.getString("name"),
                            rs.getString("state"),
                            rs.getObject("published_version", Long.class),
                            rs.getString("method"),
                            rs.getString("path"),
                            calls,
                            avgMs);
                });

        int draftAtt = 0;
        for (RecentServiceItem item : serviceRows) {
            if ("DRAFT".equals(item.state()) && draftAtt < 2) {
                attentionItems.add(new AttentionItem(
                        "services",
                        "info",
                        "数据服务「" + item.name() + "」处于草稿状态",
                        "尚未发布不可变版本，发布后可在服务空间授权调用",
                        "去发布",
                        "services",
                        "manage"));
                draftAtt++;
            }
        }

        List<RecentServiceItem> sortedServices = serviceRows.stream()
                .sorted(Comparator.comparingLong(RecentServiceItem::callsInRange).reversed()
                        .thenComparing(RecentServiceItem::id, Comparator.reverseOrder()))
                .limit(8)
                .toList();

        return new ServicesSummary(
                totalServices,
                publishedServices,
                draftServices,
                offlineServices,
                spaces,
                totalCalls,
                overallSuccessRate,
                overallAvgLatency,
                trend,
                sortedServices);
    }

    private BiSummary loadBi(List<AttentionItem> attentionItems) {
        long datasets = queryCount("SELECT COUNT(*) FROM bi_datasets");
        long dashboards = queryCount("SELECT COUNT(*) FROM bi_dashboards");
        long publishedDashboards = queryCount("SELECT COUNT(*) FROM bi_dashboards WHERE status='PUBLISHED'");
        long screens = queryCount("SELECT COUNT(*) FROM bi_screens");
        long publishedScreens = queryCount("SELECT COUNT(*) FROM bi_screens WHERE status='PUBLISHED'");
        long shares = queryCount("SELECT COUNT(*) FROM bi_shares WHERE enabled=TRUE");

        List<String> draftDashboards = jdbc.queryForList(
                "SELECT name FROM bi_dashboards WHERE status='DRAFT' ORDER BY updated_at DESC LIMIT 2",
                String.class);
        for (String name : draftDashboards) {
            attentionItems.add(new AttentionItem(
                    "bi",
                    "warning",
                    "仪表板「" + name + "」尚未发布",
                    "当前为草稿状态，发布后支持对业务方公开分享",
                    "去查看",
                    "bi",
                    "dashboards"));
        }

        return new BiSummary(datasets, dashboards, publishedDashboards, screens, publishedScreens, shares);
    }

    private AskDataSummary loadAskData(
            LocalDate startDate, LocalDate today, Timestamp rangeStart, List<AttentionItem> attentionItems) {
        long models = queryCount("SELECT COUNT(*) FROM askdata_models WHERE enabled=TRUE");
        long knowledgeItems = queryCount("SELECT COUNT(*) FROM askdata_knowledge_items WHERE enabled=TRUE");
        long pendingKnowledge = queryCount(
                "SELECT COUNT(*) FROM askdata_knowledge_items WHERE enabled=TRUE AND index_status IN ('PENDING','FAILED')");
        Long sessionsVal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM askdata_sessions WHERE created_at >= ?", Long.class, rangeStart);
        long sessionsInRange = sessionsVal == null ? 0L : sessionsVal;

        Map<LocalDate, long[]> buckets = initDateBuckets(startDate, today, 2);
        List<Object[]> msgRows = jdbc.query(
                "SELECT created_at, status FROM askdata_messages WHERE created_at >= ?",
                (rs, row) -> new Object[]{rs.getTimestamp(1), rs.getString(2)},
                rangeStart);

        long total = 0;
        long success = 0;
        long sqlErr = 0;
        long llmErr = 0;
        long blocked = 0;

        for (Object[] row : msgRows) {
            Timestamp ts = (Timestamp) row[0];
            String status = row[1] == null ? "" : String.valueOf(row[1]);
            total++;
            boolean ok = "SUCCESS".equals(status);
            if (ok) success++;
            else if ("SQL_ERROR".equals(status)) sqlErr++;
            else if ("LLM_ERROR".equals(status)) llmErr++;
            else if ("BLOCKED".equals(status)) blocked++;

            if (ts != null) {
                LocalDate d = ts.toLocalDateTime().toLocalDate();
                long[] b = buckets.get(d);
                if (b != null) {
                    b[0]++;
                    if (ok) b[1]++;
                }
            }
        }

        List<AskDataTrendPoint> trend = new ArrayList<>();
        for (Map.Entry<LocalDate, long[]> entry : buckets.entrySet()) {
            trend.add(new AskDataTrendPoint(
                    entry.getKey().format(DATE_LABEL_FMT),
                    entry.getValue()[0],
                    entry.getValue()[1]));
        }

        if (pendingKnowledge > 0) {
            attentionItems.add(new AttentionItem(
                    "askdata",
                    "info",
                    "知识库有 " + pendingKnowledge + " 条知识待索引或索引失败",
                    "完成向量索引可提升智能问数的语义召回准确率",
                    "去配置",
                    "askdata",
                    "knowledge"));
        }

        return new AskDataSummary(
                models,
                knowledgeItems,
                pendingKnowledge,
                sessionsInRange,
                total,
                success,
                sqlErr,
                llmErr,
                blocked,
                trend);
    }

    private SystemSummary loadSystem(boolean canReadAudit) {
        long users = queryCount("SELECT COUNT(*) FROM users WHERE deleted=FALSE");
        long departments = queryCount("SELECT COUNT(*) FROM departments");
        long roles = queryCount("SELECT COUNT(*) FROM roles WHERE enabled=TRUE");
        List<RecentAuditItem> audits = canReadAudit
                ? jdbc.query(
                        "SELECT ae.id, ae.occurred_at, u.username, ae.action, ae.object_type, ae.object_id, ae.result "
                                + "FROM audit_events ae "
                                + "LEFT JOIN users u ON u.id = ae.actor_id "
                                + "ORDER BY ae.id DESC LIMIT 8",
                        (rs, row) -> {
                            String action = rs.getString("action");
                            String objectType = rs.getString("object_type");
                            String result = rs.getString("result");
                            return new RecentAuditItem(
                                    rs.getLong("id"),
                                    formatTimestamp(rs.getTimestamp("occurred_at")),
                                    rs.getString("username") == null ? "系统" : rs.getString("username"),
                                    action,
                                    AuditCatalog.actionLabel(action),
                                    objectType,
                                    AuditCatalog.objectTypeLabel(objectType),
                                    rs.getString("object_id"),
                                    result,
                                    AuditCatalog.resultLabel(result));
                        })
                : List.of();
        return new SystemSummary(users, departments, roles, canReadAudit, audits);
    }

    private long queryCount(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }

    private Map<LocalDate, long[]> initDateBuckets(LocalDate startDate, LocalDate today, int width) {
        Map<LocalDate, long[]> map = new LinkedHashMap<>();
        for (LocalDate d = startDate; !d.isAfter(today); d = d.plusDays(1)) {
            map.put(d, new long[width]);
        }
        return map;
    }

    private String formatTimestamp(Timestamp ts) {
        if (ts == null) return null;
        LocalDateTime ldt = ts.toLocalDateTime();
        return ldt.format(DATETIME_FMT);
    }

    private double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
