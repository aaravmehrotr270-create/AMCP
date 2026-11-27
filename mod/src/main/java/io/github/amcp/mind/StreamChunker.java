package io.github.amcp.mind;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns streamed or completed model text into speakable chat lines: waits for at
 * least {@link #MIN_CHUNK} chars before flushing on sentence ends, avoids splitting
 * mid-word/clause up to {@link #MAX_CHUNK}, and drops re-emitted prefixes.
 */
public final class StreamChunker {
    public static final int MIN_CHUNK = 8;
    public static final int MAX_CHUNK = 120;

    private final StringBuilder raw = new StringBuilder();
    private final StringBuilder pending = new StringBuilder();
    private final List<String> emitted = new ArrayList<>();

    public List<String> accept(String token) {
        if (token == null || token.isEmpty()) return List.of();
        raw.append(token);
        pending.append(token);
        List<String> out = new ArrayList<>();
        while (shouldFlush()) {
            String chunk = flush(false);
            if (chunk != null) out.add(chunk);
        }
        return out;
    }

    public List<String> finish() {
        List<String> out = new ArrayList<>();
        while (!pending.isEmpty()) {
            String chunk = flush(pending.length() < MAX_CHUNK);
            if (chunk != null) out.add(chunk);
        }
        return out;
    }

    /**
     * Splits a completed response along sentence or clause/word boundaries without
     * cutting phrases unnecessarily; replies within {@link #MAX_CHUNK} stay whole.
     */
    public static List<String> splitForSpeech(String text) {
        if (text == null || text.isBlank()) return List.of();
        String clean = text.strip();
        if (clean.length() <= MAX_CHUNK) {
            return List.of(clean);
        }
        List<String> out = new ArrayList<>();
        int start = 0;
        int len = clean.length();
        while (start < len) {
            while (start < len && Character.isWhitespace(clean.charAt(start))) {
                start++;
            }
            if (start >= len) break;
            if (len - start <= MAX_CHUNK) {
                String tail = clean.substring(start).strip();
                if (!tail.isEmpty()) out.add(tail);
                break;
            }
            int end = findSplitEnd(clean, start, Math.min(len, start + MAX_CHUNK));
            if (end <= start) {
                end = Math.min(len, start + MAX_CHUNK);
            }
            String piece = clean.substring(start, end).strip();
            if (!piece.isEmpty()) {
                out.add(piece);
            }
            start = end;
        }
        return List.copyOf(out);
    }

    /** All text the model produced, for the synchronous fallback comparison. */
    public String rawText() {
        return raw.toString();
    }

    public String spokenText() {
        return String.join("", emitted);
    }

    private boolean shouldFlush() {
        if (pending.length() >= MAX_CHUNK) return true;
        if (pending.length() < MIN_CHUNK) return false;
        char last = pending.charAt(pending.length() - 1);
        return isHardBoundary(last);
    }

    private String flush(boolean flushAll) {
        int splitEnd = flushAll || pending.length() <= MAX_CHUNK
                ? pending.length()
                : findSplitEnd(pending, 0, MAX_CHUNK);
        if (splitEnd <= 0) {
            splitEnd = Math.min(pending.length(), MAX_CHUNK);
        }
        String chunk = pending.substring(0, splitEnd).strip();
        pending.delete(0, splitEnd);
        if (chunk.isEmpty()) return null;
        String spoken = String.join("", emitted);
        if (!spoken.isEmpty() && (spoken.endsWith(chunk) || emitted.contains(chunk))) {
            // Provider re-emitted its own prefix: do not type it twice.
            return null;
        }
        emitted.add(chunk);
        return chunk;
    }

    private static int findSplitEnd(CharSequence text, int start, int limit) {
        int minHard = Math.min(limit - 1, start + MIN_CHUNK - 1);
        for (int i = limit - 1; i >= minHard; i--) {
            if (isHardBoundary(text.charAt(i))) {
                return i + 1;
            }
        }
        int minSoft = Math.min(limit - 1, start + MAX_CHUNK / 2);
        for (int i = limit - 1; i >= minSoft; i--) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                return i;
            }
            if (isSoftBoundary(c)) {
                return i + 1;
            }
        }
        return limit;
    }

    private static boolean isHardBoundary(char c) {
        return c == '。' || c == '！' || c == '？' || c == '!'
                || c == '?' || c == '.' || c == '\n' || c == '；'
                || c == ';';
    }

    private static boolean isSoftBoundary(char c) {
        return c == '，' || c == ',' || c == '、' || c == '：' || c == ':';
    }
}
