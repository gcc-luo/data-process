package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentMessage;

import java.util.List;
import java.util.Objects;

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
        List<AgentMessage> safeMessages = messages == null
                ? List.of()
                : messages.stream().filter(Objects::nonNull).toList();
        int estimated = estimateTotalTokens(existingSummary, safeMessages);
        boolean needed = maxTokens > 0 && estimated > maxTokens * COMPACTION_THRESHOLD_RATIO;
        if (!needed) {
            return new CompactionPlan(false, estimated, "", safeMessages);
        }

        List<AgentMessage> toSummarize;
        List<AgentMessage> kept;
        if (safeMessages.size() > DEFAULT_KEEP_RECENT) {
            int splitIndex = safeMessages.size() - DEFAULT_KEEP_RECENT;
            toSummarize = safeMessages.subList(0, splitIndex);
            kept = List.copyOf(safeMessages.subList(splitIndex, safeMessages.size()));
        } else if (safeMessages.size() > 1) {
            int splitIndex = safeMessages.size() - 1;
            toSummarize = safeMessages.subList(0, splitIndex);
            kept = List.copyOf(safeMessages.subList(splitIndex, safeMessages.size()));
        } else {
            toSummarize = safeMessages;
            kept = safeMessages;
        }

        StringBuilder sb = new StringBuilder();
        if (existingSummary != null && !existingSummary.isBlank()) {
            sb.append("已有摘要：\n").append(existingSummary.trim()).append("\n\n");
        }
        for (AgentMessage msg : toSummarize) {
            appendMessageForSummary(sb, msg);
        }
        return new CompactionPlan(true, estimated, sb.toString().trim(), kept);
    }

    private static void appendMessageForSummary(StringBuilder sb, AgentMessage msg) {
        boolean hasContent = msg.content() != null && !msg.content().isBlank();
        boolean hasToolCalls = msg.toolCallsJson() != null && !msg.toolCallsJson().isBlank();
        if (!hasContent && !hasToolCalls) {
            return;
        }
        sb.append('[').append(msg.role()).append(']');
        if (hasContent) {
            sb.append(' ').append(msg.content().trim());
        }
        if (hasToolCalls) {
            sb.append(" [tool_calls] ").append(msg.toolCallsJson().trim());
        }
        sb.append('\n');
    }
}
