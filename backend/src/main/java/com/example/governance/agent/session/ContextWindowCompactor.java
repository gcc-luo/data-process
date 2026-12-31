package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentMessage;

import java.util.List;

/** Conservative token estimator and context-window compaction planner for mixed Chinese/English text. */
public class ContextWindowCompactor {

    public static final int DEFAULT_KEEP_RECENT = 6;
    public static final double COMPACTION_THRESHOLD_RATIO = 0.7;
    public static final double CHARS_PER_TOKEN = 2.2;
    private static final int MESSAGE_OVERHEAD_TOKENS = 4;

    public record CompactionPlan(
            boolean needed,
            int estimatedTokens,
            String textToSummarize,
            List<AgentMessage> keptMessages
    ) {}

    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    public int estimateMessageTokens(AgentMessage message) {
        if (message == null) {
            return 0;
        }
        return MESSAGE_OVERHEAD_TOKENS
                + estimateTokens(message.content())
                + estimateTokens(message.toolCallsJson());
    }

    public int estimateTotalTokens(String existingSummary, List<AgentMessage> messages) {
        int total = estimateTokens(existingSummary);
        if (messages != null) {
            for (AgentMessage message : messages) {
                total += estimateMessageTokens(message);
            }
        }
        return total;
    }

    public boolean needsCompaction(String existingSummary, List<AgentMessage> messages, int maxTokens) {
        if (maxTokens <= 0) {
            return false;
        }
        return estimateTotalTokens(existingSummary, messages) > maxTokens * COMPACTION_THRESHOLD_RATIO;
    }

    public CompactionPlan planCompaction(List<AgentMessage> messages, int maxTokens) {
        return planCompaction(null, messages, maxTokens);
    }

    public CompactionPlan planCompaction(String existingSummary, List<AgentMessage> messages, int maxTokens) {
        List<AgentMessage> safeMessages = messages == null ? List.of() : List.copyOf(messages);
        int estimated = estimateTotalTokens(existingSummary, safeMessages);
        boolean needed = maxTokens > 0 && estimated > maxTokens * COMPACTION_THRESHOLD_RATIO;
        if (!needed || safeMessages.size() <= DEFAULT_KEEP_RECENT) {
            return new CompactionPlan(needed, estimated, "", safeMessages);
        }

        int splitIndex = safeMessages.size() - DEFAULT_KEEP_RECENT;
        List<AgentMessage> older = safeMessages.subList(0, splitIndex);
        List<AgentMessage> kept = List.copyOf(safeMessages.subList(splitIndex, safeMessages.size()));

        StringBuilder sb = new StringBuilder();
        if (existingSummary != null && !existingSummary.isBlank()) {
            sb.append("已有摘要：\n").append(existingSummary.trim()).append("\n\n");
        }
        for (AgentMessage msg : older) {
            sb.append('[').append(msg.role()).append("] ");
            if (msg.content() != null && !msg.content().isBlank()) {
                sb.append(msg.content().trim());
            } else if (msg.toolCallsJson() != null && !msg.toolCallsJson().isBlank()) {
                sb.append(msg.toolCallsJson().trim());
            }
            sb.append('\n');
        }
        return new CompactionPlan(true, estimated, sb.toString().trim(), kept);
    }
}
