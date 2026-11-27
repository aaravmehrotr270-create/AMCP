package io.github.amcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Pure server-side reader for in-game modpack guidebooks (Modonomicon, Patchouli JSON,
 * and GuideME/AE2 Markdown guides). Never loads or touches client-only guidebook classes.
 */
public final class ModpackGuidebookBridge {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("AMCP");
    private static final Gson GSON = new Gson();
    private static final int MAX_INDEXED_ENTRIES = 4500;
    private static final int MAX_BODY_CHARS_PER_ENTRY = 1400;

    private static final Pattern PATCHOULI_TOKEN_PATTERN = Pattern.compile("\\$\\([^)]*\\)");
    private static final Pattern YAML_FRONTMATTER_PATTERN = Pattern.compile("^---\\R.*?\\R---\\R*", Pattern.DOTALL);
    private static final Pattern YAML_TITLE_PATTERN = Pattern.compile("(?m)^\\s*title\\s*:\\s*[\"']?([^\\r\\n\"']+)[\"']?\\s*$");
    private static final Pattern GUIDE_RECIPE_TAG_PATTERN = Pattern.compile("<RecipeFor\\b[^>]*\\bid\\s*=\\s*[\"']([^\"']+)[\"'][^>]*/?>");
    private static final Pattern GUIDE_ITEM_LINK_PATTERN = Pattern.compile("<ItemLink\\b[^>]*\\bid\\s*=\\s*[\"']([^\"']+)[\"'][^>]*/?>");
    private static final Pattern GUIDE_TAG_PATTERN = Pattern.compile("<[^>]+>");

    public record GuideBookSummary(String id, String modId, String title, String format, int entryCount) {}

    public record GuideEntry(
            String modId,
            String bookId,
            String bookTitle,
            String format,
            String category,
            String entryId,
            String title,
            String body,
            List<String> recipes) {}

    private record GuideIndex(List<GuideBookSummary> books, List<GuideEntry> entries) {}

    private static volatile GuideIndex cachedIndex;
    private static volatile Map<String, Map<String, String>> cachedLangByNamespace;

    private ModpackGuidebookBridge() {
    }

    /** Clears lazy caches (primarily for unit tests). */
    public static void clearCacheForTest() {
        cachedIndex = null;
        cachedLangByNamespace = null;
    }

    /** Lists discovered modpack guidebooks installed on the server. */
    public static String listBooks(int maxBooks) {
        GuideIndex index = getOrBuildIndex();
        if (index.books().isEmpty()) {
            return "当前环境未探测到已加载的模组指导书（Modonomicon / Patchouli / GuideME）。";
        }
        int limit = Math.max(1, maxBooks);
        StringBuilder sb = new StringBuilder("【已探测模组指导书 (")
                .append(index.books().size()).append(" 本)】\n");
        int shown = 0;
        for (GuideBookSummary book : index.books()) {
            if (shown++ >= limit) break;
            sb.append("- `").append(book.id()).append("` [").append(book.format()).append("] ")
                    .append(book.title()).append("（条目 ").append(book.entryCount()).append("）\n");
        }
        if (index.books().size() > limit) {
            sb.append("...(另有 ").append(index.books().size() - limit).append(" 本，可用 `lookup(\"guide\", \"关键词\")` 直接检索内容)");
        }
        return sb.toString().stripTrailing();
    }

    /** Searches installed mod guidebooks and returns concise matching excerpts. */
    public static String searchAndRead(String query, int maxChars) {
        String clean = query == null ? "" : query.strip();
        if (clean.isEmpty()) {
            return listBooks(15);
        }
        GuideIndex index = getOrBuildIndex();
        if (index.entries().isEmpty()) {
            return "";
        }
        List<String> tokens = tokenizeQuery(clean);
        if (tokens.isEmpty()) {
            return "";
        }
        String lowerFull = clean.toLowerCase(Locale.ROOT);

        record ScoredEntry(GuideEntry entry, int score) {}
        List<ScoredEntry> hits = new ArrayList<>();
        for (GuideEntry entry : index.entries()) {
            int score = scoreEntry(entry, lowerFull, tokens);
            if (score > 0) {
                hits.add(new ScoredEntry(entry, score));
            }
        }
        if (hits.isEmpty()) {
            return "";
        }
        hits.sort((a, b) -> Integer.compare(b.score(), a.score()));

        int budget = Math.max(400, maxChars);
        StringBuilder sb = new StringBuilder("【模组指导书检索: ").append(clean).append("】\n");
        int shown = 0;
        for (ScoredEntry hit : hits) {
            if (shown >= 3 || sb.length() >= budget - 80) break;
            GuideEntry e = hit.entry();
            StringBuilder block = new StringBuilder();
            block.append("### [").append(e.modId()).append(" / ").append(e.bookTitle()).append("] ")
                    .append(e.title());
            if (!e.category().isBlank()) {
                block.append(" (").append(e.category()).append(')');
            }
            block.append('\n');
            if (!e.body().isBlank()) {
                String snippet = extractRelevantSnippet(e.body(), tokens, 520);
                block.append(snippet).append('\n');
            }
            if (!e.recipes().isEmpty()) {
                block.append("关联配方/物品: ").append(String.join(", ", e.recipes())).append('\n');
            }
            block.append('\n');
            if (shown > 0 && sb.length() + block.length() > budget) {
                break;
            }
            sb.append(block);
            shown++;
        }
        String out = sb.toString().stripTrailing();
        return out.length() <= budget ? out : out.substring(0, budget - 16) + "...(指导书片段已截断)";
    }

    /** Strips Patchouli markup codes (e.g. {@code $(br)}, {@code $(li)}, {@code $(item)}, {@code $(l:...)}) cleanly. */
    public static String stripPatchouliMarkup(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw
                .replace("$(br2)", "\n\n")
                .replace("$(br)", "\n")
                .replace("$(li)", "\n- ")
                .replace("$()", "");
        s = PATCHOULI_TOKEN_PATTERN.matcher(s).replaceAll("");
        s = s.replaceAll("\\n{3,}", "\n\n").replaceAll("[ \\t]{2,}", " ");
        return s.strip();
    }

    /** Cleans GuideME / AE2 Markdown guide pages into plain compact text preserving recipe/item links. */
    public static String cleanGuideMarkdown(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = YAML_FRONTMATTER_PATTERN.matcher(raw).replaceFirst("");
        s = replaceTagIds(GUIDE_RECIPE_TAG_PATTERN, s, "[配方:", "]");
        s = replaceTagIds(GUIDE_ITEM_LINK_PATTERN, s, "[物品:", "]");
        s = GUIDE_TAG_PATTERN.matcher(s).replaceAll(" ");
        s = s.replaceAll("\\n{3,}", "\n\n").replaceAll("[ \\t]{2,}", " ");
        return s.strip();
    }

    /** Extracts a normalized title and page body from a single Patchouli entry JSON object. */
    public static GuideEntry parsePatchouliEntryJson(
            String modId,
            String bookId,
            String bookTitle,
            String entryId,
            String jsonText,
            Map<String, String> langMap) {
        if (jsonText == null || jsonText.isBlank()) return null;
        try {
            JsonObject obj = GSON.fromJson(jsonText, JsonObject.class);
            if (obj == null) return null;
            String rawName = getString(obj, "name");
            String title = translateKey(rawName.isBlank() ? entryId : rawName, langMap);
            String rawCat = getString(obj, "category");
            String category = stripNamespacePrefix(translateKey(rawCat, langMap));

            StringBuilder body = new StringBuilder();
            List<String> recipes = new ArrayList<>();
            JsonArray pages = obj.has("pages") && obj.get("pages").isJsonArray()
                    ? obj.getAsJsonArray("pages") : null;
            if (pages != null) {
                for (JsonElement elem : pages) {
                    if (elem == null) continue;
                    if (elem.isJsonPrimitive()) {
                        String txt = stripPatchouliMarkup(translateKey(elem.getAsString(), langMap));
                        if (!txt.isBlank()) body.append(txt).append("\n");
                        continue;
                    }
                    if (!elem.isJsonObject()) continue;
                    JsonObject page = elem.getAsJsonObject();
                    String pageTitle = translateKey(getString(page, "title"), langMap);
                    if (!pageTitle.isBlank()) {
                        body.append("**").append(stripPatchouliMarkup(pageTitle)).append("**: ");
                    }
                    String pageText = translateKey(getString(page, "text"), langMap);
                    if (!pageText.isBlank()) {
                        body.append(stripPatchouliMarkup(pageText)).append('\n');
                    }
                    collectRecipeHint(page, "recipe", recipes);
                    collectRecipeHint(page, "recipe2", recipes);
                    collectRecipeHint(page, "item", recipes);
                }
            }
            String finalBody = capLength(body.toString().strip(), MAX_BODY_CHARS_PER_ENTRY);
            return new GuideEntry(
                    modId, bookId, bookTitle, "patchouli",
                    category, entryId, title, finalBody, List.copyOf(recipes));
        } catch (RuntimeException error) {
            LOG.warn("[AMCP] failed parsing Patchouli entry {}:{}: {}", bookId, entryId, error.toString());
            return null;
        }
    }

    private static GuideIndex getOrBuildIndex() {
        GuideIndex existing = cachedIndex;
        if (existing != null) return existing;
        synchronized (ModpackGuidebookBridge.class) {
            if (cachedIndex != null) return cachedIndex;
            cachedIndex = buildIndexSafely();
            return cachedIndex;
        }
    }

    private static GuideIndex buildIndexSafely() {
        List<GuideBookSummary> books = new ArrayList<>();
        List<GuideEntry> entries = new ArrayList<>();
        Map<String, Map<String, String>> langs = getOrLoadLangMaps();

        collectModonomiconBooks(books, entries, langs);
        collectModFileGuideBooks(books, entries, langs);

        books.sort(Comparator.comparing(GuideBookSummary::modId).thenComparing(GuideBookSummary::id));
        if (!books.isEmpty()) {
            LOG.info("[AMCP] ModpackGuidebookBridge indexed {} books / {} entries (server-side)",
                    books.size(), entries.size());
        }
        return new GuideIndex(List.copyOf(books), List.copyOf(entries));
    }

    /** Reads Modonomicon books from server-side {@code BookDataManager.get().getBooks()} via reflection. */
    private static void collectModonomiconBooks(
            List<GuideBookSummary> books,
            List<GuideEntry> entries,
            Map<String, Map<String, String>> langs) {
        try {
            Class<?> mgrClass = Class.forName("com.klikli_dev.modonomicon.data.BookDataManager");
            Object mgr = mgrClass.getMethod("get").invoke(null);
            if (mgr == null) return;
            Object rawMap = mgrClass.getMethod("getBooks").invoke(mgr);
            if (!(rawMap instanceof Map<?, ?> bookMap) || bookMap.isEmpty()) return;

            for (Map.Entry<?, ?> pair : bookMap.entrySet()) {
                if (entries.size() >= MAX_INDEXED_ENTRIES) break;
                String bookId = String.valueOf(pair.getKey());
                Object book = pair.getValue();
                if (book == null) continue;
                String modId = bookId.contains(":") ? bookId.substring(0, bookId.indexOf(':')) : "modonomicon";
                Map<String, String> lang = mergeNamespaceLang(langs, modId);
                String rawBookName = invokeString(book, "getName");
                String bookTitle = translateKey(rawBookName.isBlank() ? bookId : rawBookName, lang);

                Map<String, String> catNames = new HashMap<>();
                Object rawCats = invokeAny(book, "getCategories");
                if (rawCats instanceof Map<?, ?> catMap) {
                    for (Map.Entry<?, ?> ce : catMap.entrySet()) {
                        String cName = invokeString(ce.getValue(), "getName");
                        catNames.put(String.valueOf(ce.getKey()), translateKey(cName, lang));
                    }
                }

                int count = 0;
                Object rawEntries = invokeAny(book, "getEntries");
                if (rawEntries instanceof Map<?, ?> entryMap) {
                    for (Map.Entry<?, ?> ee : entryMap.entrySet()) {
                        if (entries.size() >= MAX_INDEXED_ENTRIES) break;
                        Object entryObj = ee.getValue();
                        if (entryObj == null) continue;
                        String entryId = String.valueOf(ee.getKey());
                        String eName = translateKey(invokeString(entryObj, "getName"), lang);
                        String eDesc = translateKey(invokeString(entryObj, "getDescription"), lang);
                        String catId = String.valueOf(invokeAny(entryObj, "getCategoryId"));
                        String catTitle = catNames.getOrDefault(catId, stripNamespacePrefix(catId));

                        StringBuilder body = new StringBuilder();
                        if (!eDesc.isBlank()) body.append(eDesc).append('\n');
                        List<String> recipes = new ArrayList<>();

                        Object pagesObj = invokeAny(entryObj, "getPages");
                        if (pagesObj instanceof Collection<?> pages) {
                            for (Object page : pages) {
                                if (page == null) continue;
                                String pTitle = extractHolderOrString(invokeAny(page, "getTitle"), lang);
                                String pText = extractHolderOrString(invokeAny(page, "getText"), lang);
                                if (!pTitle.isBlank()) body.append("**").append(pTitle).append("**: ");
                                if (!pText.isBlank()) body.append(pText).append('\n');
                                addNonBlankId(invokeAny(page, "getRecipeId1"), recipes);
                                addNonBlankId(invokeAny(page, "getRecipeId2"), recipes);
                            }
                        }
                        entries.add(new GuideEntry(
                                modId, bookId, bookTitle, "modonomicon",
                                catTitle, entryId, eName.isBlank() ? entryId : eName,
                                capLength(body.toString().strip(), MAX_BODY_CHARS_PER_ENTRY),
                                List.copyOf(recipes)));
                        count++;
                    }
                }
                books.add(new GuideBookSummary(bookId, modId, bookTitle, "modonomicon", count));
            }
        } catch (ClassNotFoundException notInstalled) {
            LOG.info("[AMCP] Modonomicon not present: {}", notInstalled.toString());
        } catch (Throwable err) {
            LOG.warn("[AMCP] Modonomicon scan skipped: {}", err.toString());
        }
    }

    /** Scans mod files purely via NeoForge {@link ModList} NIO paths for Patchouli and GuideME books. */
    private static void collectModFileGuideBooks(
            List<GuideBookSummary> books,
            List<GuideEntry> entries,
            Map<String, Map<String, String>> langs) {
        ModList modList;
        try {
            modList = ModList.get();
        } catch (Throwable err) {
            LOG.warn("[AMCP] ModList unavailable in guidebook scan: {}", err.toString());
            return;
        }
        if (modList == null) return;

        Set<String> seenBooks = new LinkedHashSet<>();
        for (GuideBookSummary existing : books) {
            seenBooks.add(existing.id());
        }

        for (IModFileInfo fileInfo : modList.getModFiles()) {
            if (entries.size() >= MAX_INDEXED_ENTRIES) break;
            if (fileInfo == null || fileInfo.getFile() == null) continue;
            var modFile = fileInfo.getFile();

            for (String rootKind : List.of("assets", "data")) {
                Path rootPath = modFile.findResource(rootKind);
                if (rootPath == null || !Files.isDirectory(rootPath)) continue;
                try (Stream<Path> nsStream = Files.list(rootPath)) {
                    for (Path nsDir : nsStream.toList()) {
                        if (!Files.isDirectory(nsDir)) continue;
                        String ns = nsDir.getFileName().toString();
                        Map<String, String> lang = mergeNamespaceLang(langs, ns);

                        Path patchouliRoot = nsDir.resolve("patchouli_books");
                        if (Files.isDirectory(patchouliRoot)) {
                            scanPatchouliBooksDir(ns, patchouliRoot, lang, seenBooks, books, entries);
                        }
                        if ("assets".equals(rootKind)) {
                            for (String mdFolder : List.of("ae2guide", "guides")) {
                                Path guideDir = nsDir.resolve(mdFolder);
                                if (Files.isDirectory(guideDir)) {
                                    scanMarkdownGuideDir(ns, mdFolder, guideDir, seenBooks, books, entries);
                                }
                            }
                        }
                    }
                } catch (IOException error) {
                    LOG.warn("[AMCP] guidebook dir list failed under {}: {}", rootPath, error.toString());
                }
            }
        }
    }

    private static void scanPatchouliBooksDir(
            String modId,
            Path patchouliRoot,
            Map<String, String> lang,
            Set<String> seenBooks,
            List<GuideBookSummary> books,
            List<GuideEntry> entries) {
        try (Stream<Path> bookDirs = Files.list(patchouliRoot)) {
            for (Path bookDir : bookDirs.toList()) {
                if (!Files.isDirectory(bookDir) || entries.size() >= MAX_INDEXED_ENTRIES) continue;
                String bookSlug = bookDir.getFileName().toString();
                String bookId = modId + ":" + bookSlug;
                if (!seenBooks.add(bookId)) continue;

                String bookTitle = bookSlug;
                Path bookJson = bookDir.resolve("book.json");
                if (Files.isRegularFile(bookJson)) {
                    try {
                        JsonObject bj = GSON.fromJson(Files.readString(bookJson, StandardCharsets.UTF_8), JsonObject.class);
                        String rawName = getString(bj, "name");
                        if (!rawName.isBlank()) bookTitle = translateKey(rawName, lang);
                    } catch (IOException | RuntimeException error) {
                        LOG.warn("[AMCP] failed reading {}: {}", bookJson, error.toString());
                    }
                }

                Path langDir = bookDir.resolve("zh_cn");
                if (!Files.isDirectory(langDir.resolve("entries"))) {
                    langDir = bookDir.resolve("en_us");
                }
                Path entriesDir = langDir.resolve("entries");
                if (!Files.isDirectory(entriesDir)) continue;

                int count = 0;
                try (Stream<Path> files = Files.walk(entriesDir)) {
                    for (Path file : files.toList()) {
                        if (entries.size() >= MAX_INDEXED_ENTRIES) break;
                        if (!Files.isRegularFile(file) || !file.getFileName().toString().endsWith(".json")) continue;
                        String relId = entriesDir.relativize(file).toString().replace('\\', '/');
                        String jsonText = Files.readString(file, StandardCharsets.UTF_8);
                        GuideEntry entry = parsePatchouliEntryJson(modId, bookId, bookTitle, relId, jsonText, lang);
                        if (entry != null) {
                            entries.add(entry);
                            count++;
                        }
                    }
                }
                if (count > 0) {
                    books.add(new GuideBookSummary(bookId, modId, bookTitle, "patchouli", count));
                }
            }
        } catch (IOException error) {
            LOG.warn("[AMCP] Patchouli book scan failed for {}: {}", modId, error.toString());
        }
    }

    private static void scanMarkdownGuideDir(
            String modId,
            String folderName,
            Path guideDir,
            Set<String> seenBooks,
            List<GuideBookSummary> books,
            List<GuideEntry> entries) {
        String bookId = modId + ":" + folderName;
        if (!seenBooks.add(bookId)) return;

        Path zhDir = guideDir.resolve("_zh_cn");
        boolean hasZh = Files.isDirectory(zhDir);
        int count = 0;
        try (Stream<Path> files = Files.walk(guideDir)) {
            for (Path file : files.toList()) {
                if (entries.size() >= MAX_INDEXED_ENTRIES) break;
                if (!Files.isRegularFile(file) || !file.getFileName().toString().endsWith(".md")) continue;
                String rel = guideDir.relativize(file).toString().replace('\\', '/');
                // Skip non-Chinese/non-English localized subtrees like _de_de/, _ja_jp/, keeping default or _zh_cn.
                if (rel.startsWith("_") && !rel.startsWith("_zh_cn/") && !rel.startsWith("_en_us/")) continue;
                if (hasZh && !rel.startsWith("_")) continue;

                String raw = Files.readString(file, StandardCharsets.UTF_8);
                String title = extractMarkdownTitle(raw, rel);
                String body = capLength(cleanGuideMarkdown(raw), MAX_BODY_CHARS_PER_ENTRY);
                String category = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/')) : "";
                List<String> linked = new ArrayList<>();
                collectPatternIds(GUIDE_RECIPE_TAG_PATTERN, raw, linked);
                collectPatternIds(GUIDE_ITEM_LINK_PATTERN, raw, linked);

                entries.add(new GuideEntry(
                        modId, bookId, modId + " Guide", "guideme",
                        category, rel, title, body, List.copyOf(linked)));
                count++;
            }
        } catch (IOException error) {
            LOG.warn("[AMCP] Markdown guide scan failed for {}: {}", bookId, error.toString());
        }
        if (count > 0) {
            books.add(new GuideBookSummary(bookId, modId, modId + " Guide", "guideme", count));
        }
    }

    private static Map<String, Map<String, String>> getOrLoadLangMaps() {
        Map<String, Map<String, String>> existing = cachedLangByNamespace;
        if (existing != null) return existing;
        Map<String, Map<String, String>> result = new HashMap<>();
        ModList modList;
        try {
            modList = ModList.get();
        } catch (Throwable err) {
            LOG.warn("[AMCP] ModList unavailable for lang scan: {}", err.toString());
            cachedLangByNamespace = result;
            return result;
        }
        if (modList == null) {
            cachedLangByNamespace = result;
            return result;
        }
        for (IModFileInfo fileInfo : modList.getModFiles()) {
            if (fileInfo == null || fileInfo.getFile() == null) continue;
            Path assetsRoot = fileInfo.getFile().findResource("assets");
            if (assetsRoot == null || !Files.isDirectory(assetsRoot)) continue;
            try (Stream<Path> nsDirs = Files.list(assetsRoot)) {
                for (Path nsDir : nsDirs.toList()) {
                    if (!Files.isDirectory(nsDir)) continue;
                    String ns = nsDir.getFileName().toString();
                    Map<String, String> merged = result.computeIfAbsent(ns, k -> new HashMap<>());
                    loadLangJsonInto(nsDir.resolve("lang/en_us.json"), merged);
                    loadLangJsonInto(nsDir.resolve("lang/zh_cn.json"), merged);
                }
            } catch (IOException error) {
                LOG.warn("[AMCP] lang scan failed in {}: {}", assetsRoot, error.toString());
            }
        }
        cachedLangByNamespace = result;
        return result;
    }

    private static void loadLangJsonInto(Path langFile, Map<String, String> out) {
        if (!Files.isRegularFile(langFile)) return;
        try {
            String json = Files.readString(langFile, StandardCharsets.UTF_8);
            JsonObject obj = GSON.fromJson(json, JsonObject.class);
            if (obj == null) return;
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (entry.getValue() != null && entry.getValue().isJsonPrimitive()) {
                    out.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        } catch (IOException | RuntimeException error) {
            LOG.warn("[AMCP] skipping invalid lang file {}: {}", langFile, error.toString());
        }
    }

    private static Map<String, String> mergeNamespaceLang(
            Map<String, Map<String, String>> langs, String ns) {
        Map<String, String> out = langs.get(ns);
        return out == null ? Map.of() : out;
    }

    private static String translateKey(String raw, Map<String, String> langMap) {
        if (raw == null || raw.isBlank()) return "";
        if (langMap != null && langMap.containsKey(raw)) {
            return langMap.get(raw);
        }
        return raw;
    }

    /** Visibility-safe holder extraction: resolves lang keys on server without loading client I18n classes (BUG-12). */
    static String extractHolderOrString(Object obj, Map<String, String> langMap) {
        if (obj == null) return "";
        if (obj instanceof String s) return stripPatchouliMarkup(translateKey(s, langMap));
        if (obj instanceof net.minecraft.network.chat.Component comp) {
            return stripPatchouliMarkup(translateKey(comp.getString(), langMap));
        }
        String key = invokeString(obj, "getKey");
        if (!key.isBlank()) {
            return stripPatchouliMarkup(translateKey(key, langMap));
        }
        if (Boolean.TRUE.equals(invokeAny(obj, "hasComponent"))) {
            Object compObj = invokeAny(obj, "getComponent");
            if (compObj instanceof net.minecraft.network.chat.Component comp) {
                return stripPatchouliMarkup(translateKey(comp.getString(), langMap));
            }
        }
        String rawField = readStringField(obj, "string");
        if (!rawField.isBlank()) {
            return stripPatchouliMarkup(translateKey(rawField, langMap));
        }
        if (isDedicatedServerEnvironment()) {
            return "";
        }
        String str = invokeString(obj, "getString");
        return stripPatchouliMarkup(translateKey(str, langMap));
    }

    private static boolean isDedicatedServerEnvironment() {
        try {
            return net.neoforged.fml.loading.FMLEnvironment.dist != null
                    && net.neoforged.fml.loading.FMLEnvironment.dist.isDedicatedServer();
        } catch (LinkageError | RuntimeException err) {
            LOG.debug("[AMCP] FMLEnvironment unavailable in guidebook check: {}", err.toString());
            return false;
        }
    }

    private static String readStringField(Object target, String fieldName) {
        for (Class<?> cls = target.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
            try {
                java.lang.reflect.Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object val = f.get(target);
                if (val instanceof String s) return s;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Keep walking hierarchy cleanly.
            }
        }
        return "";
    }

    private static Object invokeAny(Object target, String methodName) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    private static String invokeString(Object target, String methodName) {
        Object res = invokeAny(target, methodName);
        return res == null ? "" : String.valueOf(res);
    }

    private static void addNonBlankId(Object idObj, List<String> out) {
        if (idObj == null) return;
        String s = String.valueOf(idObj).strip();
        if (!s.isBlank() && out.size() < 6 && !out.contains(s)) {
            out.add(s);
        }
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return "";
        return obj.get(key).getAsString();
    }

    private static void collectRecipeHint(JsonObject obj, String field, List<String> out) {
        String v = getString(obj, field);
        if (!v.isBlank() && out.size() < 6 && !out.contains(v)) {
            out.add(v);
        }
    }

    private static void collectPatternIds(Pattern pattern, String raw, List<String> out) {
        Matcher m = pattern.matcher(raw);
        while (m.find() && out.size() < 6) {
            String id = m.group(1);
            if (!id.isBlank() && !out.contains(id)) {
                out.add(id);
            }
        }
    }

    private static String replaceTagIds(Pattern pattern, String input, String prefix, String suffix) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(prefix + m.group(1) + suffix));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String extractMarkdownTitle(String raw, String fallbackRelPath) {
        Matcher m = YAML_TITLE_PATTERN.matcher(raw);
        if (m.find()) {
            return m.group(1).strip();
        }
        String file = fallbackRelPath.contains("/")
                ? fallbackRelPath.substring(fallbackRelPath.lastIndexOf('/') + 1)
                : fallbackRelPath;
        return file.endsWith(".md") ? file.substring(0, file.length() - 3) : file;
    }

    private static String stripNamespacePrefix(String raw) {
        if (raw == null) return "";
        int idx = raw.indexOf(':');
        return idx >= 0 && idx + 1 < raw.length() ? raw.substring(idx + 1) : raw;
    }

    private static List<String> tokenizeQuery(String query) {
        String lower = query.toLowerCase(Locale.ROOT).replace(':', ' ').replace('_', ' ');
        List<String> out = new ArrayList<>();
        for (String part : lower.split("\\s+")) {
            if (!part.isBlank() && part.length() >= 2) {
                out.add(part);
            }
        }
        if (out.isEmpty() && !query.isBlank()) {
            out.add(query.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static int scoreEntry(GuideEntry e, String fullLower, List<String> tokens) {
        String modLower = e.modId().toLowerCase(Locale.ROOT);
        String bookLower = e.bookTitle().toLowerCase(Locale.ROOT);
        String titleLower = e.title().toLowerCase(Locale.ROOT);
        String catLower = e.category().toLowerCase(Locale.ROOT);
        String idLower = e.entryId().toLowerCase(Locale.ROOT);
        String bodyLower = e.body().toLowerCase(Locale.ROOT);
        int score = 0;
        if (titleLower.equals(fullLower) || idLower.contains(fullLower)) score += 35;
        for (String t : tokens) {
            int tokenHits = 0;
            if (modLower.equals(t) || modLower.contains(t)) tokenHits += 10;
            if (titleLower.contains(t)) tokenHits += 20;
            if (catLower.contains(t) || bookLower.contains(t)) tokenHits += 6;
            if (idLower.contains(t)) tokenHits += 8;
            if (bodyLower.contains(t)) tokenHits += 5;
            if (tokenHits == 0 && tokens.size() > 1) {
                score -= 3;
            } else {
                score += tokenHits;
            }
        }
        return score;
    }

    private static String extractRelevantSnippet(String body, List<String> tokens, int maxChars) {
        if (body.length() <= maxChars) return body;
        String lower = body.toLowerCase(Locale.ROOT);
        int bestIdx = 0;
        for (String t : tokens) {
            int idx = lower.indexOf(t);
            if (idx >= 0) {
                bestIdx = Math.max(0, idx - 80);
                break;
            }
        }
        int end = Math.min(body.length(), bestIdx + maxChars);
        String slice = body.substring(bestIdx, end).strip();
        if (bestIdx > 0) slice = "..." + slice;
        if (end < body.length()) slice = slice + "...";
        return slice;
    }

    private static String capLength(String s, int max) {
        if (s == null || s.length() <= max) return s == null ? "" : s;
        return s.substring(0, max - 3) + "...";
    }
}
