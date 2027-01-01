package com.example.governance.askdata.chat;

import com.example.governance.askdata.chat.AskDataSessionStore.MessageSaveDraft;
import com.example.governance.askdata.chat.AskDataSessionStore.MessageView;
import com.example.governance.askdata.chat.AskDataSessionStore.ResultPreview;
import com.example.governance.askdata.chat.AskDataSessionStore.SessionView;
import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataQueryExecutor.QueryExecutionResult;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.askdata.engine.AskDataSchemaResolver.ResolvedSchema;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.engine.ChartRecommender;
import com.example.governance.askdata.engine.ChartRecommender.ChartSpec;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels;
import com.example.governance.askdata.model.AskDataModelModels.ChatMessage;
import com.example.governance.askdata.model.AskDataModelModels.ChatResult;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.AskDataRagPipeline.RetrievalResult;
import com.example.governance.askdata.rag.AskDataRagPipeline.RetrievedChunk;
import com.example.governance.assets.DataSourceDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.EmptyResultDataAccessException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** End-to-end NL2SQL + RAG + read-only execution + auto-retry + streaming summary orchestrator. */
public class AskDataChatOrchestrator {

    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final int HISTORY_TURN_LIMIT = 4;
    private static final int PREVIEW_ROW_LIMIT = 100;
    private static final int SUMMARY_SAMPLE_ROWS = 20;
    private static final Pattern JSON_FENCE_PATTERN = Pattern.compile("(?is)^```(?:json)?\\s*(.*?)\\s*```$");

    @FunctionalInterface
    public interface StreamEventSink {
        void emit(String event, Object data);
    }

    public record ChatRequest(
            Long sessionId,
            String question,
            String targetType,
            Long targetId,
            List<String> tables,
            Long modelId) {}

    private record ParsedSqlReply(String sql, List<String> followup) {}

    private final AskDataSessionStore sessionStore;
    private final AskDataModelStore modelStore;
    private final AskDataModelClient modelClient;
    private final AskDataRagPipeline ragPipeline;
    private final AskDataSchemaResolver schemaResolver;
    private final AskDataQueryExecutor queryExecutor;
    private final ObjectMapper mapper;

    public AskDataChatOrchestrator(
            AskDataSessionStore sessionStore,
            AskDataModelStore modelStore,
            AskDataModelClient modelClient,
            AskDataRagPipeline ragPipeline,
            AskDataSchemaResolver schemaResolver,
            AskDataQueryExecutor queryExecutor,
            ObjectMapper mapper) {
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.modelStore = Objects.requireNonNull(modelStore, "modelStore");
        this.modelClient = Objects.requireNonNull(modelClient, "modelClient");
        this.ragPipeline = Objects.requireNonNull(ragPipeline, "ragPipeline");
        this.schemaResolver = Objects.requireNonNull(schemaResolver, "schemaResolver");
        this.queryExecutor = Objects.requireNonNull(queryExecutor, "queryExecutor");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public MessageView run(ChatRequest req, long userId, String username, StreamEventSink sink) {
        long totalStartMs = System.currentTimeMillis();
        if (req == null || req.question() == null || req.question().isBlank()) {
            throw new IllegalArgumentException("提问内容不能为空");
        }
        String question = req.question().trim();
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw new IllegalArgumentException("提问内容不能超过 " + MAX_QUESTION_LENGTH + " 个字符");
        }

        SessionView session = resolveOrCreateSession(req, question, userId, sink);
        String targetType = nonBlankOr(req.targetType(), session.targetType());
        long targetId = req.targetId() != null ? req.targetId() : session.targetId();
        List<String> tables = req.tables() != null ? req.tables() : session.tables();
        Long modelId = req.modelId() != null ? req.modelId() : session.modelId();

        RuntimeModel chatModel = resolveChatModel(modelId);
        List<DataSourceDefinition> sourceDefs = safeResolveSourceDefs(targetType, targetId);

        // 1. Rewriting & multi-turn context
        emitStage(sink, "rewriting", "理解并改写问题");
        List<MessageView> history = sessionStore.recentHistory(session.id(), HISTORY_TURN_LIMIT);
        String rewrittenQuestion = buildRewrittenQuestion(history, question);

        // 2. RAG knowledge retrieval
        emitStage(sink, "retrieving", "检索业务知识");
        RetrievalResult retrieval = ragPipeline.retrieve(rewrittenQuestion, targetType, targetId, null);
        int ragMs = retrieval.latencyMs();
        emitRetrieval(sink, retrieval);

        // 3. Schema resolution & NL2SQL generation
        emitStage(sink, "generating", "生成分析 SQL");
        ResolvedSchema schema = schemaResolver.resolve(targetType, targetId, tables);
        String targetName = nonBlankOr(schema.targetName(), targetType + "#" + targetId);

        int llmMs = 0;
        int promptTokens = 0;
        int completionTokens = 0;

        ParsedSqlReply initialReply;
        try {
            long llmStart = System.currentTimeMillis();
            List<ChatMessage> sqlMessages = buildSqlGenerationMessages(schema, retrieval.keptChunks(), history, question);
            ChatResult genResult = modelClient.chatCompletion(chatModel, sqlMessages);
            llmMs += elapsedSince(llmStart);
            promptTokens += genResult.promptTokens();
            completionTokens += genResult.completionTokens();
            initialReply = parseSqlReply(genResult.content());
        } catch (Exception ex) {
            String errMsg = sanitizeError(ex.getMessage(), sourceDefs, "模型生成 SQL 失败");
            return failAndSave(
                    session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                    question, rewrittenQuestion, retrieval.keptChunks(),
                    null, null, List.of(), ragMs, llmMs, 0, totalStartMs,
                    promptTokens, completionTokens, "LLM_ERROR", errMsg, sink);
        }

        String generatedSql = initialReply.sql();
        List<String> followups = initialReply.followup();
        String retriedSql = null;
        QueryExecutionResult execResult = null;
        String firstFailureMessage = null;
        String validatedInitialSql = null;

        try {
            validatedInitialSql = AskDataSqlValidator.validateReadOnly(generatedSql, schema.dialect());
        } catch (SecurityException ex) {
            emitSql(sink, generatedSql, false, true);
            return failAndSave(
                    session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                    question, rewrittenQuestion, retrieval.keptChunks(),
                    generatedSql, null, followups, ragMs, llmMs, 0, totalStartMs,
                    promptTokens, completionTokens, "BLOCKED", ex.getMessage(), sink);
        } catch (IllegalArgumentException ex) {
            firstFailureMessage = sanitizeError(ex.getMessage(), sourceDefs, "SQL 语法无效");
        }

        // 4. Read-only execution (+ single retry on SQL error)
        if (validatedInitialSql != null) {
            emitSql(sink, validatedInitialSql, false, false);
            emitStage(sink, "executing", "执行只读查询");
            try {
                execResult = queryExecutor.execute(targetType, targetId, validatedInitialSql, AskDataSqlValidator.DEFAULT_MAX_ROWS);
            } catch (SecurityException ex) {
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        validatedInitialSql, null, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "BLOCKED", ex.getMessage(), sink);
            } catch (Exception ex) {
                firstFailureMessage = sanitizeError(ex.getMessage(), sourceDefs, "SQL 执行失败");
            }
        }

        if (execResult == null) {
            emitStage(sink, "retrying", "自动纠错并重试 SQL");
            ParsedSqlReply retryReply;
            try {
                long retryLlmStart = System.currentTimeMillis();
                List<ChatMessage> retryMessages = buildRetryMessages(
                        schema, retrieval.keptChunks(), question, generatedSql, firstFailureMessage);
                ChatResult retryRes = modelClient.chatCompletion(chatModel, retryMessages);
                llmMs += elapsedSince(retryLlmStart);
                promptTokens += retryRes.promptTokens();
                completionTokens += retryRes.completionTokens();
                retryReply = parseSqlReply(retryRes.content());
            } catch (Exception ex) {
                String errMsg = sanitizeError(ex.getMessage(), sourceDefs, "SQL 自动纠错请求失败");
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        generatedSql, null, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "LLM_ERROR", errMsg, sink);
            }

            retriedSql = retryReply.sql();
            if (!retryReply.followup().isEmpty()) {
                followups = retryReply.followup();
            }

            String validatedRetrySql;
            try {
                validatedRetrySql = AskDataSqlValidator.validateReadOnly(retriedSql, schema.dialect());
            } catch (SecurityException ex) {
                emitSql(sink, retriedSql, true, true);
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        generatedSql, retriedSql, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "BLOCKED", ex.getMessage(), sink);
            } catch (IllegalArgumentException ex) {
                String errMsg = sanitizeError(ex.getMessage(), sourceDefs, "重试 SQL 语法校验未通过");
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        generatedSql, retriedSql, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "SQL_ERROR", errMsg, sink);
            }

            emitSql(sink, validatedRetrySql, true, false);
            try {
                execResult = queryExecutor.execute(targetType, targetId, validatedRetrySql, AskDataSqlValidator.DEFAULT_MAX_ROWS);
                retriedSql = validatedRetrySql;
            } catch (SecurityException ex) {
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        generatedSql, validatedRetrySql, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "BLOCKED", ex.getMessage(), sink);
            } catch (Exception ex) {
                String errMsg = sanitizeError(ex.getMessage(), sourceDefs, "重试 SQL 执行失败");
                return failAndSave(
                        session.id(), userId, username, targetType, targetId, targetName, chatModel.modelName(),
                        question, rewrittenQuestion, retrieval.keptChunks(),
                        generatedSql, validatedRetrySql, followups, ragMs, llmMs, 0, totalStartMs,
                        promptTokens, completionTokens, "SQL_ERROR", errMsg, sink);
            }
        } else {
            generatedSql = validatedInitialSql;
        }

        // 5. Chart recommendation & preview payload
        int sqlMs = execResult.executionMs();
        List<Map<String, Object>> previewRows = execResult.rows().size() <= PREVIEW_ROW_LIMIT
                ? execResult.rows()
                : execResult.rows().subList(0, PREVIEW_ROW_LIMIT);
        ChartSpec chartSpec = ChartRecommender.recommend(execResult.columns(), previewRows);
        ResultPreview resultPreview = new ResultPreview(execResult.columns(), previewRows);

        Map<String, Object> resultPayload = new LinkedHashMap<>();
        resultPayload.put("columns", execResult.columns());
        resultPayload.put("rows", previewRows);
        resultPayload.put("rowCount", execResult.rowCount());
        resultPayload.put("sqlMs", sqlMs);
        resultPayload.put("chartSpec", chartSpec);
        emit(sink, "result", resultPayload);

        // 6. Streaming natural-language summary (with non-SSE JSON fallback)
        emitStage(sink, "summarizing", "生成数据结论");
        String effectiveSql = (retriedSql != null && !retriedSql.isBlank()) ? retriedSql : generatedSql;
        long sumStart = System.currentTimeMillis();
        String answerSummary;
        try {
            List<ChatMessage> summaryMessages = buildSummaryMessages(question, effectiveSql, execResult);
            ChatResult streamRes = modelClient.chatStream(
                    chatModel,
                    summaryMessages,
                    delta -> emit(sink, "delta", Map.of("text", delta)));
            if (streamRes.content() == null || streamRes.content().isBlank()) {
                ChatResult fallbackRes = modelClient.chatCompletion(chatModel, summaryMessages);
                answerSummary = fallbackRes.content() == null ? "" : fallbackRes.content().trim();
                promptTokens += fallbackRes.promptTokens();
                completionTokens += fallbackRes.completionTokens();
                if (!answerSummary.isEmpty()) {
                    emit(sink, "delta", Map.of("text", answerSummary));
                }
            } else {
                answerSummary = streamRes.content().trim();
                promptTokens += streamRes.promptTokens();
                completionTokens += streamRes.completionTokens();
            }
        } catch (Exception ex) {
            answerSummary = "查询执行成功，共返回 " + execResult.rowCount() + " 条记录。";
            emit(sink, "delta", Map.of("text", answerSummary));
        }
        llmMs += elapsedSince(sumStart);

        if (answerSummary.isBlank()) {
            answerSummary = "查询执行成功，共返回 " + execResult.rowCount() + " 条记录。";
        }

        // 7. Persist message & emit done
        int totalMs = elapsedSince(totalStartMs);
        MessageView saved = sessionStore.saveMessage(new MessageSaveDraft(
                session.id(),
                userId,
                username,
                targetType,
                targetId,
                targetName,
                chatModel.modelName(),
                question,
                rewrittenQuestion,
                retrieval.keptChunks(),
                generatedSql,
                retriedSql,
                chartSpec,
                resultPreview,
                answerSummary,
                followups,
                execResult.rowCount(),
                ragMs,
                llmMs,
                sqlMs,
                totalMs,
                promptTokens,
                completionTokens,
                "SUCCESS",
                null));
        emit(sink, "done", saved);
        return saved;
    }

    private SessionView resolveOrCreateSession(
            ChatRequest req,
            String question,
            long userId,
            StreamEventSink sink) {
        if (req.sessionId() != null) {
            return sessionStore.findOwned(req.sessionId(), userId)
                    .orElseThrow(() -> new EmptyResultDataAccessException(1));
        }
        if (req.targetType() == null || req.targetType().isBlank() || req.targetId() == null) {
            throw new IllegalArgumentException("新会话必须指定查询目标");
        }
        SessionView created = sessionStore.create(
                userId,
                AskDataModelModels.truncate(question, 40),
                req.targetType(),
                req.targetId(),
                req.tables(),
                req.modelId());
        emit(sink, "session", created);
        return created;
    }

    private RuntimeModel resolveChatModel(Long modelId) {
        RuntimeModel model;
        if (modelId != null && modelId > 0) {
            model = modelStore.resolveRuntime(modelId);
        } else {
            model = modelStore.findDefaultChatCapable()
                    .orElseThrow(() -> new IllegalStateException(
                            "未配置启用的对话(CHAT)或多模态(VISION)模型，请先在模型管理中配置"));
        }
        if (!AskDataModelStore.isChatCapable(model.modelType())) {
            throw new IllegalArgumentException("所选模型不是对话(CHAT)或多模态(VISION)模型，无法用于智能问数");
        }
        return model;
    }

    private List<ChatMessage> buildSqlGenerationMessages(
            ResolvedSchema schema,
            List<RetrievedChunk> chunks,
            List<MessageView> history,
            String question) {
        StringBuilder sys = new StringBuilder();
        sys.append("你是企业级智能问数 SQL 分析专家。请根据给定数据库方言、表结构与业务知识，将用户问题转换为单条只读 SQL 查询。\n");
        sys.append("数据库方言: ").append(schema.dialect().name()).append("\n");
        sys.append("严格约束:\n");
        sys.append("1. 仅允许生成单条 SELECT 或 WITH 只读查询，禁止任何 INSERT/UPDATE/DELETE/DDL/多语句。\n");
        sys.append("2. 仅使用给定 Schema 中存在的表和字段；若目标为 BI 数据集，请查询 `dataset_view`。\n");
        sys.append("3. 必须严格输出 JSON 对象，格式为 {\"sql\":\"...\",\"followup\":[\"追问1\",\"追问2\"]}，不要输出额外解释。\n\n");
        sys.append("表结构:\n").append(schema.schemaPrompt()).append("\n");
        if (chunks != null && !chunks.isEmpty()) {
            sys.append("\n参考业务知识与 SQL 样例:\n");
            for (RetrievedChunk chunk : chunks) {
                sys.append("- [").append(chunk.itemType()).append("] ").append(chunk.title()).append(": ")
                        .append(chunk.chunkText()).append("\n");
            }
        }

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage("system", sys.toString()));
        for (MessageView turn : history) {
            if (!"SUCCESS".equals(turn.status())) {
                continue;
            }
            String sql = turn.effectiveSql();
            if (sql == null || sql.isBlank()) {
                continue;
            }
            messages.add(new ChatMessage("user", turn.question()));
            messages.add(new ChatMessage("assistant", "{\"sql\":" + toJsonString(sql) + ",\"followup\":[]}"));
        }
        messages.add(new ChatMessage("user", question));
        return messages;
    }

    private List<ChatMessage> buildRetryMessages(
            ResolvedSchema schema,
            List<RetrievedChunk> chunks,
            String question,
            String failedSql,
            String errorMessage) {
        StringBuilder sys = new StringBuilder();
        sys.append("你是 SQL 纠错助手。上一条 SQL 执行报错，请根据表结构与错误信息修正为单条合法只读 SELECT/WITH SQL。\n");
        sys.append("数据库方言: ").append(schema.dialect().name()).append("\n");
        sys.append("必须严格输出 JSON 对象: {\"sql\":\"...\",\"followup\":[...]}\n\n");
        sys.append("表结构:\n").append(schema.schemaPrompt()).append("\n");
        if (chunks != null && !chunks.isEmpty()) {
            sys.append("\n参考业务知识:\n");
            for (RetrievedChunk chunk : chunks) {
                sys.append("- ").append(chunk.title()).append(": ").append(chunk.chunkText()).append("\n");
            }
        }
        String userPrompt = "用户问题: " + question
                + "\n失败 SQL: " + (failedSql == null ? "" : failedSql)
                + "\n错误信息: " + (errorMessage == null ? "" : errorMessage)
                + "\n请返回修正后的 JSON。";
        return List.of(
                new ChatMessage("system", sys.toString()),
                new ChatMessage("user", userPrompt));
    }

    private List<ChatMessage> buildSummaryMessages(
            String question,
            String effectiveSql,
            QueryExecutionResult execResult) {
        List<Map<String, Object>> sampleRows = execResult.rows().size() <= SUMMARY_SAMPLE_ROWS
                ? execResult.rows()
                : execResult.rows().subList(0, SUMMARY_SAMPLE_ROWS);
        String sampleJson;
        try {
            sampleJson = AskDataModelModels.truncate(mapper.writeValueAsString(sampleRows), 6000);
        } catch (JsonProcessingException ex) {
            sampleJson = "[]";
        }
        String sys = "你是企业数据分析助手。请根据查询问题、SQL 及返回结果，用简洁准确的中文总结核心数据结论与关键发现。不要编造未在结果中出现的数字。";
        String user = "用户问题: " + question
                + "\n执行 SQL: " + (effectiveSql == null ? "" : effectiveSql)
                + "\n返回总行数: " + execResult.rowCount()
                + "\n样例数据(最多20行): " + sampleJson;
        return List.of(
                new ChatMessage("system", sys),
                new ChatMessage("user", user));
    }

    private ParsedSqlReply parseSqlReply(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new IllegalStateException("模型未返回 SQL 内容");
        }
        String cleaned = stripJsonFence(rawContent.trim());
        JsonNode node = tryParseJsonObject(cleaned);
        if (node != null && node.isObject()) {
            String sql = node.path("sql").asText("");
            List<String> followup = new ArrayList<>();
            JsonNode fq = node.path("followup");
            if (fq.isArray()) {
                for (JsonNode item : fq) {
                    String text = item.asText("").trim();
                    if (!text.isEmpty() && followup.size() < 5) {
                        followup.add(AskDataModelModels.truncate(text, 120));
                    }
                }
            }
            if (!sql.isBlank()) {
                return new ParsedSqlReply(sql.trim(), List.copyOf(followup));
            }
        }
        // Fallback: model returned raw SQL instead of JSON
        return new ParsedSqlReply(cleaned, List.of());
    }

    private JsonNode tryParseJsonObject(String text) {
        try {
            return mapper.readTree(text);
        } catch (JsonProcessingException ignored) {
            int start = text.indexOf('{');
            int end = text.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try {
                    return mapper.readTree(text.substring(start, end + 1));
                } catch (JsonProcessingException ignoredAgain) {
                    return null;
                }
            }
            return null;
        }
    }

    private static String stripJsonFence(String text) {
        Matcher matcher = JSON_FENCE_PATTERN.matcher(text);
        if (matcher.matches()) {
            return matcher.group(1).trim();
        }
        return text;
    }

    private MessageView failAndSave(
            long sessionId,
            long userId,
            String username,
            String targetType,
            long targetId,
            String targetName,
            String modelName,
            String question,
            String rewrittenQuestion,
            List<RetrievedChunk> keptChunks,
            String generatedSql,
            String retriedSql,
            List<String> followups,
            int ragMs,
            int llmMs,
            int sqlMs,
            long totalStartMs,
            int promptTokens,
            int completionTokens,
            String status,
            String errorMessage,
            StreamEventSink sink) {
        emit(sink, "error", Map.of("code", status, "message", nonBlankOr(errorMessage, "处理失败")));
        MessageView saved = sessionStore.saveMessage(new MessageSaveDraft(
                sessionId,
                userId,
                username,
                targetType,
                targetId,
                targetName,
                modelName,
                question,
                rewrittenQuestion,
                keptChunks,
                generatedSql,
                retriedSql,
                null,
                null,
                null,
                followups,
                0,
                ragMs,
                llmMs,
                sqlMs,
                elapsedSince(totalStartMs),
                promptTokens,
                completionTokens,
                status,
                errorMessage));
        emit(sink, "done", saved);
        return saved;
    }

    private List<DataSourceDefinition> safeResolveSourceDefs(String targetType, long targetId) {
        try {
            return schemaResolver.resolveSourceDefinitions(targetType, targetId);
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private String sanitizeError(String message, List<DataSourceDefinition> defs, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        return AskDataQueryExecutor.sanitizeErrorMessage(message, defs);
    }

    private static String buildRewrittenQuestion(List<MessageView> history, String question) {
        if (history == null || history.isEmpty()) {
            return question;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            MessageView turn = history.get(i);
            if ("SUCCESS".equals(turn.status()) && turn.question() != null && !turn.question().isBlank()) {
                return AskDataModelModels.truncate(turn.question().trim(), 120) + " -> " + question;
            }
        }
        return question;
    }

    private String toJsonString(String value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "\"\"";
        }
    }

    private static void emitStage(StreamEventSink sink, String stage, String label) {
        emit(sink, "stage", Map.of("stage", stage, "label", label));
    }

    private static void emitRetrieval(StreamEventSink sink, RetrievalResult retrieval) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chunks", retrieval.keptChunks());
        payload.put("candidates", retrieval.allCandidates());
        payload.put("vectorDegraded", retrieval.vectorDegraded());
        payload.put("rerankDegraded", retrieval.rerankDegraded());
        payload.put("degradeReason", retrieval.degradeReason() == null ? "" : retrieval.degradeReason());
        payload.put("latencyMs", retrieval.latencyMs());
        emit(sink, "retrieval", payload);
    }

    private static void emitSql(StreamEventSink sink, String sql, boolean retried, boolean blocked) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sql", sql == null ? "" : sql);
        payload.put("retried", retried);
        payload.put("blocked", blocked);
        emit(sink, "sql", payload);
    }

    private static void emit(StreamEventSink sink, String event, Object data) {
        if (sink != null) {
            sink.emit(event, data);
        }
    }

    private static String nonBlankOr(String candidate, String fallback) {
        return (candidate != null && !candidate.isBlank()) ? candidate.trim() : fallback;
    }

    private static int elapsedSince(long startMs) {
        return (int) Math.max(0L, System.currentTimeMillis() - startMs);
    }
}
