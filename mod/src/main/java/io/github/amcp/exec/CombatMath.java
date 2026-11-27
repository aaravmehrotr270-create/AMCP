package io.github.amcp.exec;

import java.util.Locale;

/**
 * Pure-JVM combat geometry, target scoring, and kill-goal parsing helpers
 * shared by {@link InteractActuator} and headless unit tests.
 */
public final class CombatMath {

    private CombatMath() {
    }

    /** Squared Euclidean distance from point {@code (px,py,pz)} to the nearest surface point of an AABB. */
    public static double distanceToBoxSqr(double px, double py, double pz,
                                          double minX, double minY, double minZ,
                                          double maxX, double maxY, double maxZ) {
        double cx = Math.max(minX, Math.min(px, maxX));
        double cy = Math.max(minY, Math.min(py, maxY));
        double cz = Math.max(minZ, Math.min(pz, maxZ));
        double dx = px - cx;
        double dy = py - cy;
        double dz = pz - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    /** Combat candidate score: penalizes tall vertical offsets and favors wounded, aggroed, visible targets. */
    public static double scoreCombatCandidate(double dist, double dyAbs, boolean wounded,
                                              boolean targetingBot, boolean hasLos) {
        return dist
                + (dyAbs > 4.0 ? (dyAbs - 4.0) * 2.5 : 0.0)
                - (wounded ? 12.0 : 0.0)
                - (targetingBot ? 8.0 : 0.0)
                - (hasLos ? 4.0 : 0.0);
    }

    /** Parses an optional {@code *N} / {@code xN} kill-goal suffix from a combat target query (clamped 1..6). */
    public static int parseKillGoal(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) return 1;
        String raw = rawQuery.strip();
        int starIdx = Math.max(raw.lastIndexOf('*'), raw.lastIndexOf('×'));
        if (starIdx < 0) {
            int lowerX = raw.toLowerCase(Locale.ROOT).lastIndexOf(" x");
            if (lowerX > 0) starIdx = lowerX + 1;
        }
        if (starIdx > 0 && starIdx < raw.length() - 1) {
            String numPart = raw.substring(starIdx + 1).strip();
            if (isSignedInt(numPart)) {
                int parsed = Integer.parseInt(numPart);
                if (parsed >= 1) {
                    return Math.min(6, parsed);
                }
            }
        }
        return 1;
    }

    /** Conservative combat power comparison outcome between the bot and a hostile mob. */
    public record ThreatAssessment(
            boolean overpowered,
            double threatRatio,
            double effectiveMobHit,
            double botHitsToDie,
            double mobHitsToDie) {
    }

    /** Vanilla-accurate post-armor damage mitigation formula. */
    public static double mitigatedDamage(double rawDamage, double armor, double toughness) {
        if (rawDamage <= 0.0) return 0.0;
        double clampedArmor = Math.max(0.0, armor);
        double clampedTough = Math.max(0.0, toughness);
        double defense = Math.min(20.0, Math.max(clampedArmor / 5.0,
                clampedArmor - (4.0 * rawDamage) / (clampedTough + 8.0)));
        return rawDamage * (1.0 - defense / 25.0);
    }

    /**
     * Conservative combat survival evaluator: compares effective hits-to-die for both sides
     * accounting for HP, armor, toughness, weapon/mob attack damage, and nearby hostile count.
     */
    public static ThreatAssessment assessThreatOvermatch(
            double botHp, double botArmor, double botToughness, double botDamage,
            double mobHp, double mobMaxHp, double mobArmor, double mobToughness,
            double mobDamage, int nearbyHostiles) {
        double safeBotHp = Math.max(1.0, botHp);
        double safeMobHp = Math.max(1.0, Math.max(mobHp, mobMaxHp * 0.5));
        double effectiveMobHit = mitigatedDamage(Math.max(1.0, mobDamage), botArmor, botToughness);
        double effectiveBotHit = mitigatedDamage(Math.max(1.0, botDamage), mobArmor, mobToughness);
        double botHitsToDie = safeBotHp / Math.max(0.5, effectiveMobHit);
        double mobHitsToDie = safeMobHp / Math.max(0.5, effectiveBotHit);
        double threatRatio = mobHitsToDie / Math.max(0.5, botHitsToDie);
        int groupFactor = Math.max(1, nearbyHostiles);
        boolean overpowered = effectiveMobHit >= safeBotHp * 0.50
                || threatRatio * groupFactor >= 3.0
                || (mobMaxHp >= 100.0 && threatRatio >= 1.5);
        return new ThreatAssessment(overpowered, threatRatio, effectiveMobHit, botHitsToDie, mobHitsToDie);
    }

    /** True if {@code text} is a valid signed decimal number (for coordinate parsing). */
    public static boolean isSignedDouble(String text) {
        if (text == null || text.isEmpty()) return false;
        int start = (text.charAt(0) == '-' || text.charAt(0) == '+') ? 1 : 0;
        if (start == text.length()) return false;
        boolean sawDigit = false;
        boolean sawDot = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9') {
                sawDigit = true;
            } else if (c == '.' && !sawDot) {
                sawDot = true;
            } else {
                return false;
            }
        }
        return sawDigit;
    }

    public static boolean isSignedInt(String text) {
        if (text == null || text.isEmpty()) return false;
        int start = (text.charAt(0) == '-' || text.charAt(0) == '+') ? 1 : 0;
        if (start == text.length() || text.length() - start > 9) return false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
