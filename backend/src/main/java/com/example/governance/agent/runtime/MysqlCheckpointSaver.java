package com.example.governance.agent.runtime;

import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.alibaba.cloud.ai.graph.serializer.plain_text.jackson.SpringAIJacksonStateSerializer;
import com.example.governance.agent.session.AgentRunStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * User-isolated {@link BaseCheckpointSaver} storing Spring AI Alibaba graph checkpoints
 * and execution metadata as JSON inside {@code agent_runs.checkpoint_json}.
 *
 * <p>Every operation requires a {@code threadId} formatted as {@code user:<userId>:run:<runId>}
 * and delegates persistence to {@link AgentRunStore#loadCheckpoint(long, long)} and
 * {@link AgentRunStore#saveCheckpoint(long, long, String)}, enforcing strict SQL-level ownership checks.
 */
public class MysqlCheckpointSaver implements BaseCheckpointSaver {

    public static final int MAX_CHECKPOINTS = 5;
    public static final int MAX_CHECKPOINT_BYTES = 4 * 1024 * 1024;

    private static final int ENVELOPE_VERSION = 1;
    private static final Pattern THREAD_ID_PATTERN = Pattern.compile("^user:(\\d+):run:(\\d+)$");
    private static final int LOCK_STRIPES = 64;

    private final AgentRunStore runStore;
    private final ObjectMapper objectMapper;
    private final SpringAIJacksonStateSerializer stateSerializer;
    private final Object[] locks;

    public MysqlCheckpointSaver(AgentRunStore runStore, ObjectMapper objectMapper) {
        this.runStore = Objects.requireNonNull(runStore, "runStore");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        // Use a dedicated serializer instance so Spring AI message modules never mutate the shared ObjectMapper bean.
        this.stateSerializer = new SpringAIJacksonStateSerializer(OverAllState::new);
        this.locks = new Object[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            this.locks[i] = new Object();
        }
    }

    public static String threadIdFor(long runId, long userId) {
        return "user:" + userId + ":run:" + runId;
    }

    record RunOwner(long userId, long runId, String threadId) {}

    private RunOwner parseOwner(RunnableConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("RunnableConfig 不能为空");
        }
        String threadId = config.threadId()
                .orElseThrow(() -> new IllegalArgumentException("RunnableConfig 缺少 threadId"));
        return parseThreadId(threadId);
    }

    static RunOwner parseThreadId(String threadId) {
        if (threadId == null || threadId.isBlank()) {
            throw new IllegalArgumentException("threadId 不能为空");
        }
        Matcher matcher = THREAD_ID_PATTERN.matcher(threadId.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("非法的 checkpoint threadId 格式: " + threadId);
        }
        long userId = Long.parseLong(matcher.group(1));
        long runId = Long.parseLong(matcher.group(2));
        return new RunOwner(userId, runId, threadId.trim());
    }

    @Override
    public Collection<Checkpoint> list(RunnableConfig config) {
        RunOwner owner = parseOwner(config);
        synchronized (lockFor(owner.threadId())) {
            EnvelopeData data = loadEnvelope(owner.runId(), owner.userId(), owner.threadId());
            return List.copyOf(data.checkpoints());
        }
    }

    @Override
    public Optional<Checkpoint> get(RunnableConfig config) {
        RunOwner owner = parseOwner(config);
        synchronized (lockFor(owner.threadId())) {
            EnvelopeData data = loadEnvelope(owner.runId(), owner.userId(), owner.threadId());
            Optional<String> cpId = config.checkPointId();
            if (cpId.isPresent()) {
                String target = cpId.get();
                return data.checkpoints().stream()
                        .filter(cp -> target.equals(cp.getId()))
                        .findFirst();
            }
            return getLast(data.checkpoints(), config);
        }
    }

    @Override
    public RunnableConfig put(RunnableConfig config, Checkpoint checkpoint) throws Exception {
        Objects.requireNonNull(checkpoint, "checkpoint");
        RunOwner owner = parseOwner(config);
        synchronized (lockFor(owner.threadId())) {
            EnvelopeData data = loadEnvelope(owner.runId(), owner.userId(), owner.threadId());
            LinkedList<Checkpoint> checkpoints = data.checkpoints();
            Optional<String> existingId = config.checkPointId();
            if (existingId.isPresent()) {
                String targetId = existingId.get();
                int foundIndex = -1;
                for (int i = 0; i < checkpoints.size(); i++) {
                    if (targetId.equals(checkpoints.get(i).getId())) {
                        foundIndex = i;
                        break;
                    }
                }
                if (foundIndex < 0) {
                    throw new NoSuchElementException("Checkpoint with id " + targetId + " not found!");
                }
                checkpoints.set(foundIndex, checkpoint);
            } else {
                checkpoints.push(checkpoint);
            }
            while (checkpoints.size() > MAX_CHECKPOINTS) {
                checkpoints.removeLast();
            }
            saveEnvelope(owner.runId(), owner.userId(), owner.threadId(), checkpoints, data.meta());
            return config.withCheckPointId(checkpoint.getId());
        }
    }

    @Override
    public Tag release(RunnableConfig config) throws Exception {
        RunOwner owner = parseOwner(config);
        synchronized (lockFor(owner.threadId())) {
            EnvelopeData data = loadEnvelope(owner.runId(), owner.userId(), owner.threadId());
            saveEnvelope(owner.runId(), owner.userId(), owner.threadId(), new LinkedList<>(), data.meta());
            return new Tag(owner.threadId(), List.copyOf(data.checkpoints()));
        }
    }

    /** Saves execution metadata alongside persisted graph checkpoints without overwriting them. */
    public void saveMeta(long runId, long userId, JsonNode meta) {
        String threadId = threadIdFor(runId, userId);
        synchronized (lockFor(threadId)) {
            EnvelopeData data = loadEnvelope(runId, userId, threadId);
            saveEnvelope(runId, userId, threadId, data.checkpoints(), meta);
        }
    }

    /** Loads execution metadata stored inside {@code agent_runs.checkpoint_json}. */
    public Optional<JsonNode> loadMeta(long runId, long userId) {
        String threadId = threadIdFor(runId, userId);
        synchronized (lockFor(threadId)) {
            EnvelopeData data = loadEnvelope(runId, userId, threadId);
            return Optional.ofNullable(data.meta());
        }
    }

    private EnvelopeData loadEnvelope(long runId, long userId, String threadId) {
        Optional<String> rawOpt = runStore.loadCheckpoint(runId, userId);
        if (rawOpt.isEmpty() || rawOpt.get().isBlank()) {
            return new EnvelopeData(new LinkedList<>(), null);
        }
        try {
            JsonNode root = objectMapper.readTree(rawOpt.get());
            if (root == null || !root.isObject()) {
                return new EnvelopeData(new LinkedList<>(), null);
            }
            LinkedList<Checkpoint> checkpoints = new LinkedList<>();
            JsonNode cpArray = root.get("checkpoints");
            if (cpArray != null && cpArray.isArray()) {
                for (JsonNode item : cpArray) {
                    String id = textOrNull(item, "id");
                    String nodeId = textOrNull(item, "nodeId");
                    String nextNodeId = textOrNull(item, "nextNodeId");
                    String stateBase64 = textOrNull(item, "stateBase64");
                    Map<String, Object> state = decodeState(stateBase64);
                    checkpoints.add(Checkpoint.builder()
                            .id(id)
                            .nodeId(nodeId)
                            .nextNodeId(nextNodeId)
                            .state(state)
                            .build());
                }
            }
            JsonNode meta = root.hasNonNull("meta") ? root.get("meta") : null;
            return new EnvelopeData(checkpoints, meta);
        } catch (IOException | ClassNotFoundException | IllegalArgumentException ex) {
            throw new IllegalStateException("反序列化运行检查点失败（runId=" + runId + "）", ex);
        }
    }

    private void saveEnvelope(
            long runId,
            long userId,
            String threadId,
            LinkedList<Checkpoint> checkpoints,
            JsonNode meta) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("version", ENVELOPE_VERSION);
            root.put("threadId", threadId);
            if (meta != null && !meta.isNull()) {
                root.set("meta", meta);
            }
            ArrayNode cpArray = root.putArray("checkpoints");
            for (Checkpoint cp : checkpoints) {
                ObjectNode item = cpArray.addObject();
                if (cp.getId() != null) {
                    item.put("id", cp.getId());
                }
                if (cp.getNodeId() != null) {
                    item.put("nodeId", cp.getNodeId());
                }
                if (cp.getNextNodeId() != null) {
                    item.put("nextNodeId", cp.getNextNodeId());
                }
                item.put("stateBase64", encodeState(cp.getState()));
            }
            String json = objectMapper.writeValueAsString(root);
            int byteSize = json.getBytes(StandardCharsets.UTF_8).length;
            if (byteSize > MAX_CHECKPOINT_BYTES) {
                throw new IllegalStateException(
                        "运行检查点超出大小上限（" + byteSize + " > " + MAX_CHECKPOINT_BYTES + " 字节）");
            }
            boolean saved = runStore.saveCheckpoint(runId, userId, json);
            if (!saved) {
                throw new IllegalStateException("保存运行检查点失败（runId=" + runId + "）");
            }
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化运行检查点 JSON 失败（runId=" + runId + "）", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("编码运行检查点状态失败（runId=" + runId + "）", ex);
        }
    }

    private String encodeState(Map<String, Object> state) throws IOException {
        Map<String, Object> safeState = state == null ? Map.of() : state;
        byte[] bytes = stateSerializer.dataToBytes(safeState);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private Map<String, Object> decodeState(String stateBase64) throws IOException, ClassNotFoundException {
        if (stateBase64 == null || stateBase64.isBlank()) {
            return Map.of();
        }
        byte[] bytes = Base64.getDecoder().decode(stateBase64);
        Map<String, Object> decoded = stateSerializer.dataFromBytes(bytes);
        return decoded == null ? Map.of() : decoded;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return (child == null || child.isNull()) ? null : child.asText();
    }

    private Object lockFor(String threadId) {
        return locks[Math.floorMod(threadId.hashCode(), LOCK_STRIPES)];
    }

    private record EnvelopeData(LinkedList<Checkpoint> checkpoints, JsonNode meta) {}
}
