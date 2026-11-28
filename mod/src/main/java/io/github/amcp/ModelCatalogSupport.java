package io.github.amcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure JVM helper for discovering and filtering available LLM model IDs
 * from OpenAI-compatible or Ollama-compatible {@code /models} endpoints.
 */
public final class ModelCatalogSupport {
    private static final int MAX_MODELS = 500;
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    public record Result(List<String> models, String error) {
    }

    private ModelCatalogSupport() {
    }

    /** Computes candidate {@code /models} URLs from a configured Base URL. */
    public static List<String> candidateEndpoints(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return List.of();
        }
        String clean = baseUrl.strip();
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return List.of();
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        String cleanLower = clean.toLowerCase(Locale.ROOT);
        if (cleanLower.endsWith("/chat/completions")) {
            clean = clean.substring(0, clean.length() - "/chat/completions".length());
        } else if (cleanLower.endsWith("/models")) {
            return List.of(clean);
        }
        List<String> out = new ArrayList<>(2);
        out.add(clean + "/models");
        if (!clean.toLowerCase(Locale.ROOT).endsWith("/v1")
                && !clean.toLowerCase(Locale.ROOT).contains("/v1/")) {
            out.add(clean + "/v1/models");
        }
        return List.copyOf(out);
    }

    /** Parses OpenAI ({@code data[].id}), array, or Ollama ({@code models[].name}) JSON payloads. */
    public static List<String> parseModelIds(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (RuntimeException error) {
            return List.of();
        }
        Set<String> ids = new LinkedHashSet<>();
        if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            extractIds(obj.get("data"), "id", ids);
            extractIds(obj.get("models"), "id", ids);
            extractIds(obj.get("models"), "name", ids);
        } else if (root.isJsonArray()) {
            extractIds(root, "id", ids);
        }
        return ids.stream()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .limit(MAX_MODELS)
                .toList();
    }

    private static void extractIds(JsonElement arrayElem, String key, Set<String> out) {
        if (arrayElem == null || !arrayElem.isJsonArray()) {
            return;
        }
        JsonArray arr = arrayElem.getAsJsonArray();
        for (JsonElement elem : arr) {
            if (elem == null || elem.isJsonNull()) continue;
            if (elem.isJsonPrimitive()) {
                String val = elem.getAsString().strip();
                if (!val.isEmpty()) out.add(val);
            } else if (elem.isJsonObject()) {
                JsonElement idElem = elem.getAsJsonObject().get(key);
                if (idElem != null && idElem.isJsonPrimitive()) {
                    String val = idElem.getAsString().strip();
                    if (!val.isEmpty()) out.add(val);
                }
            }
        }
    }

    /** Filters {@code models} by case-insensitive substring match against {@code query}. */
    public static List<String> filterModels(List<String> models, String query) {
        if (models == null || models.isEmpty()) {
            return List.of();
        }
        if (query == null || query.isBlank()) {
            return models;
        }
        String needle = query.strip().toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String model : models) {
            if (model != null && model.toLowerCase(Locale.ROOT).contains(needle)) {
                matches.add(model);
            }
        }
        return matches;
    }

    /** Queries the provider's {@code /models} endpoint synchronously with an 8-second timeout. */
    public static Result fetchModelsSync(String baseUrl, String apiKey) {
        List<String> candidates = candidateEndpoints(baseUrl);
        if (candidates.isEmpty()) {
            return new Result(List.of(), "Invalid Base URL");
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        String lastError = "Failed to query /models";
        for (int i = 0; i < candidates.size(); i++) {
            String url = candidates.get(i);
            try {
                URI uri = URI.create(url);
                HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                        .timeout(TIMEOUT)
                        .header("Accept", "application/json")
                        .GET();
                if (apiKey != null && !apiKey.isBlank()) {
                    req.header("Authorization", "Bearer " + apiKey.strip());
                }
                HttpResponse<String> resp = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
                int code = resp.statusCode();
                if (code >= 200 && code < 300) {
                    return new Result(parseModelIds(resp.body()), "");
                }
                lastError = "HTTP " + code;
                if ((code == 404 || code == 405) && i + 1 < candidates.size()) {
                    continue;
                }
                return new Result(List.of(), lastError);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return new Result(List.of(), "Interrupted");
            } catch (IllegalArgumentException error) {
                return new Result(List.of(), "Invalid URL");
            } catch (IOException error) {
                String msg = error.getMessage();
                lastError = (msg == null || msg.isBlank()) ? error.getClass().getSimpleName() : msg;
            }
        }
        return new Result(List.of(), lastError);
    }
}
