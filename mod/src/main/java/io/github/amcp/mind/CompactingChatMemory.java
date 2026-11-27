package io.github.amcp.mind;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Per-character stateful conversation memory with a 256k-token window and
 * automatic LLM-assisted compression once context size reaches 250k tokens.
 */
public final class CompactingChatMemory implements ChatMemory {

    private static final Logger LOG = LoggerFactory.getLogger("AMCP");

    public static final int DEFAULT_MAX_CONTEXT_TOKENS = 512_000;
    public static final int DEFAULT_COMPRESS_TRIGGER_TOKENS = 384_000;
    public static final int DEFAULT_KEEP_RECENT_MESSAGES = 10;
    static final String INTERNAL_TOOL_BRIDGE = "[internal:tool_round_completed]";
    private static final int MAX_SUMMARY_CHUNK_CHARS = 32_000;

    private final Object lock = new Object();
    private final String id;
    private volatile int maxContextTokens;
    private volatile int compressTriggerTokens;
    private final int keepRecentMessages;
    private final List<ChatMessage> messages = new ArrayList<>();
    private final List<Integer> messageTokens = new ArrayList<>();
    private volatile Function<List<ChatMessage>, String> summarizer;
    private volatile Runnable onCompactionStart;
    private volatile java.util.function.Supplier<io.github.amcp.memory.MemoryStore> storeSupplier;
    private volatile boolean hydrated;
    private int estimatedTotalTokens;
    private int lastReportedPromptTokens;
    private int compactions;

    public CompactingChatMemory(String id, Function<List<ChatMessage>, String> summarizer) {
        this(id, DEFAULT_MAX_CONTEXT_TOKENS, DEFAULT_COMPRESS_TRIGGER_TOKENS,
                DEFAULT_KEEP_RECENT_MESSAGES, summarizer);
    }

    public CompactingChatMemory(String id, int maxContextTokens, int compressTriggerTokens,
                                int keepRecentMessages,
                                Function<List<ChatMessage>, String> summarizer) {
        this.id = Objects.requireNonNull(id, "id");
        if (maxContextTokens <= 0) throw new IllegalArgumentException("maxContextTokens <= 0");
        if (compressTriggerTokens <= 0 || compressTriggerTokens > maxContextTokens) {
            throw new IllegalArgumentException("invalid compressTriggerTokens");
        }
        this.maxContextTokens = maxContextTokens;
        this.compressTriggerTokens = compressTriggerTokens;
        this.keepRecentMessages = Math.max(2, keepRecentMessages);
        this.summarizer = summarizer;
    }

    public void setSummarizer(Function<List<ChatMessage>, String> summarizer) {
        this.summarizer = summarizer;
    }

    public void setOnCompactionStart(Runnable onCompactionStart) {
        this.onCompactionStart = onCompactionStart;
    }

    public void configureWindow(int maxTokens, int compressTokens) {
        int clampedMax = Math.max(256, maxTokens);
        int clampedCompress = Math.max(128, Math.min(compressTokens, clampedMax));
        synchronized (lock) {
            this.maxContextTokens = clampedMax;
            this.compressTriggerTokens = clampedCompress;
        }
    }

    public int maxContextTokens() {
        return maxContextTokens;
    }

    private void notifyCompactionStart() {
        Runnable cb = onCompactionStart;
        if (cb != null) {
            try {
                cb.run();
            } catch (RuntimeException error) {
                LOG.warn("[AMCP] compaction notice callback failed[{}]: {}", id, error.toString());
            }
        }
    }

    public void bindMemoryStore(java.util.function.Supplier<io.github.amcp.memory.MemoryStore> supplier) {
        this.storeSupplier = supplier;
    }

    /** Load persisted summary + recent conversation turns from SQLite once on bind/startup. */
    public void hydrateIfNeeded() {
        if (hydrated) return;
        var supplier = storeSupplier;
        var store = supplier == null ? null : supplier.get();
        if (store == null) return;
        List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> entries;
        try {
            entries = store.loadChatMemory();
        } catch (RuntimeException error) {
            LOG.warn("[AMCP] could not hydrate chat memory[{}]: {}", id, error.toString());
            return;
        }
        synchronized (lock) {
            if (hydrated) return;
            hydrated = true;
            if (entries == null || entries.isEmpty()) return;
            SystemMessage existingSystem = (!messages.isEmpty() && messages.get(0).type() == ChatMessageType.SYSTEM)
                    ? (SystemMessage) messages.get(0) : null;
            messages.clear();
            messageTokens.clear();
            estimatedTotalTokens = 0;
            if (existingSystem != null) {
                replaceSystemMessage(existingSystem);
            }
            for (var entry : entries) {
                if (entry == null || entry.content() == null || entry.content().isBlank()) continue;
                ChatMessage msg;
                if ("SUMMARY".equals(entry.role())) {
                    msg = UserMessage.from("[先前对话压缩摘要]\n" + entry.content());
                } else if ("AI".equals(entry.role())) {
                    msg = AiMessage.from(entry.content());
                } else {
                    msg = UserMessage.from(entry.content());
                }
                messages.add(msg);
                int tokens = estimateMessageTokens(msg);
                messageTokens.add(tokens);
                estimatedTotalTokens += tokens;
            }
            LOG.info("[AMCP] hydrated {} persisted chat memory entries[{}] ({} est tokens)",
                    entries.size(), id, estimatedTotalTokens);
        }
    }

    @Override
    public Object id() {
        return id;
    }

    @Override
    public void add(ChatMessage message) {
        if (message == null) return;
        List<ChatMessage> toCompact = null;
        int tokensBefore = 0;
        int sizeBefore = 0;

        synchronized (lock) {
            if (message.type() == ChatMessageType.SYSTEM) {
                replaceSystemMessage((SystemMessage) message);
            } else {
                // Drop an empty/orphan tool result or duplicate trailing artifact cleanly.
                messages.add(message);
                int tokens = estimateMessageTokens(message);
                messageTokens.add(tokens);
                estimatedTotalTokens += tokens;
            }
            if (effectiveTokenCountLocked() >= compressTriggerTokens) {
                int splitEnd = findCompactionSplitEndLocked();
                int firstNonSystem = firstNonSystemIndexLocked();
                if (splitEnd > firstNonSystem) {
                    toCompact = new ArrayList<>(messages.subList(firstNonSystem, splitEnd));
                    tokensBefore = effectiveTokenCountLocked();
                    sizeBefore = messages.size();
                }
            }
        }

        boolean compacted = false;
        String compactedSummary = null;
        List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> tailSnapshot = null;
        if (toCompact != null && !toCompact.isEmpty()) {
            notifyCompactionStart();
            String summaryText = invokeSummarizerSafely(toCompact);
            if (summaryText != null && !summaryText.isBlank()) {
                compactedSummary = summaryText.strip();
                synchronized (lock) {
                    applyCompactionLocked(toCompact, compactedSummary, tokensBefore, sizeBefore);
                    compacted = true;
                    tailSnapshot = snapshotTailLocked();
                }
            }
        }

        synchronized (lock) {
            enforceHardCeilingLocked();
        }
        persistMessageUpdate(message, compacted, compactedSummary, tailSnapshot);
    }

    /**
     * Emergency compaction triggered when an upstream model rejects a request with a
     * context-length overflow error (e.g. switching to a smaller-window backend).
     */
    public boolean forceCompactForOverflow() {
        List<ChatMessage> toCompact = null;
        int tokensBefore = 0;
        int sizeBefore = 0;
        boolean droppedWithoutSummary = false;

        synchronized (lock) {
            int first = firstNonSystemIndexLocked();
            int remaining = messages.size() - first;
            if (remaining <= 2) {
                return false;
            }
            tokensBefore = effectiveTokenCountLocked();
            sizeBefore = messages.size();
            int keepTail = Math.min(4, Math.max(1, remaining / 2));
            int splitEnd = advancePastToolGroupLocked(Math.max(first + 1, messages.size() - keepTail));
            if (splitEnd >= messages.size()) {
                splitEnd = advancePastToolGroupLocked(first + Math.max(1, remaining / 2));
            }
            if (splitEnd > first && splitEnd < messages.size()) {
                toCompact = new ArrayList<>(messages.subList(first, splitEnd));
            } else {
                // Single oversized message/tool-group head: trim oldest item safely.
                int removeEnd = Math.min(messages.size() - 1, advancePastToolGroupLocked(first + 1));
                for (int k = first; k < removeEnd; k++) {
                    int removed = messageTokens.remove(first);
                    messages.remove(first);
                    estimatedTotalTokens = Math.max(0, estimatedTotalTokens - removed);
                }
                lastReportedPromptTokens = estimatedTotalTokens;
                droppedWithoutSummary = removeEnd > first;
            }
        }

        if (droppedWithoutSummary) {
            List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> tailSnapshot;
            synchronized (lock) {
                tailSnapshot = snapshotTailLocked();
            }
            persistMessageUpdate(null, true, "早期对话因模型上下文超限已自动精简。", tailSnapshot);
            return true;
        }
        if (toCompact == null || toCompact.isEmpty()) {
            return false;
        }
        notifyCompactionStart();
        String summaryText = invokeSummarizerSafely(toCompact);
        if (summaryText == null || summaryText.isBlank()) {
            return false;
        }
        String cleanSummary = summaryText.strip();
        List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> tailSnapshot;
        synchronized (lock) {
            applyCompactionLocked(toCompact, cleanSummary, tokensBefore, sizeBefore);
            tailSnapshot = snapshotTailLocked();
        }
        persistMessageUpdate(null, true, cleanSummary, tailSnapshot);
        return true;
    }

    private void persistMessageUpdate(ChatMessage message, boolean compacted, String compactedSummary,
                                      List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> tailSnapshot) {
        var supplier = storeSupplier;
        var store = supplier == null ? null : supplier.get();
        if (store == null) return;
        try {
            if (compacted) {
                store.replaceChatMemoryWithSummary(compactedSummary, tailSnapshot);
                return;
            }
            if (message.type() == ChatMessageType.USER) {
                String clean = stripEphemeralSnapshot(extractText(message));
                if (!clean.isBlank() && !clean.startsWith("[先前对话压缩摘要]")) {
                    store.appendChatMemory("USER", clean, 30);
                }
            } else if (message.type() == ChatMessageType.AI) {
                String text = ((AiMessage) message).text();
                if (text != null && !text.isBlank()) {
                    store.appendChatMemory("AI", trimTo(text.strip(), 800), 30);
                }
            }
        } catch (RuntimeException error) {
            LOG.warn("[AMCP] chat memory persist failed[{}]: {}", id, error.toString());
        }
    }

    private List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> snapshotTailLocked() {
        List<io.github.amcp.memory.MemoryStore.ChatMemoryEntry> out = new ArrayList<>();
        int start = firstNonSystemIndexLocked();
        long now = System.currentTimeMillis();
        for (int i = start; i < messages.size(); i++) {
            ChatMessage m = messages.get(i);
            if (m.type() == ChatMessageType.USER) {
                String clean = stripEphemeralSnapshot(extractText(m));
                if (!clean.isBlank() && !clean.startsWith("[先前对话压缩摘要]")) {
                    out.add(new io.github.amcp.memory.MemoryStore.ChatMemoryEntry("USER", clean, now));
                }
            } else if (m.type() == ChatMessageType.AI) {
                String text = ((AiMessage) m).text();
                if (text != null && !text.isBlank()) {
                    out.add(new io.github.amcp.memory.MemoryStore.ChatMemoryEntry("AI", trimTo(text.strip(), 800), now));
                }
            }
        }
        return out;
    }

    static String stripEphemeralSnapshot(String raw) {
        if (raw == null) return "";
        String cleaned = raw;
        for (String marker : new String[]{
                "\n<最近公屏消息", "\n<后台行动最新进展>", "\n<当前任务状态>", "\n<HIDDEN_TODO>",
                "\n<整合包任务书与推荐目标>", "\n<整合包生存直觉提示>", "\n<我的经验笔记>",
                "\n<HIGHLIGHT_RADAR>", "\n<记忆档案>", "\n当前世界：", "\n本回合新事件：", "\n眼前景象"}) {
            int idx = cleaned.indexOf(marker);
            if (idx >= 0) {
                cleaned = cleaned.substring(0, idx);
            }
        }
        return trimTo(cleaned.strip(), 800);
    }

    /**
     * Strips ephemeral per-turn world/memory/todo blocks from historical UserMessages
     * and repairs any incomplete tool-call tail caused by stream timeouts/errors so
     * subsequent LLM requests remain valid and compact.
     */
    public void sanitizeBeforeNewTurn() {
        synchronized (lock) {
            if (messages.isEmpty()) return;
            for (int i = 0; i < messages.size(); i++) {
                ChatMessage msg = messages.get(i);
                if (msg.type() == ChatMessageType.USER) {
                    String raw = extractText(msg);
                    String stripped = stripEphemeralSnapshot(raw);
                    if (!stripped.isBlank() && !stripped.equals(raw)) {
                        messages.set(i, UserMessage.from(stripped));
                    }
                }
            }
            // Repair broken tool-call pairs in-place cleanly.
            for (int i = firstNonSystemIndexLocked(); i < messages.size(); ) {
                ChatMessage cur = messages.get(i);
                if (cur instanceof AiMessage ai && ai.hasToolExecutionRequests()) {
                    boolean hasResultAfter = (i + 1 < messages.size())
                            && messages.get(i + 1).type() == ChatMessageType.TOOL_EXECUTION_RESULT;
                    if (!hasResultAfter) {
                        String text = ai.text();
                        if (text != null && !text.isBlank()) {
                            messages.set(i, AiMessage.from(text));
                            i++;
                        } else {
                            messages.remove(i);
                        }
                        continue;
                    }
                }
                if (cur.type() == ChatMessageType.TOOL_EXECUTION_RESULT) {
                    boolean hasAiBefore = (i - 1 >= firstNonSystemIndexLocked())
                            && ((messages.get(i - 1) instanceof AiMessage prevAi && prevAi.hasToolExecutionRequests())
                            || messages.get(i - 1).type() == ChatMessageType.TOOL_EXECUTION_RESULT);
                    if (!hasAiBefore) {
                        messages.remove(i);
                        continue;
                    }
                }
                i++;
            }
            // Close any dangling tool-result tail with an assistant bridge message so
            // the next UserMessage never sits directly after ToolExecutionResultMessage.
            if (!messages.isEmpty() && messages.get(messages.size() - 1).type() == ChatMessageType.TOOL_EXECUTION_RESULT) {
                messages.add(AiMessage.from(INTERNAL_TOOL_BRIDGE));
            }
            // Drop any unanswered trailing UserMessage left behind by an aborted/timed-out request
            // so retries don't stack duplicate user prompts.
            while (messages.size() > firstNonSystemIndexLocked() + 1) {
                ChatMessage last = messages.get(messages.size() - 1);
                ChatMessage prev = messages.get(messages.size() - 2);
                if (last.type() == ChatMessageType.USER && prev.type() == ChatMessageType.USER) {
                    messages.remove(messages.size() - 1);
                } else {
                    break;
                }
            }
            recomputeTokenCountsLocked();
        }
    }

    /** Removes a trailing unanswered UserMessage before a blocking retry re-sends the same prompt. */
    public void dropTrailingUserMessageIfUnanswered() {
        synchronized (lock) {
            if (!messages.isEmpty() && messages.get(messages.size() - 1).type() == ChatMessageType.USER) {
                messages.remove(messages.size() - 1);
                recomputeTokenCountsLocked();
            }
        }
    }

    private void recomputeTokenCountsLocked() {
        messageTokens.clear();
        int total = 0;
        for (ChatMessage msg : messages) {
            int t = estimateMessageTokens(msg);
            messageTokens.add(t);
            total += t;
        }
        estimatedTotalTokens = total;
        lastReportedPromptTokens = total;
    }

    private static String trimTo(String text, int max) {
        if (text == null || text.length() <= max) return text == null ? "" : text;
        return text.substring(0, max) + "...";
    }

    @Override
    public List<ChatMessage> messages() {
        synchronized (lock) {
            return new ArrayList<>(messages);
        }
    }

    @Override
    public void clear() {
        synchronized (lock) {
            messages.clear();
            messageTokens.clear();
            estimatedTotalTokens = 0;
            lastReportedPromptTokens = 0;
        }
    }

    /** Record the real prompt token usage reported by the LLM API for tighter calibration. */
    public void recordProviderInputTokens(int inputTokens) {
        if (inputTokens <= 0) return;
        synchronized (lock) {
            lastReportedPromptTokens = Math.max(lastReportedPromptTokens, inputTokens);
        }
    }

    public int estimatedTokens() {
        synchronized (lock) {
            return effectiveTokenCountLocked();
        }
    }

    public int compactionCount() {
        synchronized (lock) {
            return compactions;
        }
    }

    private int effectiveTokenCountLocked() {
        return Math.max(estimatedTotalTokens, lastReportedPromptTokens);
    }

    private void replaceSystemMessage(SystemMessage system) {
        if (!messages.isEmpty() && messages.get(0).type() == ChatMessageType.SYSTEM) {
            int oldTokens = messageTokens.get(0);
            int nextTokens = estimateMessageTokens(system);
            messages.set(0, system);
            messageTokens.set(0, nextTokens);
            estimatedTotalTokens += (nextTokens - oldTokens);
        } else {
            int nextTokens = estimateMessageTokens(system);
            messages.add(0, system);
            messageTokens.add(0, nextTokens);
            estimatedTotalTokens += nextTokens;
        }
    }

    private int firstNonSystemIndexLocked() {
        return (!messages.isEmpty() && messages.get(0).type() == ChatMessageType.SYSTEM) ? 1 : 0;
    }

    /**
     * Find an exclusive upper index in {@link #messages} to summarize, keeping at
     * least {@link #keepRecentMessages} trailing messages and never slicing an
     * {@link AiMessage} with tool requests away from its {@link ToolExecutionResultMessage}s.
     */
    private int findCompactionSplitEndLocked() {
        int first = firstNonSystemIndexLocked();
        int minEnd = Math.max(first, messages.size() - keepRecentMessages);
        if (minEnd <= first) return first;
        int split = advancePastToolGroupLocked(minEnd);
        if (split >= messages.size()) {
            // Try shrinking keepRecentMessages half-way if tail was one giant tool batch.
            split = first + Math.max(0, (messages.size() - first) / 2);
            split = advancePastToolGroupLocked(split);
            if (split >= messages.size()) return first;
        }
        return split;
    }

    private int advancePastToolGroupLocked(int index) {
        int i = index;
        while (i < messages.size() && messages.get(i).type() == ChatMessageType.TOOL_EXECUTION_RESULT) {
            i++;
        }
        return i;
    }

    private String invokeSummarizerSafely(List<ChatMessage> segment) {
        Function<List<ChatMessage>, String> fn = summarizer;
        if (fn != null) {
            try {
                List<List<ChatMessage>> chunks = splitSegmentForSummary(segment, MAX_SUMMARY_CHUNK_CHARS, 3);
                if (chunks.size() == 1) {
                    String out = fn.apply(chunks.get(0));
                    if (out != null && !out.isBlank()) return out;
                } else {
                    StringBuilder combined = new StringBuilder();
                    for (List<ChatMessage> chunk : chunks) {
                        String part = fn.apply(chunk);
                        if (part != null && !part.isBlank()) {
                            if (!combined.isEmpty()) combined.append('\n');
                            combined.append(part.strip());
                        }
                    }
                    if (!combined.isEmpty()) return combined.toString();
                }
            } catch (RuntimeException error) {
                LOG.warn("[AMCP] mind context compression fallback[{}]: {}", id, error.toString());
            }
        }
        return deterministicFallbackSummary(segment);
    }

    private static List<List<ChatMessage>> splitSegmentForSummary(List<ChatMessage> segment, int maxChars, int maxChunks) {
        if (segment == null || segment.isEmpty()) return List.of();
        List<List<ChatMessage>> chunks = new ArrayList<>();
        List<ChatMessage> current = new ArrayList<>();
        int currentChars = 0;
        for (ChatMessage msg : segment) {
            int msgChars = Math.min(1200, extractText(msg).length()) + 16;
            if (!current.isEmpty() && currentChars + msgChars > maxChars) {
                chunks.add(current);
                current = new ArrayList<>();
                currentChars = 0;
            }
            current.add(msg);
            currentChars += msgChars;
        }
        if (!current.isEmpty()) {
            chunks.add(current);
        }
        if (chunks.size() <= maxChunks) {
            return chunks;
        }
        // Keep earliest and most recent slices if huge so summarization remains bounded and fast.
        List<List<ChatMessage>> bounded = new ArrayList<>(maxChunks);
        bounded.add(chunks.get(0));
        int tailStart = Math.max(1, chunks.size() - (maxChunks - 1));
        for (int i = tailStart; i < chunks.size(); i++) {
            bounded.add(chunks.get(i));
        }
        return bounded;
    }

    private void applyCompactionLocked(List<ChatMessage> compactedPrefix, String summaryText,
                                       int tokensBefore, int sizeBefore) {
        int first = firstNonSystemIndexLocked();
        int matchLen = compactedPrefix.size();
        if (first + matchLen > messages.size()) return;
        for (int i = 0; i < matchLen; i++) {
            if (messages.get(first + i) != compactedPrefix.get(i)) {
                return;
            }
        }
        UserMessage summaryMsg = UserMessage.from("[先前对话压缩摘要]\n" + summaryText);
        int summaryTokens = estimateMessageTokens(summaryMsg);
        int removedTokens = 0;
        for (int i = 0; i < matchLen; i++) {
            removedTokens += messageTokens.get(first);
            messages.remove(first);
            messageTokens.remove(first);
        }
        messages.add(first, summaryMsg);
        messageTokens.add(first, summaryTokens);
        estimatedTotalTokens = Math.max(0, estimatedTotalTokens - removedTokens + summaryTokens);
        // Reset reported calibration floor to match compacted token estimate.
        lastReportedPromptTokens = estimatedTotalTokens;
        compactions++;
        LOG.info("[AMCP] mind memory compacted[{}]: before_tokens={} after_tokens={} messages={}->{}",
                id, tokensBefore, estimatedTotalTokens, sizeBefore, messages.size());
    }

    private void enforceHardCeilingLocked() {
        while (estimatedTotalTokens > maxContextTokens && messages.size() > firstNonSystemIndexLocked() + 1) {
            int idx = firstNonSystemIndexLocked();
            int end = Math.min(messages.size() - 1, advancePastToolGroupLocked(idx + 1));
            for (int k = idx; k < end; k++) {
                int removed = messageTokens.remove(idx);
                messages.remove(idx);
                estimatedTotalTokens = Math.max(0, estimatedTotalTokens - removed);
            }
            if (end == idx) break;
        }
    }

    /** Format older turns cleanly when calling an LLM summarizer or fallback. */
    public static String renderSegmentForSummary(List<ChatMessage> segment) {
        StringBuilder sb = new StringBuilder();
        for (ChatMessage msg : segment) {
            if (msg.type() == ChatMessageType.TOOL_EXECUTION_RESULT) continue;
            String raw = extractText(msg);
            if (raw.startsWith("[先前对话压缩摘要]") || raw.contains("早期对话关键记录")) {
                java.util.LinkedHashSet<String> unwrapped = new java.util.LinkedHashSet<>();
                for (String line : raw.split("\\R")) {
                    String norm = normalizeSummaryLine(line);
                    if (!norm.isBlank()) unwrapped.add(norm);
                }
                if (!unwrapped.isEmpty()) {
                    sb.append("SUMMARY:\n");
                    for (String line : unwrapped) {
                        sb.append("- ").append(trimTo(line, 180)).append('\n');
                    }
                }
                continue;
            }
            String body = raw.replaceAll("\\s*\\[tools:[^\\]]*\\]", "").strip();
            if (body.isBlank() || INTERNAL_TOOL_BRIDGE.equals(body)) continue;
            if (body.length() > 1200) body = body.substring(0, 1200) + "...";
            sb.append(msg.type().name()).append(": ").append(body).append('\n');
        }
        return sb.toString();
    }

    static String normalizeSummaryLine(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\r', ' ').replace('\n', ' ').strip();
        boolean stripped;
        do {
            stripped = false;
            if (s.startsWith("- ") || s.startsWith("* ")) {
                s = s.substring(2).stripLeading();
                stripped = true;
            }
            for (String rolePrefix : new String[]{"玩家:", "玩家：", "USER:", "AI:", "我:", "我：", "助手:", "助手："}) {
                if (s.startsWith(rolePrefix)) {
                    String rest = s.substring(rolePrefix.length()).stripLeading();
                    if (rest.startsWith("[先前对话压缩摘要]")
                            || rest.startsWith("早期对话关键记录")
                            || rest.startsWith("- ")
                            || rest.startsWith("* ")
                            || rest.startsWith("玩家:") || rest.startsWith("玩家：")
                            || rest.startsWith("我:") || rest.startsWith("我：")) {
                        s = rest;
                        stripped = true;
                        break;
                    }
                }
            }
            if (s.startsWith("[先前对话压缩摘要]")) {
                s = s.substring("[先前对话压缩摘要]".length()).stripLeading();
                stripped = true;
            }
            if (s.startsWith("早期对话关键记录（自动截断摘要）：")) {
                s = s.substring("早期对话关键记录（自动截断摘要）：".length()).stripLeading();
                stripped = true;
            } else if (s.startsWith("早期对话关键记录(自动截断摘要):")) {
                s = s.substring("早期对话关键记录(自动截断摘要):".length()).stripLeading();
                stripped = true;
            }
        } while (stripped);
        s = s.replaceAll("\\s*\\[tools:[^\\]]*\\]", "").strip();
        if (s.equals(INTERNAL_TOOL_BRIDGE) || s.startsWith("tool_result") || s.isBlank()) {
            return "";
        }
        return s.replaceAll("\\s{2,}", " ");
    }

    private static String deterministicFallbackSummary(List<ChatMessage> segment) {
        java.util.LinkedHashSet<String> bullets = new java.util.LinkedHashSet<>();
        for (ChatMessage msg : segment) {
            if (bullets.size() >= 12) break;
            if (msg.type() == ChatMessageType.TOOL_EXECUTION_RESULT) continue;
            String raw = extractText(msg);
            if (raw.startsWith("[先前对话压缩摘要]") || raw.contains("早期对话关键记录")) {
                for (String line : raw.split("\\R")) {
                    String norm = normalizeSummaryLine(line);
                    if (!norm.isBlank()) {
                        bullets.add(trimTo(norm, 120));
                        if (bullets.size() >= 12) break;
                    }
                }
                continue;
            }
            String clean = raw.replace('\r', ' ').replace('\n', ' ')
                    .replaceAll("\\s*\\[tools:[^\\]]*\\]", "").strip()
                    .replaceAll("\\s{2,}", " ");
            if (clean.isBlank() || INTERNAL_TOOL_BRIDGE.equals(clean)) continue;
            String labeled = (msg.type() == ChatMessageType.USER ? "玩家: " : "我: ") + clean;
            bullets.add(trimTo(labeled, 120));
        }
        StringBuilder sb = new StringBuilder("早期对话关键记录（自动截断摘要）：\n");
        for (String bullet : bullets) {
            sb.append("- ").append(bullet).append('\n');
        }
        return sb.toString();
    }

    /** Conservative CJK + ASCII token estimate (~1 CJK char = 1 token, ~3.5 ASCII chars = 1 token). */
    public static int estimateMessageTokens(ChatMessage message) {
        if (message == null) return 0;
        String text = extractText(message);
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x2E80) {
                cjk++;
            } else {
                other++;
            }
        }
        return 8 + cjk + (other + 3) / 4;
    }

    static String extractText(ChatMessage msg) {
        if (msg == null) return "";
        return switch (msg.type()) {
            case SYSTEM -> ((SystemMessage) msg).text();
            case AI -> {
                AiMessage ai = (AiMessage) msg;
                String t = ai.text() == null ? "" : ai.text();
                if (ai.hasToolExecutionRequests()) {
                    t += " [tools:" + ai.toolExecutionRequests().stream()
                            .map(r -> r.name() + "(" + r.arguments() + ")")
                            .reduce((a, b) -> a + "," + b).orElse("") + "]";
                }
                yield t;
            }
            case TOOL_EXECUTION_RESULT -> {
                ToolExecutionResultMessage tr = (ToolExecutionResultMessage) msg;
                yield tr.toolName() + "->" + (tr.text() == null ? "" : tr.text());
            }
            case USER -> {
                UserMessage um = (UserMessage) msg;
                StringBuilder out = new StringBuilder();
                for (Content c : um.contents()) {
                    if (c instanceof TextContent tc) {
                        if (!out.isEmpty()) out.append('\n');
                        out.append(tc.text());
                    } else {
                        out.append("[image]");
                    }
                }
                yield out.toString();
            }
            default -> msg.toString();
        };
    }
}
