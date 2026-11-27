package io.github.amcp;

import io.github.amcp.spi.ModpackCapabilityRegistry;
import io.github.amcp.spi.ModpackSpi;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure-JVM verification for AMCP V5 Phase 3 capability-first SPI registration and priority ordering. */
final class V5Phase3SpiTest {

    @Test
    void capabilityRegistryOrdersProvidersByPriorityAndRespectsAvailability() {
        ModpackCapabilityRegistry.registerWaypoint(new ModpackSpi.WaypointProvider() {
            @Override public String id() { return "test:unavailable"; }
            @Override public int priority() { return 500; }
            @Override public boolean isAvailable() { return false; }
            @Override public String describeCapability() { return "unavailable"; }
        });
        ModpackCapabilityRegistry.registerWaypoint(new ModpackSpi.WaypointProvider() {
            @Override public String id() { return "test:custom_waypoint"; }
            @Override public int priority() { return 250; }
            @Override public boolean isAvailable() { return true; }
            @Override public String describeCapability() { return "custom"; }
        });

        List<ModpackSpi.WaypointProvider> active = ModpackCapabilityRegistry.waypointProviders();
        assertEquals("test:custom_waypoint", active.get(0).id());
        assertTrue(active.stream().anyMatch(p -> "amcp:memory_waypoints".equals(p.id())));
        assertTrue(active.stream().noneMatch(p -> "test:unavailable".equals(p.id())));

        String summary = ModpackCapabilityRegistry.describeActiveProviders();
        assertTrue(summary.contains("test:custom_waypoint(p=250)"), "Missing custom provider in summary: " + summary);
        assertTrue(summary.contains("vanilla:advancements(p=10)"), "Missing vanilla fallback in summary: " + summary);
        assertTrue(summary.contains("neoforge:item_handler(p=100)"), "Missing NeoForge storage provider: " + summary);

        ModpackCapabilityRegistry.registerGuidebook(new ModpackSpi.GuidebookProvider() {
            @Override public String id() { return "test:guidebook"; }
            @Override public int priority() { return 200; }
            @Override public boolean isAvailable() { return true; }
            @Override public String listBooks(int maxBooks) { return "test-book"; }
            @Override public String searchAndRead(String query, int maxChars) { return "test-entry"; }
        });
        ModpackCapabilityRegistry.registerTrash(new ModpackSpi.TrashProvider() {
            @Override public String id() { return "test:trash"; }
            @Override public int priority() { return 150; }
            @Override public boolean isAvailable() { return true; }
            @Override public boolean supportsUntrash() { return true; }
            @Override public String describeCapability() { return "test-trash"; }
        });

        assertEquals("test:guidebook", ModpackCapabilityRegistry.guidebookProviders().get(0).id());
        assertEquals("test:trash", ModpackCapabilityRegistry.trashProviders().get(0).id());
        String compact = ModpackCapabilityRegistry.compactCapabilityLine();
        assertTrue(compact.contains("指导书=test:guidebook(p=200)"), "Missing guidebook domain: " + compact);
        assertTrue(compact.contains("销毁=test:trash(p=150)"), "Missing trash domain: " + compact);
    }
}
