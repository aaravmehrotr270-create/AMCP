package io.github.amcp.mind;

import java.util.List;
import java.util.Locale;

/**
 * Tier-0 reflexes as a word table, not substring regexes (vx1 §10.3). English
 * words must match a whole token ("stopwatch" is not "stop"); Chinese phrases
 * are matched on the raw string after removing the exception phrases.
 */
public final class ReflexWords {
    public enum Action { STOP, FOLLOW, WAIT }

    private static final List<String> STOP_WORDS = List.of(
            "stop", "停下", "停止", "住手");
    private static final List<String> FOLLOW_WORDS = List.of(
            "follow", "come", "过来", "跟着我", "跟上");
    private static final List<String> WAIT_WORDS = List.of(
            "wait", "等一下", "别动");

    private static final List<String> CONVERSATIONAL_INDICATORS = List.of(
            "比如", "有哪些", "怎么改", "为什么", "怎么样", "什么意思");

    private static final List<String> WAIT_DENGDENG_PREFIXES = List.of(
            "", "先", "你", "请", "快", "麻烦", "你先", "请先", "稍微");

    private static final List<String> WAIT_DENGDENG_TAILS = List.of(
            "", "我", "啊", "呀", "吧", "哦", "哈", "一下", "先", "我先", "再走", "好吗", "可以吗");

    /** Phrases that contain a command word but are not a command. */
    private static final List<String> EXCEPTIONS = List.of(
            "停不下来", "别停下", "先别停下", "不要停下", "别停止", "不要停止",
            "别住手", "不要住手", "别动手", "别动作", "等一下我", "等一下我们", "等一下再说",
            "等一下再看", "等一下就好", "等一下我看看", "跟着我说", "跟着我说话",
            "跟着我念", "stopwatch", "stop sign", "come from", "wait for",
            "come true", "follow up");

    private ReflexWords() {
    }

    public static Action match(String text) {
        if (text == null || text.isBlank()) return null;
        String normalized = stripExceptions(text.toLowerCase(Locale.ROOT).strip());
        if (isConversationalSentence(normalized)) return null;
        if (matchesAny(normalized, STOP_WORDS)) return Action.STOP;
        if (matchesAny(normalized, FOLLOW_WORDS)) return Action.FOLLOW;
        if (matchesAny(normalized, WAIT_WORDS) || isWaitDengDeng(normalized)) return Action.WAIT;
        return null;
    }

    private static boolean isConversationalSentence(String normalized) {
        if (normalized.length() > 18) return true;
        for (String marker : CONVERSATIONAL_INDICATORS) {
            if (normalized.contains(marker)) return true;
        }
        return false;
    }

    /**
     * Treat "等等" as WAIT only when used as a short wait command ("等等", "先等等", "等等我",
     * "小鲸，等等"), never when used as trailing "etc." enumeration ("工具、路径等等").
     */
    private static boolean isWaitDengDeng(String normalized) {
        int idx = normalized.indexOf("等等");
        if (idx < 0 || normalized.indexOf("等等", idx + 2) >= 0) return false;
        String after = trimEdgePunct(normalized.substring(idx + 2));
        if (!WAIT_DENGDENG_TAILS.contains(after)) return false;

        String rawBefore = normalized.substring(0, idx);
        String trimmedBefore = rawBefore.strip();
        if (WAIT_DENGDENG_PREFIXES.contains(trimmedBefore)) {
            return true;
        }
        // Allow optional leading "<shortName>, <optional adverb>" vocative such as "小鲸，等等".
        boolean separatedByPause = !rawBefore.isEmpty() && isPauseChar(rawBefore.charAt(rawBefore.length() - 1));
        if (!separatedByPause) return false;
        String vocative = trimEdgePunct(trimmedBefore);
        if (vocative.isEmpty() || vocative.length() > 4) return false;
        for (int i = 0; i < vocative.length(); i++) {
            char c = vocative.charAt(i);
            if (Character.isWhitespace(c) || c == '，' || c == ',' || c == '、' || c == '。') {
                return false;
            }
        }
        return normalized.length() <= 10;
    }

    private static boolean isPauseChar(char c) {
        return Character.isWhitespace(c) || c == '，' || c == ',' || c == '：' || c == ':'
                || c == '!' || c == '！';
    }

    private static String trimEdgePunct(String s) {
        if (s == null || s.isEmpty()) return "";
        int start = 0;
        int end = s.length();
        while (start < end && isEdgePunctOrSpace(s.charAt(start))) start++;
        while (end > start && isEdgePunctOrSpace(s.charAt(end - 1))) end--;
        return s.substring(start, end);
    }

    private static boolean isEdgePunctOrSpace(char c) {
        return Character.isWhitespace(c)
                || "，。！？、；：“”‘’\"'.,!?;:~～—-()（）".indexOf(c) >= 0;
    }

    /** Calling the bot's own name is a wake, not a command (§10.3). */
    public static boolean isWake(String text, String name) {
        if (text == null || name == null || name.isBlank()) return false;
        return text.toLowerCase(Locale.ROOT)
                .contains(name.toLowerCase(Locale.ROOT));
    }

    private static String stripExceptions(String text) {
        String stripped = text;
        for (String exception : EXCEPTIONS) {
            stripped = stripped.replace(exception, " ");
        }
        return stripped;
    }

    private static boolean matchesAny(String text, List<String> words) {
        for (String word : words) {
            if (isAsciiWord(word)) {
                // Whole English token only: split on any non-letter/digit boundary.
                for (String token : text.split("[^a-z0-9]+")) {
                    if (token.equals(word)) return true;
                }
            } else if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAsciiWord(String word) {
        for (int i = 0; i < word.length(); i++) {
            if (word.charAt(i) > 127) return false;
        }
        return true;
    }
}
