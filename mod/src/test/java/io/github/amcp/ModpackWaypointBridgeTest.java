package io.github.amcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

final class ModpackWaypointBridgeTest {

    @Test
    void parsesJourneyMapXaeroAndFtbMinimapWaypoints() {
        var jm = ModpackWaypointBridge.parseWaypointFromText(
                "[name:\"家\", x:120, y:72, z:-45, dim:minecraft:overworld]",
                "minecraft:overworld", 64);
        assertNotNull(jm);
        assertEquals("家", jm.name());
        assertEquals(120, jm.x());
        assertEquals(72, jm.y());
        assertEquals(-45, jm.z());
        assertEquals("minecraft:overworld", jm.dimension());

        var xaero = ModpackWaypointBridge.parseWaypointFromText(
                "xaero-waypoint:下界堡垒:N:-310:68:142:12:false:0:Internal-the_nether-waypoints",
                "minecraft:overworld", 64);
        assertNotNull(xaero);
        assertEquals("下界堡垒", xaero.name());
        assertEquals(-310, xaero.x());
        assertEquals(68, xaero.y());
        assertEquals(142, xaero.z());
        assertEquals("minecraft:the_nether", xaero.dimension());

        var ftb = ModpackWaypointBridge.parseWaypointFromText(
                "[矿洞入口] (288, 105, -172)",
                "minecraft:overworld", 64);
        assertNotNull(ftb);
        assertEquals("矿洞入口", ftb.name());
        assertEquals(288, ftb.x());
        assertEquals(105, ftb.y());
        assertEquals(-172, ftb.z());
    }

    @Test
    void parsesNaturalLanguageCoordinatesAndIgnoresPlainNumberedChat() {
        var home = ModpackWaypointBridge.parseWaypointFromText(
                "标记家在 120 70 -45", "minecraft:overworld", 64);
        assertNotNull(home);
        assertEquals("家", home.name());
        assertEquals(120, home.x());
        assertEquals(70, home.y());
        assertEquals(-45, home.z());

        var base = ModpackWaypointBridge.parseWaypointFromText(
                "基地坐标 120, 70, -45", "minecraft:overworld", 64);
        assertNotNull(base);
        assertEquals("基地", base.name());
        assertEquals(120, base.x());
        assertEquals(70, base.y());
        assertEquals(-45, base.z());

        var mine = ModpackWaypointBridge.parseWaypointFromText(
                "矿洞位置: 200 32 -80", "minecraft:overworld", 64);
        assertNotNull(mine);
        assertEquals("矿洞", mine.name());
        assertEquals(200, mine.x());
        assertEquals(32, mine.y());
        assertEquals(-80, mine.z());

        assertNull(ModpackWaypointBridge.parseWaypointFromText(
                "给我 3 个铁和 2 根木棍 1 把镐", "minecraft:overworld", 64));
        assertNull(ModpackWaypointBridge.parseWaypointFromText(
                "我在附近砍树了，等会儿回来", "minecraft:overworld", 64));
    }
}
