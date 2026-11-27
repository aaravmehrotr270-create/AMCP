package io.github.amcp;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM reflection helpers for extracting FTB Quests chapter filenames and clean text
 * without depending on Minecraft classes at unit-test time.
 */
final class QuestReflectionSupport {
    private static final Pattern FORMAT_CODE_PATTERN = Pattern.compile("(?i)[&§][0-9a-fk-or]");
    private static final Pattern FILTER_ITEM_PATTERN = Pattern.compile("item\\(([^()]+)\\)");
    private static final Pattern FILTER_TAG_PATTERN = Pattern.compile("(?:item_tag|tag)\\(([^()]+)\\)");
    private static final Pattern FILTER_MOD_PATTERN = Pattern.compile("mod\\(([^()]+)\\)");

    private QuestReflectionSupport() {
    }

    static Method findMethodOrNull(Class<?> owner, String name, Class<?>... params) {
        if (owner == null || name == null) return null;
        try {
            return owner.getMethod(name, params);
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }

    static String stripQuestExtension(String rawName) {
        if (rawName == null) return "";
        String trimmed = rawName.strip();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".snbt") || lower.endsWith(".json")) {
            return trimmed.substring(0, trimmed.length() - 5).strip();
        }
        return trimmed;
    }

    static boolean isFilterPlaceholderId(String id) {
        if (id == null || id.isBlank()) return false;
        String lower = id.strip().toLowerCase(Locale.ROOT);
        return lower.startsWith("ftbfiltersystem:")
                || lower.startsWith("itemfilters:")
                || lower.contains("smart_filter");
    }

    /**
     * Parses an FTB Filter System DSL string server-side without calling client-only display helpers.
     * Supports {@code or(...)}, {@code and(...)}, {@code item(...)}, {@code item_tag(...)/tag(...)},
     * {@code mod(...)}, and skips {@code not(...)} clauses.
     */
    static List<String> extractFilterTargets(String filterExpr,
                                             Function<String, List<String>> tagExpander,
                                             int maxItems) {
        if (filterExpr == null || filterExpr.isBlank() || maxItems <= 0) {
            return List.of();
        }
        String sanitized = stripNotClauses(filterExpr.strip());
        Set<String> resolved = new LinkedHashSet<>();

        Matcher itemMatcher = FILTER_ITEM_PATTERN.matcher(sanitized);
        while (itemMatcher.find() && resolved.size() < maxItems) {
            String token = cleanFilterToken(itemMatcher.group(1));
            if (!token.isEmpty()) {
                resolved.add(token.contains(":") ? token : "minecraft:" + token);
            }
        }

        Matcher tagMatcher = FILTER_TAG_PATTERN.matcher(sanitized);
        while (tagMatcher.find() && resolved.size() < maxItems) {
            String tagToken = cleanFilterToken(tagMatcher.group(1));
            if (tagToken.startsWith("#")) {
                tagToken = tagToken.substring(1).strip();
            }
            if (tagToken.isEmpty() || tagExpander == null) continue;
            List<String> expanded = tagExpander.apply(tagToken);
            if (expanded != null) {
                for (String id : expanded) {
                    if (id == null || id.isBlank() || isFilterPlaceholderId(id)) continue;
                    resolved.add(id.strip());
                    if (resolved.size() >= maxItems) break;
                }
            }
            if (expanded == null || expanded.isEmpty()) {
                resolved.add("#" + tagToken);
            }
        }

        if (resolved.isEmpty()) {
            Matcher modMatcher = FILTER_MOD_PATTERN.matcher(sanitized);
            while (modMatcher.find() && resolved.size() < maxItems) {
                String modId = cleanFilterToken(modMatcher.group(1));
                if (!modId.isEmpty()) {
                    resolved.add("mod:" + modId);
                }
            }
        }

        if (resolved.isEmpty()) {
            String compact = filterExpr.strip().replaceAll("\\s+", " ");
            resolved.add("filter:" + (compact.length() > 64 ? compact.substring(0, 64) : compact));
        }
        return new ArrayList<>(resolved);
    }

    private static String cleanFilterToken(String raw) {
        if (raw == null) return "";
        String t = raw.strip();
        if (t.length() >= 2 && ((t.startsWith("\"") && t.endsWith("\""))
                || (t.startsWith("'") && t.endsWith("'")))) {
            t = t.substring(1, t.length() - 1).strip();
        }
        return t;
    }

    private static String stripNotClauses(String expr) {
        StringBuilder out = new StringBuilder(expr.length());
        int i = 0;
        while (i < expr.length()) {
            if (expr.regionMatches(true, i, "not(", 0, 4)
                    && (i == 0 || !Character.isLetterOrDigit(expr.charAt(i - 1)))) {
                int depth = 1;
                i += 4;
                while (i < expr.length() && depth > 0) {
                    char ch = expr.charAt(i++);
                    if (ch == '(') depth++;
                    else if (ch == ')') depth--;
                }
            } else {
                out.append(expr.charAt(i++));
            }
        }
        return out.toString();
    }

    static String cleanPlainText(Object obj) {
        if (obj == null) return "";
        String raw = obj.toString();
        if (raw == null || raw.isEmpty()) return "";
        return FORMAT_CODE_PATTERN.matcher(raw).replaceAll("")
                .replaceAll("\\s+", " ")
                .strip();
    }

    static String extractChapterFilename(Object chapter,
                                         Method cachedGetFilename,
                                         Method cachedGetPath,
                                         Method cachedGetCodeForFilename,
                                         Method cachedGetCodeString,
                                         Consumer<String> warnLog) {
        if (chapter == null) return "";
        Method filenameMethod = cachedGetFilename != null
                ? cachedGetFilename
                : findMethodOrNull(chapter.getClass(), "getFilename");
        if (filenameMethod != null) {
            try {
                String fn = cleanPlainText(filenameMethod.invoke(chapter));
                if (!fn.isBlank()) return stripQuestExtension(fn);
            } catch (Throwable err) {
                if (warnLog != null) warnLog.accept("getFilename failed: " + err);
            }
        }
        Method pathMethod = cachedGetPath != null
                ? cachedGetPath
                : findMethodOrNull(chapter.getClass(), "getPath");
        if (pathMethod != null) {
            try {
                Object pathObj = pathMethod.invoke(chapter);
                if (pathObj instanceof Optional<?> opt && opt.isPresent()
                        && opt.get() instanceof Path path && path.getFileName() != null) {
                    String stripped = stripQuestExtension(cleanPlainText(path.getFileName().toString()));
                    if (!stripped.isBlank()) return stripped;
                } else if (pathObj instanceof Path path && path.getFileName() != null) {
                    String stripped = stripQuestExtension(cleanPlainText(path.getFileName().toString()));
                    if (!stripped.isBlank()) return stripped;
                }
            } catch (Throwable err) {
                if (warnLog != null) warnLog.accept("getPath fallback failed: " + err);
            }
        }
        Method codeFileMethod = cachedGetCodeForFilename != null
                ? cachedGetCodeForFilename
                : findMethodOrNull(chapter.getClass(), "getCodeStringForFilename");
        if (codeFileMethod != null) {
            try {
                String codeName = cleanPlainText(codeFileMethod.invoke(chapter));
                if (!codeName.isBlank()) return codeName;
            } catch (Throwable err) {
                if (warnLog != null) warnLog.accept("getCodeStringForFilename fallback failed: " + err);
            }
        }
        Method codeMethod = cachedGetCodeString != null
                ? cachedGetCodeString
                : findMethodOrNull(chapter.getClass(), "getCodeString");
        if (codeMethod != null) {
            try {
                String code = cleanPlainText(codeMethod.invoke(chapter));
                if (!code.isBlank()) return code;
            } catch (Throwable err) {
                if (warnLog != null) warnLog.accept("getCodeString fallback failed: " + err);
            }
        }
        return "";
    }
}
