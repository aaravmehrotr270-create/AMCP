package io.github.amcp.build;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.player2.playerengine.automaton.api.schematic.IStaticSchematic;
import com.player2.playerengine.automaton.utils.schematic.SchematicSystem;
import io.github.amcp.AMCP;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Online schematic retrieval backed by multiple community schematic archives:
 * <ul>
 *   <li>MineMev federated index (aggregates MineMev, RedenMC, Choculaterie, MCodex)</li>
 *   <li>Choculaterie LitematicDownloader FallbackModAPI</li>
 *   <li>Curated GitHub Litematica community archives</li>
 * </ul>
 * Downloads are cached locally under &lt;gameDir&gt;/amcp/schematics/online/.
 */
public final class OnlineSchematicSource implements SchematicSource {
    private static final String PRIMARY_API = "https://www.minemev.com/api";
    private static final String FALLBACK_API = "https://api.choculaterie.com/api/FallbackModAPI";
    private static final String GITHUB_RAW_A = "https://raw.githubusercontent.com/IfNullThenVoid/minecraft-litematica-schematics/main/";
    private static final String GITHUB_RAW_B = "https://raw.githubusercontent.com/zephiowl/litematica-schematics/main/";
    private static final String USER_AGENT = "LitematicDownloader/1.0 AMCP/1.0";
    private static final int MAX_DIM = 64;
    private static final int MAX_BLOCKS = 12_000;
    private static final long MAX_DOWNLOAD_BYTES = 524_288L;
    private static final long SEARCH_BUDGET_MS = 10_000L;

    private record GithubEntry(String stem, String title, String url, String keywords) {
    }

    private static final List<GithubEntry> GITHUB_CATALOG = List.of(
            new GithubEntry("gh_small_hut", "Small Survival Hut 小型生存木屋", GITHUB_RAW_A + "small-hut-1.litematic",
                    "house small hut starter shelter cottage 小屋 房子 棚 庇护 木屋 简单"),
            new GithubEntry("gh_japanese_house_small", "Japanese Boat House Small 日式小船屋", GITHUB_RAW_A + "japanese-house-boat-small.litematic",
                    "house japanese boat cabin cottage small 日式 小屋 木屋 船屋"),
            new GithubEntry("gh_japanese_house_large", "Japanese Boat House Large 日式大船屋", GITHUB_RAW_A + "japanese-house-boat-large.litematic",
                    "house japanese boat villa mansion 日式 别墅 大房 建筑"),
            new GithubEntry("gh_large_survival_house", "Large Survival House 大型生存木屋", GITHUB_RAW_B + "Survival/Houses/Large%20Survival%20House.litematic",
                    "house survival large villa mansion cottage 房子 木屋 别墅 大房 生存"),
            new GithubEntry("gh_villager_breeder_house", "Aesthetic Villager House 温馨村舍小屋", GITHUB_RAW_A + "Villager%20Breeder%20House_By%20aJack_Aesthetic%20Farm.litematic",
                    "house villager aesthetic 小屋 房子 村民 建筑"),
            new GithubEntry("gh_haunted_house", "Gothic Haunted House 哥特风古堡小屋", GITHUB_RAW_A + "haunted-house.litematic",
                    "house haunted medieval gothic mansion 房子 别墅 中世纪 城堡"),
            new GithubEntry("gh_gazebo_and_bed", "Gazebo and Bed 休闲床亭小屋", GITHUB_RAW_A + "gazebo-and-bed.litematic",
                    "gazebo house bed shelter small hut 亭 凉亭 小屋 休息"),
            new GithubEntry("gh_marble_gazebo", "Marble Gazebo 大理石凉亭", GITHUB_RAW_A + "marble-gazebo.litematic",
                    "gazebo pavilion decoration 亭 凉亭 大理石"),
            new GithubEntry("gh_fort_watchtower", "Fort Watchtower 堡垒哨塔", GITHUB_RAW_A + "fort-watchtower.litematic",
                    "tower watchtower fort castle 塔 哨塔 瞭望塔 城堡"),
            new GithubEntry("gh_japanese_lighthouse", "Japanese Lighthouse 日式灯塔", GITHUB_RAW_A + "japanese-lighthouse.litematic",
                    "tower lighthouse japanese watchtower 灯塔 塔 日式"),
            new GithubEntry("gh_creeper_tower", "Tall Stone Tower 石质高塔", GITHUB_RAW_A + "creeper-tower.litematic",
                    "tower watchtower 塔 哨塔"),
            new GithubEntry("gh_castle_tower_basin", "Castle Tower 城堡高塔", GITHUB_RAW_A + "castle-tower-basin.litematic",
                    "castle tower medieval 城堡 塔 中世纪"),
            new GithubEntry("gh_nether_bridge", "Nether Bridge 桥梁", GITHUB_RAW_A + "nether-bridge.litematic",
                    "bridge 桥 木桥"),
            new GithubEntry("gh_archway_with_pool", "Archway With Pool 景观拱桥水池", GITHUB_RAW_A + "archway-with-pool.litematic",
                    "archway garden bridge 拱门 亭 桥"),
            new GithubEntry("gh_windmill", "Medieval Windmill 中世纪风车", GITHUB_RAW_A + "abfielder/Windmill.litematic",
                    "windmill farm medieval 风车 农场 中世纪"),
            new GithubEntry("gh_kiosk", "Small Kiosk 精致小亭", GITHUB_RAW_A + "kiosk.litematic",
                    "kiosk hut small booth 亭 小屋"),
            new GithubEntry("gh_four_kiosk_building", "Four Kiosk Courtyard 四亭庭院建筑", GITHUB_RAW_A + "four-kiosk-building.litematic",
                    "building house kiosk villa 小屋 房子 建筑"),
            new GithubEntry("gh_trade_hall", "Trade Hall 交易大厅", GITHUB_RAW_A + "trade-hall.litematic",
                    "hall trade storage house 大厅 仓库")
    );

    private final Path cacheDir;
    private final BooleanSupplier enabledSupplier;
    private final HttpClient http;
    private final Set<String> failedRemoteTargets = java.util.Collections.synchronizedSet(new LinkedHashSet<>());

    public OnlineSchematicSource(Path cacheDir) {
        this(cacheDir, () -> Boolean.parseBoolean(System.getProperty("amcp.onlineSchematics", "true")));
    }

    public OnlineSchematicSource(Path cacheDir, BooleanSupplier enabledSupplier) {
        this.cacheDir = cacheDir;
        this.enabledSupplier = enabledSupplier == null ? () -> true : enabledSupplier;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * Source-chain lookup for exact build resolution: matches cached online
     * schematics by id/stem first, and only hits remote APIs when explicitly
     * prefixed with "online:". Interactive discovery uses {@link #searchOnline(String, int)}.
     */
    @Override
    public List<SchematicCandidate> search(String query, int limit) {
        if (limit <= 0) return List.of();
        String raw = query == null ? "" : query.strip();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("procedural:") || lower.startsWith("local:")) {
            return List.of();
        }
        boolean explicitOnline = lower.startsWith("online:");
        String needle = explicitOnline ? raw.substring("online:".length()).strip() : raw;
        List<SchematicCandidate> cachedExact = searchCached(needle, limit, true);
        if (!cachedExact.isEmpty() || !explicitOnline) {
            return cachedExact;
        }
        return searchOnline(needle, limit);
    }

    /** Queries multiple remote schematic archives, downloads valid schematics, and caches them locally. */
    public List<SchematicCandidate> searchOnline(String query, int limit) {
        if (limit <= 0) return List.of();
        List<SchematicCandidate> out = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        for (SchematicCandidate c : searchCached(query, limit, false)) {
            if (seenIds.add(c.id())) out.add(c);
        }
        if (out.size() >= limit || !enabledSupplier.getAsBoolean() || cacheDir == null) {
            return out;
        }
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(SEARCH_BUDGET_MS);
        List<String> terms = translateKeywords(query);
        int apiLimit = limit > 2 ? limit - 1 : limit;
        for (String term : terms) {
            if (out.size() >= apiLimit || System.nanoTime() >= deadlineNanos) break;
            for (String apiBase : new String[]{PRIMARY_API, FALLBACK_API}) {
                if (out.size() >= apiLimit || System.nanoTime() >= deadlineNanos) break;
                try {
                    fetchPostsFromApi(apiBase, query, term, apiLimit, seenIds, out, deadlineNanos);
                } catch (Exception error) {
                    AMCP.LOG.warn("[AMCP] online schematic search failed api={} term={}: {}",
                            apiBase, term, error.toString());
                }
            }
        }
        if (out.size() < limit && System.nanoTime() < deadlineNanos) {
            fetchFromGitHubCatalog(query, terms, limit, seenIds, out, deadlineNanos);
        }
        return out;
    }

    @Override
    public Optional<IStaticSchematic> load(SchematicCandidate candidate) {
        if (candidate == null || candidate.path() == null || !Files.isRegularFile(candidate.path())) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(candidate.path())) {
            return SchematicSystem.INSTANCE.getByFile(candidate.path().toFile())
                    .map(format -> {
                        try {
                            return format.parse(in);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] failed to load online cached schematic {}: {}",
                    candidate.path(), error.toString());
            return Optional.empty();
        }
    }

    /** Bilingual keyword translation: preserves exact architectural Chinese phrases and maps to English archives without bare tree/contraption hits. */
    public static List<String> translateKeywords(String query) {
        String cleaned = cleanBuildingPhrase(query);
        String lower = cleaned.toLowerCase(Locale.ROOT);
        Set<String> terms = new LinkedHashSet<>();
        if (containsChinese(cleaned) && cleaned.length() >= 2 && !"樱花".equals(cleaned)) {
            // Preserve specific Chinese building phrase first (e.g. "樱花小屋" -> RedenMC 生存樱花小屋).
            terms.add(cleaned);
        }
        if (lower.contains("樱花") || lower.contains("cherry")) {
            terms.add("樱花小屋");
            terms.add("cherry blossom");
        }
        if (lower.contains("海") || lower.contains("ocean") || lower.contains("水")) {
            terms.add("海洋小屋");
            terms.add("house");
        }
        if (lower.contains("日式") || lower.contains("和风") || lower.contains("japanese")) {
            terms.add("japanese house");
            terms.add("japanese");
        }
        if (lower.contains("火柴盒") || lower.contains("新手") || lower.contains("庇护")
                || lower.contains("棚")) {
            terms.add("starter house");
            terms.add("house");
        }
        if (lower.contains("木屋") || lower.contains("原木") || lower.contains("cabin")) {
            terms.add("wooden house");
            terms.add("小屋");
            terms.add("house");
        }
        if (lower.contains("小屋") || lower.contains("房子") || lower.contains("房屋")
                || lower.contains("生存屋") || lower.contains("家")
                || lower.contains("cottage") || lower.contains("house")) {
            terms.add("starter house");
            terms.add("house");
            terms.add("小屋");
        }
        if (lower.contains("别墅") || lower.contains("豪宅") || lower.contains("大房")
                || lower.contains("medieval") || lower.contains("tudor")
                || lower.contains("中世纪") || lower.contains("古风") || lower.contains("欧式")) {
            terms.add("medieval house");
            terms.add("house");
            terms.add("建筑");
        }
        if (lower.contains("塔") || lower.contains("瞭望") || lower.contains("哨塔")
                || lower.contains("灯塔") || lower.contains("tower")) {
            terms.add("tower");
            terms.add("watchtower");
        }
        if (lower.contains("桥") || lower.contains("bridge")) {
            terms.add("bridge");
        }
        if (lower.contains("仓库") || lower.contains("储物") || lower.contains("库房")
                || lower.contains("storage")) {
            terms.add("storage");
        }
        if (lower.contains("亭") || lower.contains("凉亭") || lower.contains("gazebo")) {
            terms.add("gazebo");
        }
        if (lower.contains("风车") || lower.contains("windmill")) {
            terms.add("windmill");
        }
        if (lower.contains("教堂") || lower.contains("church")) {
            terms.add("church");
        }
        if (lower.contains("城堡") || lower.contains("castle")) {
            terms.add("castle");
        }
        if (lower.contains("农") || lower.contains("麦") || lower.contains("farm")) {
            terms.add("farm");
        }
        if (lower.contains("类型") || lower.contains("哪些") || lower.contains("什么")
                || lower.contains("推荐") || lower.contains("好看") || lower.contains("漂亮")
                || lower.contains("在线") || lower.contains("投影") || lower.contains("建筑")) {
            terms.add("house");
            terms.add("starter house");
            terms.add("建筑");
        }
        String asciiOnly = cleaned.replaceAll("[^a-zA-Z0-9_\\- ]", " ").trim().replaceAll("\\s+", " ");
        if (!asciiOnly.isBlank() && asciiOnly.length() >= 3 && !"cherry".equalsIgnoreCase(asciiOnly)) {
            terms.add(asciiOnly.replace('_', ' '));
        }
        if (terms.isEmpty()) {
            terms.add("house");
            terms.add("starter house");
        }
        return new ArrayList<>(terms);
    }

    /** Strips conversational Chinese wrappers ("帮我建一座...在我脚下") down to the building phrase. */
    public static String cleanBuildingPhrase(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.toLowerCase(Locale.ROOT).startsWith("online:")) {
            s = s.substring("online:".length()).strip();
        }
        String[] noise = {
                "在我脚下", "在脚下", "在我面前", "在前面", "在旁边", "在这里", "在那",
                "帮我", "请", "我想", "我要", "能不能", "可以",
                "建一座", "建一个", "建一栋", "盖一座", "盖一个", "盖一栋", "造一座", "造一个",
                "找一个", "找个", "挑一个", "好看的", "好看点", "漂亮的", "的", "吧", "？", "?", "。"
        };
        for (String n : noise) {
            s = s.replace(n, " ");
        }
        s = s.replaceAll("\\s+", "").strip();
        // Also strip single leading verb if spaces stripped or still prefixed ("建小屋" -> "小屋")
        if ((s.startsWith("建") || s.startsWith("盖") || s.startsWith("造")) && s.length() > 2 && !s.startsWith("建筑")) {
            s = s.substring(1).strip();
        }
        return s;
    }

    private static boolean containsChinese(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.UnicodeScript.of(text.charAt(i)) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }

    /** Rejects redstone machines / tree farms / furnace arrays unless the query explicitly asked for them. */
    public static boolean isContraptionText(String text, String userQuery) {
        if (text == null || text.isBlank()) return false;
        String q = userQuery == null ? "" : userQuery.toLowerCase(Locale.ROOT);
        if (q.contains("红石") || q.contains("机器") || q.contains("树场") || q.contains("刷怪")
                || q.contains("熔炉组") || q.contains("盒仓") || q.contains("分类") || q.contains("全物品")
                || q.contains("redstone") || q.contains("farm") || q.contains("smelter") || q.contains("storage")) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String[] contraptionTerms = {
                "树场", "tree_farm", "tree-farm", "tree farm", "utf", "dulf", "leaf farm",
                "刷怪塔", "推怪塔", "猪人塔", "袭击塔", "凋零", "raid farm", "iron farm", "creeper farm", "mob farm",
                "熔炉组", "furnace_array", "furnace-array", "furnace array", "smelter",
                "盒仓", "box loader", "bulk_storage", "bulk-storage", "storage-tech", "storage-system", "全物品", "分类",
                "slimestone", "粘液石", "redstone-contraption", "数据包", "非原版", "打铁机", "刷石机", "刷沙机", "tnt版"
        };
        for (String term : contraptionTerms) {
            if (lower.contains(term)) return true;
        }
        return false;
    }

    private static boolean isPreferredBuildingPost(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("buildings") || lower.contains("建筑") || lower.contains("house")
                || lower.contains("小屋") || lower.contains("aesthetic") || lower.contains("castle")
                || lower.contains("bridge") || lower.contains("tower");
    }

    private List<SchematicCandidate> searchCached(String needle, int limit, boolean exactOnly) {
        List<SchematicCandidate> out = new ArrayList<>();
        if (cacheDir == null || !Files.isDirectory(cacheDir)) return out;
        String cleanNeedle = needle == null ? "" : needle.strip();
        if (cleanNeedle.toLowerCase(Locale.ROOT).startsWith("online:")) {
            cleanNeedle = cleanNeedle.substring("online:".length()).strip();
        }
        String lower = cleanNeedle.toLowerCase(Locale.ROOT);
        List<String> keywords = translateKeywords(cleanNeedle);
        try (var stream = Files.walk(cacheDir, 2)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> SchematicSystem.INSTANCE.getByFile(p.toFile()).isPresent())
                    .filter(p -> {
                        String fileName = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        String stem = stripExtension(fileName);
                        if (exactOnly) {
                            return !lower.isBlank() && (lower.equals(stem) || lower.equals(fileName)
                                    || ("online:" + stem).equals(lower));
                        }
                        String meta = readMetaText(p);
                        if (isContraptionText(stem + " " + meta, lower)) {
                            return false;
                        }
                        if (lower.isBlank()) return true;
                        if (stem.contains(lower) || fileName.contains(lower)) return true;
                        if (!meta.isEmpty() && meta.contains(lower)) return true;
                        for (String kw : keywords) {
                            String kwLower = kw.toLowerCase(Locale.ROOT);
                            if (kwLower.length() >= 2 && (stem.contains(kwLower) || (!meta.isEmpty() && meta.contains(kwLower)))) {
                                return true;
                            }
                            for (String token : kwLower.split("\\s+")) {
                                if (token.length() >= 3 && (stem.contains(token) || (!meta.isEmpty() && meta.contains(token)))) {
                                    return true;
                                }
                            }
                        }
                        return false;
                    })
                    .sorted()
                    .limit(Math.max(1, limit))
                    .forEach(p -> out.add(new SchematicCandidate(
                            "online:" + stripExtension(p.getFileName().toString()), "online", p)));
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] online schematic cache scan failed: {}", error.toString());
        }
        return out;
    }

    private void fetchPostsFromApi(String apiBase, String originalQuery, String term, int limit,
                                   Set<String> seenIds, List<SchematicCandidate> out,
                                   long deadlineNanos) throws Exception {
        if (System.nanoTime() >= deadlineNanos) return;
        String encoded = URLEncoder.encode(term, StandardCharsets.UTF_8);
        String suffix = apiBase.equals(FALLBACK_API)
                ? "/search?search=" + encoded + "&page=1"
                : "/search?search=" + encoded + "&page=1&pagesize=8";
        String body = fetchText(apiBase + suffix, deadlineNanos, 2_500);
        if (body == null || body.isBlank()) return;
        JsonElement parsed = JsonParser.parseString(body);
        if (!parsed.isJsonObject()) return;
        JsonArray posts = parsed.getAsJsonObject().getAsJsonArray("posts");
        if (posts == null) return;
        record ApiHit(String vendor, String uuid, String postName, String tagsText, boolean preferred) {
        }
        List<ApiHit> candidates = new ArrayList<>();
        for (JsonElement element : posts) {
            if (!element.isJsonObject()) continue;
            JsonObject post = element.getAsJsonObject();
            String[] vu = normalizeVendorAndUuid(stringField(post, "vendor"), stringField(post, "uuid"));
            String vendor = vu[0];
            String uuid = vu[1];
            String postName = stringField(post, "post_name");
            if (uuid.isBlank() || vendor.isBlank()) continue;
            StringBuilder tagSb = new StringBuilder();
            if (post.has("tags") && post.get("tags").isJsonArray()) {
                for (JsonElement t : post.getAsJsonArray("tags")) {
                    if (t.isJsonPrimitive()) tagSb.append(t.getAsString()).append(' ');
                }
            }
            String tagsText = tagSb.toString().strip();
            String combined = postName + " " + tagsText;
            if (isContraptionText(combined, originalQuery)) {
                continue;
            }
            candidates.add(new ApiHit(vendor, uuid, postName, tagsText, isPreferredBuildingPost(combined)));
        }
        candidates.sort((a, b) -> Boolean.compare(b.preferred(), a.preferred()));
        for (ApiHit hit : candidates) {
            if (out.size() >= limit || System.nanoTime() >= deadlineNanos) break;
            String key = apiBase + "|" + hit.vendor() + "|" + hit.uuid();
            if (failedRemoteTargets.contains(key)) continue;
            Optional<SchematicCandidate> candidate = downloadAndCachePost(
                    apiBase, hit.vendor(), hit.uuid(), hit.postName(), hit.tagsText(), deadlineNanos);
            if (candidate.isPresent()) {
                if (seenIds.add(candidate.get().id())) {
                    out.add(candidate.get());
                }
            } else if (System.nanoTime() < deadlineNanos) {
                rememberFailure(key);
            }
        }
    }

    private Optional<SchematicCandidate> downloadAndCachePost(String apiBase, String vendor, String uuid,
                                                             String postName, String tagsText, long deadlineNanos) {
        if (System.nanoTime() >= deadlineNanos) return Optional.empty();
        try {
            String filesUrl = apiBase + "/files/" + urlSegment(vendor) + "/" + urlSegment(uuid);
            String filesBody = fetchText(filesUrl, deadlineNanos, 2_500);
            if ((filesBody == null || filesBody.isBlank()) && !apiBase.equals(FALLBACK_API)) {
                filesBody = fetchText(FALLBACK_API + "/files/" + urlSegment(vendor) + "/" + urlSegment(uuid),
                        deadlineNanos, 2_500);
            }
            if (filesBody == null || filesBody.isBlank()) return Optional.empty();
            JsonArray arr = extractFileArray(JsonParser.parseString(filesBody));
            if (arr.isEmpty()) return Optional.empty();
            for (JsonElement element : arr) {
                if (!element.isJsonObject()) continue;
                JsonObject fileObj = element.getAsJsonObject();
                String fileUrl = stringField(fileObj, "file");
                String fileName = stringField(fileObj, "default_file_name");
                long reportedSize = fileObj.has("file_size") && !fileObj.get("file_size").isJsonNull()
                        ? fileObj.get("file_size").getAsLong() : 0L;
                if (fileUrl.isBlank() || reportedSize > MAX_DOWNLOAD_BYTES) continue;
                String ext = extensionOf(fileName.isBlank() ? fileUrl : fileName);
                if (!"litematic".equals(ext) && !"schem".equals(ext) && !"nbt".equals(ext)) {
                    continue;
                }
                String safeStem = buildSafeStem(vendor, uuid, postName, fileName);
                String title = postName.isBlank() ? stripExtension(fileName) : postName;
                Optional<SchematicCandidate> cached = downloadValidateAndCache(
                        safeStem, ext, fileUrl, title,
                        postName + " " + fileName + " " + tagsText + " " + vendor);
                if (cached.isPresent()) {
                    return cached;
                }
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] online schematic download failed vendor={} uuid={}: {}",
                    vendor, uuid, error.toString());
        }
        return Optional.empty();
    }

    private void fetchFromGitHubCatalog(String query, List<String> terms, int limit,
                                        Set<String> seenIds, List<SchematicCandidate> out,
                                        long deadlineNanos) {
        String lower = query == null ? "" : query.toLowerCase(Locale.ROOT);
        for (GithubEntry entry : GITHUB_CATALOG) {
            if (out.size() >= limit || System.nanoTime() >= deadlineNanos) break;
            if (!matchesGithubEntry(entry, lower, terms)) continue;
            if (failedRemoteTargets.contains(entry.url())) continue;
            String ext = extensionOf(entry.url());
            if (ext.isBlank()) ext = "litematic";
            Optional<SchematicCandidate> cached = downloadValidateAndCache(
                    entry.stem(), ext, entry.url(), entry.title(), entry.keywords());
            if (cached.isPresent()) {
                if (seenIds.add(cached.get().id())) {
                    out.add(cached.get());
                }
            } else if (System.nanoTime() < deadlineNanos) {
                rememberFailure(entry.url());
            }
        }
    }

    private static boolean matchesGithubEntry(GithubEntry entry, String lowerQuery, List<String> terms) {
        if (lowerQuery.isBlank()) return true;
        String kw = entry.keywords().toLowerCase(Locale.ROOT);
        if (kw.contains(lowerQuery)) return true;
        for (String term : terms) {
            String t = term.toLowerCase(Locale.ROOT);
            if (kw.contains(t)) return true;
            for (String token : t.split("\\s+")) {
                if (token.length() >= 3 && kw.contains(token)) return true;
            }
        }
        return false;
    }

    private Optional<SchematicCandidate> downloadValidateAndCache(String safeStem, String ext,
                                                                   String downloadUrl, String title,
                                                                   String metaText) {
        try {
            Path target = cacheDir.resolve(safeStem + "." + ext);
            if (!Files.isRegularFile(target)) {
                byte[] bytes = downloadBytes(downloadUrl);
                if (bytes == null || bytes.length == 0 || bytes.length > MAX_DOWNLOAD_BYTES) {
                    return Optional.empty();
                }
                Files.createDirectories(cacheDir);
                Files.write(target, bytes);
            }
            SchematicCandidate candidate = new SchematicCandidate("online:" + safeStem, "online", target);
            Optional<IStaticSchematic> loaded = load(candidate);
            if (loaded.isEmpty()) {
                Files.deleteIfExists(target);
                return Optional.empty();
            }
            IStaticSchematic s = loaded.get();
            int nonAir = BuildAnalyzer.analyze(s).totalBlocks();
            if (s.widthX() > MAX_DIM || s.heightY() > MAX_DIM || s.lengthZ() > MAX_DIM
                    || nonAir <= 0 || nonAir > MAX_BLOCKS) {
                AMCP.LOG.info("[AMCP] skipping oversized/empty online schematic {} ({}x{}x{}, blocks={})",
                        safeStem, s.widthX(), s.heightY(), s.lengthZ(), nonAir);
                Files.deleteIfExists(target);
                return Optional.empty();
            }
            writeMetaText(target, title, metaText);
            return Optional.of(candidate);
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] online schematic validation failed stem={}: {}", safeStem, error.toString());
            return Optional.empty();
        }
    }

    private String fetchText(String fullUrl, long deadlineNanos, int timeoutMs) {
        if (System.nanoTime() >= deadlineNanos) return null;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(fullUrl))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] online request {} failed: {}", fullUrl, error.toString());
        }
        return null;
    }

    private byte[] downloadBytes(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(4))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
        } catch (Exception error) {
            AMCP.LOG.warn("[AMCP] online file download failed url={}: {}", url, error.toString());
        }
        return null;
    }

    private void rememberFailure(String key) {
        if (failedRemoteTargets.size() > 256) {
            failedRemoteTargets.clear();
        }
        failedRemoteTargets.add(key);
    }

    public static void writeMetaText(Path schematicFile, String title, String metaText) {
        if (schematicFile == null) return;
        String cleanTitle = title == null ? "" : title.replace('\n', ' ').replace('\r', ' ').strip();
        String cleanMeta = metaText == null ? "" : metaText.toLowerCase(Locale.ROOT).strip();
        if (cleanTitle.isEmpty() && cleanMeta.isEmpty()) return;
        try {
            Path metaPath = metaFileFor(schematicFile);
            if (!Files.isRegularFile(metaPath)) {
                StringBuilder sb = new StringBuilder();
                if (!cleanTitle.isEmpty()) sb.append("title=").append(cleanTitle).append('\n');
                if (!cleanMeta.isEmpty()) sb.append(cleanMeta);
                Files.writeString(metaPath, sb.toString(), StandardCharsets.UTF_8);
            }
        } catch (Exception error) {
            AMCP.LOG.debug("[AMCP] failed writing schematic meta for {}: {}", schematicFile, error.toString());
        }
    }

    /** Returns the human-readable community post title cached alongside this schematic, or empty string. */
    public static String readTitle(Path schematicFile) {
        if (schematicFile == null) return "";
        try {
            Path metaPath = metaFileFor(schematicFile);
            if (!Files.isRegularFile(metaPath)) return "";
            for (String line : Files.readAllLines(metaPath, StandardCharsets.UTF_8)) {
                if (line.startsWith("title=")) {
                    return line.substring("title=".length()).strip();
                }
            }
        } catch (Exception error) {
            AMCP.LOG.debug("[AMCP] failed reading schematic title for {}: {}", schematicFile, error.toString());
        }
        return "";
    }

    private static String readMetaText(Path schematicFile) {
        try {
            Path metaPath = metaFileFor(schematicFile);
            if (Files.isRegularFile(metaPath)) {
                return Files.readString(metaPath, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            }
        } catch (Exception error) {
            AMCP.LOG.debug("[AMCP] failed reading schematic meta for {}: {}", schematicFile, error.toString());
        }
        return "";
    }

    private static Path metaFileFor(Path schematicFile) {
        String name = schematicFile.getFileName().toString();
        return schematicFile.resolveSibling(stripExtension(name) + ".meta");
    }

    /** Strips duplicate "vendor/" prefixes returned by Choculaterie search responses. */
    public static String[] normalizeVendorAndUuid(String vendor, String uuid) {
        String v = vendor == null ? "" : vendor.strip();
        String u = uuid == null ? "" : uuid.strip();
        int slash = u.indexOf('/');
        if (slash > 0 && slash + 1 < u.length()) {
            if (v.isBlank()) v = u.substring(0, slash);
            u = u.substring(slash + 1);
        }
        return new String[]{v, u};
    }

    /** Parses both top-level JSON arrays and wrapper objects returned by community /files endpoints. */
    public static JsonArray extractFileArray(JsonElement parsed) {
        if (parsed == null) return new JsonArray();
        if (parsed.isJsonArray()) return parsed.getAsJsonArray();
        if (parsed.isJsonObject()) {
            JsonObject obj = parsed.getAsJsonObject();
            for (String key : new String[]{"value", "files", "data"}) {
                if (obj.has(key) && obj.get(key).isJsonArray()) {
                    return obj.getAsJsonArray(key);
                }
            }
        }
        return new JsonArray();
    }

    /** Builds a descriptive ASCII stem without losing identity on Chinese-titled posts. */
    public static String buildSafeStem(String vendor, String cleanUuid, String postName, String fileName) {
        String postAscii = asciiWords(postName);
        if (hasMeaningfulEnglishSlug(postAscii)) {
            return sanitizeStem(postAscii);
        }
        String fileAscii = asciiWords(stripExtension(fileName == null ? "" : fileName));
        if (hasMeaningfulEnglishSlug(fileAscii)) {
            return sanitizeStem(fileAscii);
        }
        String v = vendor == null ? "" : sanitizeStem(vendor);
        String u = cleanUuid == null ? "" : sanitizeStem(cleanUuid);
        if (!v.isBlank() && !u.isBlank() && !"schematic".equals(u)) {
            return v + "_" + u;
        }
        return u.isBlank() ? "schematic" : u;
    }

    private static String asciiWords(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[^a-zA-Z0-9_\\- ]", " ").trim().replaceAll("\\s+", " ");
    }

    private static boolean hasMeaningfulEnglishSlug(String ascii) {
        if (ascii == null || ascii.isBlank()) return false;
        String lower = ascii.toLowerCase(Locale.ROOT);
        if ("1".equals(lower) || "schematic".equals(lower) || "temp".equals(lower)) return false;
        int letters = 0;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= 'a' && c <= 'z') letters++;
        }
        return letters >= 3;
    }

    private static String stringField(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        return obj.get(key).getAsString();
    }

    private static String urlSegment(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String extensionOf(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        if (q >= 0) lower = lower.substring(0, q);
        int dot = lower.lastIndexOf('.');
        return dot >= 0 && dot + 1 < lower.length() ? lower.substring(dot + 1) : "";
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String sanitizeStem(String raw) {
        String cleaned = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "_");
        cleaned = cleaned.replaceAll("^_+|_+$", "");
        return cleaned.isBlank() ? "schematic" : cleaned;
    }
}
