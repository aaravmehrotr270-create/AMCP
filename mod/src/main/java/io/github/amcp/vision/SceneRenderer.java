package io.github.amcp.vision;

/**
 * The only place a SceneReport becomes language (vx1 §8.3g / §BAN-2). Chinese,
 * budgeted, and honest about occlusion and limited detail.
 */
public final class SceneRenderer {
    public static final int BUDGET = 400;

    private SceneRenderer() {
    }

    public static String render(SceneReport report) {
        if (report == null) return "";
        StringBuilder out = new StringBuilder(512);
        SceneReport.Sky sky = report.sky();
        if (sky != null) {
            out.append("现在").append(timeWord(sky.timeOfDay()))
                    .append("，天气").append(weatherWord(sky.weather()))
                    .append("，光照 ").append(sky.lightLevel())
                    .append("（天光 ").append(sky.lightFromSky()).append("）");
            if (sky.skyVisible()) out.append("，能看到天空");
            out.append("，群系 ").append(shortId(sky.biome())).append("。");
        }
        SceneReport.Ground ground = report.ground();
        if (ground != null) {
            out.append("脚下是").append(shortId(ground.standingBlock()))
                    .append(ground.slope() > 0.5 ? "，地面不平。" : "，地面比较平。");
        }
        int subjects = 0;
        for (SceneReport.Subject subject : report.subjects()) {
            if (subjects++ >= 3) break;
            out.append(subject.direction()).append(round(subject.distance())).append("格有");
            switch (subject.kind()) {
                case PLAYER -> out.append("一个玩家");
                case MONSTER -> out.append("一只怪物");
                case ANIMAL -> out.append("一只动物");
                case ITEM -> out.append("一件掉落物");
                default -> out.append("一个东西");
            }
            if (subject.targetingBot()) out.append("，它正盯着我");
            out.append('。');
        }
        int clusters = 0;
        for (SceneReport.Cluster cluster : report.clusters()) {
            if (clusters++ >= 4) break;
            out.append(directionWord(cluster.u(), cluster.v()))
                    .append(cluster.distanceBucket() * 4).append("格左右有成片的")
                    .append(shortId(cluster.blockId())).append('。');
        }
        double bestElevation = 0;
        int bestSector = -1;
        for (SceneReport.SkylineSector sector : report.skyline()) {
            if (sector.elevationDeg() > bestElevation) {
                bestElevation = sector.elevationDeg();
                bestSector = sector.index();
            }
        }
        if (bestSector >= 0 && bestElevation > 5) {
            out.append("天际线最高的方向约 ").append(Math.round(bestSector * 22.5));
            out.append("°，仰角 ").append(Math.round(bestElevation)).append("°。");
        }
        if (report.occluderFraction() > 0.5) {
            out.append("我离前面的东西太近了，大部分视野被挡住，看不清全貌。");
        }
        out.append("（这是文字扫描，看不到细节颜色。）");
        String text = out.toString();
        if (text.length() > BUDGET) {
            int cut = text.lastIndexOf('。', BUDGET);
            text = text.substring(0, cut > 0 ? cut + 1 : BUDGET);
        }
        return text;
    }

    /** One short line for a spontaneous look. */
    public static String shortLine(SceneReport report) {
        if (report == null) return "";
        String full = render(report);
        int cut = full.indexOf('。');
        return cut > 0 ? full.substring(0, cut + 1) : full;
    }

    private static String timeWord(String bucket) {
        return switch (bucket) {
            case "DAWN" -> "是黎明";
            case "DAY" -> "是白天";
            case "DUSK" -> "是黄昏";
            default -> "是夜晚";
        };
    }

    private static String weatherWord(String weather) {
        return switch (weather) {
            case "THUNDER" -> "雷雨";
            case "RAIN" -> "下雨";
            default -> "晴朗";
        };
    }

    private static String directionWord(double u, double v) {
        double angle = Math.toDegrees(Math.atan2(u, v));
        String[] words = {"正前方", "右前方", "右侧", "右后方", "正后方", "左后方", "左侧", "左前方"};
        return words[Math.floorMod((int) Math.round(angle / 45.0), 8)];
    }

    private static String shortId(String id) {
        if (id == null || id.isBlank()) return "未知方块";
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1).replace('_', ' ') : id;
    }

    private static String round(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }
}
