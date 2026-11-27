package io.github.amcp.mind;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Model configuration. Environment variables win; a properties file
 * (config/amcp/mind.properties, gitignored with run-server) is the fallback so
 * a server started by double-click does not need a preconfigured shell.
 */
public record MindSettings(
        String baseUrl,
        String apiKey,
        String model,
        String fallbackBaseUrl,
        String fallbackApiKey,
        String fallbackModel,
        String fastBaseUrl,
        String fastApiKey,
        String fastModel,
        String visionBaseUrl,
        String visionApiKey,
        String visionModel,
        int maxContextTokens,
        int compressTriggerTokens
) {
    public static final int DEFAULT_MAX_CONTEXT_TOKENS = 512_000;
    public static final int DEFAULT_COMPRESS_TRIGGER_TOKENS = 384_000;

    public MindSettings(
            String baseUrl, String apiKey, String model,
            String fallbackBaseUrl, String fallbackApiKey, String fallbackModel,
            String fastBaseUrl, String fastApiKey, String fastModel) {
        this(baseUrl, apiKey, model, fallbackBaseUrl, fallbackApiKey, fallbackModel,
                fastBaseUrl, fastApiKey, fastModel, "", "", "",
                DEFAULT_MAX_CONTEXT_TOKENS, DEFAULT_COMPRESS_TRIGGER_TOKENS);
    }

    public MindSettings(
            String baseUrl, String apiKey, String model,
            String fallbackBaseUrl, String fallbackApiKey, String fallbackModel,
            String fastBaseUrl, String fastApiKey, String fastModel,
            String visionBaseUrl, String visionApiKey, String visionModel) {
        this(baseUrl, apiKey, model, fallbackBaseUrl, fallbackApiKey, fallbackModel,
                fastBaseUrl, fastApiKey, fastModel, visionBaseUrl, visionApiKey, visionModel,
                DEFAULT_MAX_CONTEXT_TOKENS, DEFAULT_COMPRESS_TRIGGER_TOKENS);
    }

    public static MindSettings load() {
        return load(null);
    }

    public static MindSettings load(Path file) {
        return load(file, null);
    }

    /**
     * Loads per-character settings layered on top of shared defaults so every character
     * (including newly created ones) inherits global vision, fast, and fallback config.
     */
    public static MindSettings load(Path file, Path fallbackFile) {
        Properties props = new Properties();
        if (fallbackFile != null) {
            props.putAll(loadProps(fallbackFile));
        }
        if (file != null && !file.equals(fallbackFile)) {
            Properties override = loadProps(file);
            for (String key : override.stringPropertyNames()) {
                String val = override.getProperty(key);
                if (val != null && !val.isBlank()) {
                    props.setProperty(key, val);
                }
            }
        }
        int maxCtx = intValue("AMCP_CONTEXT_MAX_TOKENS", props, DEFAULT_MAX_CONTEXT_TOKENS, 4_096, 2_000_000);
        int compressCtx = intValue("AMCP_CONTEXT_COMPRESS_TOKENS", props,
                Math.min(DEFAULT_COMPRESS_TRIGGER_TOKENS, maxCtx), 2_048, maxCtx);
        return new MindSettings(
                value("AMCP_MODEL_BASE_URL", props),
                value("AMCP_MODEL_API_KEY", props),
                value("AMCP_MODEL_NAME", props),
                value("AMCP_FALLBACK_BASE_URL", props),
                value("AMCP_FALLBACK_API_KEY", props),
                value("AMCP_FALLBACK_MODEL", props),
                value("AMCP_FAST_MODEL_BASE_URL", props),
                value("AMCP_FAST_MODEL_API_KEY", props),
                value("AMCP_FAST_MODEL_NAME", props),
                value("AMCP_VISION_BASE_URL", props),
                value("AMCP_VISION_API_KEY", props),
                value("AMCP_VISION_MODEL", props),
                maxCtx,
                compressCtx
        );
    }

    /** Raw values stored in the file (no env override), for the config GUI. */
    public static java.util.Map<String, String> readFile(Path file) {
        Properties props = loadProps(file);
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        for (String name : props.stringPropertyNames()) {
            values.put(name, props.getProperty(name));
        }
        return values;
    }

    /**
     * Writes the three primary fields, keeping any fallback keys already in the
     * file. A blank apiKey keeps the current one (the GUI shows it masked and
     * does not echo it back).
     */
    public static boolean write(Path file, String baseUrl, String model, String apiKey) {
        if (file == null) return false;
        Properties props = loadProps(file);
        props.setProperty("AMCP_MODEL_BASE_URL", baseUrl == null ? "" : baseUrl.strip());
        props.setProperty("AMCP_MODEL_NAME", model == null ? "" : model.strip());
        if (apiKey != null && !apiKey.isBlank()) {
            props.setProperty("AMCP_MODEL_API_KEY", apiKey.strip());
        }
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            try (java.io.Writer writer = Files.newBufferedWriter(
                    file, java.nio.charset.StandardCharsets.UTF_8)) {
                props.store(writer, "AMCP mind config (written by the in-game config GUI)");
            }
            return true;
        } catch (IOException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not write mind config {}: {}",
                    file, error.toString());
            return false;
        }
    }

    /** Creates a commented default mind.properties template on first server start so users know where to fill model keys. */
    public static boolean ensureTemplate(Path file) {
        if (file == null || Files.exists(file)) return false;
        String template = """
                # AMCP Mind Configuration (OpenAI-compatible endpoint)
                # Fill in the three primary fields below and restart or use /amcp mind reload.
                AMCP_MODEL_BASE_URL=
                AMCP_MODEL_API_KEY=
                AMCP_MODEL_NAME=

                # Optional separate models (defaults to primary when blank)
                # AMCP_FALLBACK_BASE_URL=
                # AMCP_FALLBACK_API_KEY=
                # AMCP_FALLBACK_MODEL=
                # AMCP_FAST_MODEL_BASE_URL=
                # AMCP_FAST_MODEL_API_KEY=
                # AMCP_FAST_MODEL_NAME=
                # AMCP_VISION_BASE_URL=
                # AMCP_VISION_API_KEY=
                # AMCP_VISION_MODEL=
                # AMCP_CONTEXT_MAX_TOKENS=512000
                # AMCP_CONTEXT_COMPRESS_TOKENS=384000
                """;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            Files.writeString(file, template, java.nio.charset.StandardCharsets.UTF_8);
            return true;
        } catch (IOException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] could not create default mind config template {}: {}",
                    file, error.toString());
            return false;
        }
    }

    private static Properties loadProps(Path file) {
        Properties props = new Properties();
        if (file != null && Files.isRegularFile(file)) {
            try {
                // UTF-8 + BOM tolerant: Notepad saves properties with a BOM and
                // Properties.load(InputStream) would turn it into part of the
                // first key, silently dropping AMCP_MODEL_BASE_URL.
                byte[] bytes = Files.readAllBytes(file);
                String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                    text = text.substring(1);
                }
                try (java.io.Reader reader = new java.io.StringReader(text)) {
                    props.load(reader);
                }
            } catch (IOException error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] could not read mind config {}: {}",
                        file, error.toString());
            }
        }
        return props;
    }

    /** Which of the three required fields are still blank, for the startup log. */
    public String missingFields() {
        StringBuilder missing = new StringBuilder();
        if (baseUrl.isBlank()) missing.append("baseUrl,");
        if (apiKey.isBlank()) missing.append("apiKey,");
        if (model.isBlank()) missing.append("model,");
        return missing.isEmpty() ? "none" : missing.substring(0, missing.length() - 1);
    }

    public boolean hasPrimary() {
        return !baseUrl.isBlank() && !apiKey.isBlank() && !model.isBlank();
    }

    public boolean hasFallback() {
        return !fallbackBaseUrl.isBlank() && !fallbackApiKey.isBlank() && !fallbackModel.isBlank();
    }

    /** The FAST tier falls back to DEEP when any of its three fields is missing. */
    public boolean hasFast() {
        return !fastBaseUrl.isBlank() && !fastApiKey.isBlank() && !fastModel.isBlank();
    }

    /** Shape B (§8.6): vision model configured; URL and key default to primary when omitted. */
    public boolean hasVision() {
        return !visionModel.isBlank()
                && !effectiveVisionBaseUrl().isBlank()
                && !effectiveVisionApiKey().isBlank();
    }

    public String effectiveVisionBaseUrl() {
        return visionBaseUrl.isBlank() ? baseUrl : visionBaseUrl;
    }

    public String effectiveVisionApiKey() {
        return visionApiKey.isBlank() ? apiKey : visionApiKey;
    }

    private static String value(String name, Properties props) {
        String env = System.getenv(name);
        if (env != null && !env.isBlank()) return tidy(env);
        String fromFile = props.getProperty(name);
        return fromFile == null ? "" : tidy(fromFile);
    }

    private static int intValue(String name, Properties props, int fallback, int min, int max) {
        String raw = value(name, props);
        if (raw.isBlank()) return fallback;
        try {
            int parsed = Integer.parseInt(raw.strip());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] invalid integer for {}='{}'; using default {}",
                    name, raw, fallback);
            return fallback;
        }
    }

    private static String tidy(String raw) {
        // A pasted value often keeps its quotes, a trailing comma, or an
        // invisible NBSP / zero-width space; all three make the HTTP call fail
        // with 401 instead of looking like a config error.
        String value = raw.replace("\u00A0", "").replace("\u200B", "").strip();
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'")))) {
            value = value.substring(1, value.length() - 1).strip();
        }
        if (value.endsWith(",")) value = value.substring(0, value.length() - 1).strip();
        return value;
    }
}
