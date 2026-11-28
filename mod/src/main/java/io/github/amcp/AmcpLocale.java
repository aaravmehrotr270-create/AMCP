package io.github.amcp;

import java.util.Locale;

/**
 * Lightweight language selector: Chinese clients/hosts receive Chinese text,
 * while every non-Chinese Minecraft locale falls back to English.
 */
public final class AmcpLocale {

    private AmcpLocale() {
    }

    /** True only when the Minecraft or JVM locale code begins with {@code zh}. */
    public static boolean isChinese(String languageCode) {
        if (languageCode == null || languageCode.isBlank()) {
            return false;
        }
        String norm = languageCode.strip().toLowerCase(Locale.ROOT).replace('-', '_');
        return "zh".equals(norm) || norm.startsWith("zh_");
    }

    /** Returns {@code chinese} when {@code zh} is true, otherwise {@code english}. */
    public static String text(boolean zh, String chinese, String english) {
        return zh ? chinese : english;
    }
}
