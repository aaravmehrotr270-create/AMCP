package io.github.amcp.mind;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Per-turn finite state machine enforcing a single authoritative speech output per mind turn.
 * Buffers partial tokens within each tool-calling round and discards intermediate narration when
 * the round triggers tools, preventing multi-round repetition and dual stream/tool-say echoes.
 */
final class TurnSpeechGate {
    enum Mode {
        CHAT,
        WORKER
    }

    enum State {
        SILENT,
        PROGRESS_SENT,
        FINAL_SENT
    }

    static final int MAX_WORKER_TOOL_SAYS = 2;

    private final Mode mode;
    private State state = State.SILENT;
    private final StringBuilder roundBuffer = new StringBuilder();
    private String lastIntermediateText = "";
    private final List<String> spokenUtterances = new ArrayList<>();
    private int toolSayCount;

    TurnSpeechGate(Mode mode) {
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    synchronized Mode mode() {
        return mode;
    }

    synchronized State state() {
        return state;
    }

    synchronized boolean hasSpoken() {
        return state != State.SILENT;
    }

    synchronized String lastIntermediateText() {
        return lastIntermediateText;
    }

    synchronized String fullSpokenText() {
        return String.join("\n", spokenUtterances);
    }

    /** Buffers partial text tokens for the current round without emitting mid-loop to chat. */
    synchronized void acceptPartialToken(String token) {
        if (token == null || token.isEmpty() || state == State.FINAL_SENT) {
            return;
        }
        roundBuffer.append(token);
    }

    /** Marks the active round as tool-calling: archives any buffered narration and suppresses emission. */
    synchronized void onRoundHasToolCalls() {
        if (roundBuffer.length() > 0) {
            String candidate = roundBuffer.toString().strip();
            if (!candidate.isEmpty()) {
                lastIntermediateText = candidate;
            }
            roundBuffer.setLength(0);
        }
    }

    /** Emits a milestone speech line from {@code say(...)} if quota and dedup rules allow. */
    boolean tryEmitToolSay(String text, Consumer<String> emitter) {
        String toEmit;
        synchronized (this) {
            if (state == State.FINAL_SENT || text == null || text.isBlank()) {
                return false;
            }
            if (toolSayCount >= MAX_WORKER_TOOL_SAYS) {
                return false;
            }
            String clean = text.strip();
            if (clean.isEmpty() || MindRuntime.isNearDuplicateSpeech(clean, spokenUtterances)) {
                return false;
            }
            spokenUtterances.add(clean);
            toolSayCount++;
            state = State.PROGRESS_SENT;
            toEmit = clean;
        }
        if (emitter != null) {
            emitter.accept(toEmit);
        }
        return true;
    }

    /** Commits the turn's final response once, splitting only along semantic boundaries. */
    synchronized List<String> commitFinal(String completeResponseText) {
        if (state == State.FINAL_SENT) {
            roundBuffer.setLength(0);
            return List.of();
        }
        String candidate = (completeResponseText != null && !completeResponseText.isBlank())
                ? completeResponseText
                : roundBuffer.toString();
        roundBuffer.setLength(0);
        String clean = candidate == null ? "" : candidate.strip();
        if (isInternalContinuationMarker(clean) || clean.isEmpty()
                || MindRuntime.isNearDuplicateSpeech(clean, spokenUtterances)) {
            if (state == State.PROGRESS_SENT) {
                state = State.FINAL_SENT;
            }
            return List.of();
        }
        state = State.FINAL_SENT;
        spokenUtterances.add(clean);
        return StreamChunker.splitForSpeech(clean);
    }

    private static boolean isInternalContinuationMarker(String text) {
        return text.isEmpty()
                || text.startsWith(CompactingChatMemory.INTERNAL_TOOL_BRIDGE)
                || text.startsWith("（上一轮工具已执行，等待继续决策。）");
    }

    /** Emits a fallback response only if nothing has been spoken at all during this turn. */
    synchronized List<String> commitFallback(String fallbackText) {
        if (state != State.SILENT || fallbackText == null || fallbackText.isBlank()) {
            return List.of();
        }
        String clean = fallbackText.strip();
        if (clean.isEmpty()) {
            return List.of();
        }
        state = State.FINAL_SENT;
        spokenUtterances.add(clean);
        return StreamChunker.splitForSpeech(clean);
    }
}
