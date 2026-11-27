package io.github.amcp;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Per-character single-writer lease for shared body resources ({@link Slot#MAINHAND},
 * {@link Slot#MENU}, {@link Slot#SNEAK}) so safety reflexes, active actuators, and
 * ambient habits never overwrite each other on the same tick.
 */
public final class BodyResourceLock {
    public enum Slot {
        MAINHAND,
        MENU,
        SNEAK
    }

    public static final int PRIORITY_AMBIENT = 10;
    public static final int PRIORITY_INTENT = 50;
    public static final int PRIORITY_FOOD = 45;
    public static final int PRIORITY_REFLEX = 100;

    private record Lease(String owner, int priority) {
    }

    private final Map<Slot, Lease> leases = new EnumMap<>(Slot.class);

    public synchronized boolean tryAcquire(Slot slot, String owner, int priority) {
        if (slot == null || owner == null || owner.isBlank()) return false;
        Lease current = leases.get(slot);
        if (current == null || Objects.equals(current.owner(), owner) || priority >= current.priority()) {
            leases.put(slot, new Lease(owner, priority));
            return true;
        }
        return false;
    }

    public synchronized void release(Slot slot, String owner) {
        if (slot == null || owner == null) return;
        Lease current = leases.get(slot);
        if (current != null && Objects.equals(current.owner(), owner)) {
            leases.remove(slot);
        }
    }

    public synchronized boolean isHeldBy(Slot slot, String owner) {
        if (slot == null || owner == null) return false;
        Lease current = leases.get(slot);
        return current != null && Objects.equals(current.owner(), owner);
    }

    public synchronized boolean isHeldByOther(Slot slot, String owner, int myPriority) {
        if (slot == null) return false;
        Lease current = leases.get(slot);
        if (current == null || Objects.equals(current.owner(), owner)) return false;
        return current.priority() > myPriority;
    }

    public synchronized String ownerOf(Slot slot) {
        if (slot == null) return null;
        Lease current = leases.get(slot);
        return current == null ? null : current.owner();
    }

    public synchronized void reset() {
        leases.clear();
    }
}
