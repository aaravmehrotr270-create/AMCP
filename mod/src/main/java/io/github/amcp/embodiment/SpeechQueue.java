package io.github.amcp.embodiment;

import io.github.amcp.AmcpChat;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.ServiceLoader;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;

/**
 * Server-thread speech pacing: reaction delay before the first line, then
 * roughly 45 ms per character. The mind only enqueues; the body never blocks.
 */
public final class SpeechQueue {
    /** Optional add-on voice hook (vx1 §11.13/§13); core never imports voicechat. */
    public interface VoiceSink {
        void onSpeak(UUID speakerUuid, String speakerName, String text);

        default void onInterrupt(UUID speakerUuid) {
        }
    }

    private static final List<VoiceSink> VOICE_SINKS = new CopyOnWriteArrayList<>();

    static {
        try {
            for (VoiceSink sink : ServiceLoader.load(VoiceSink.class)) {
                VOICE_SINKS.add(sink);
            }
        } catch (Throwable error) {
            io.github.amcp.AMCP.LOG.warn("[AMCP] VoiceSink service load failed: {}", error.toString());
        }
    }

    public static void registerVoiceSink(VoiceSink sink) {
        if (sink != null && !VOICE_SINKS.contains(sink)) VOICE_SINKS.add(sink);
    }

    public static void unregisterVoiceSink(VoiceSink sink) {
        if (sink != null) VOICE_SINKS.remove(sink);
    }

    public static void notifyInterrupt(ServerPlayer bot) {
        if (bot == null) return;
        UUID uuid = bot.getUUID();
        for (VoiceSink sink : VOICE_SINKS) {
            try {
                sink.onInterrupt(uuid);
            } catch (Throwable error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] voice sink onInterrupt failed: {}", error.toString());
            }
        }
    }

    private record Entry(String text, long dueTick, long createdTick, int delayTicks) {
    }

    private final Deque<Entry> pending = new ArrayDeque<>();
    private final LongSupplier serverTicks;
    private long nextAllowedTick;

    public SpeechQueue(LongSupplier serverTicks) {
        this.serverTicks = serverTicks;
    }

    public synchronized void enqueue(String text, int delayTicks) {
        if (text == null || text.isBlank()) return;
        long now = serverTicks.getAsLong();
        int delay = Math.max(0, delayTicks);
        long due = Math.max(now + delay, nextAllowedTick);
        pending.addLast(new Entry(text.strip(), due, now, delay));
    }

    public synchronized void tick(ServerPlayer bot) {
        if (bot == null || pending.isEmpty()) return;
        Entry entry = pending.peekFirst();
        long now = serverTicks.getAsLong();
        if (now < entry.createdTick()) {
            nextAllowedTick = 0L;
            entry = new Entry(entry.text(), now + entry.delayTicks(), now, entry.delayTicks());
            pending.removeFirst();
            pending.addFirst(entry);
        }
        if (now < entry.dueTick()) return;
        pending.removeFirst();
        AmcpChat.say(bot, entry.text());
        for (VoiceSink sink : VOICE_SINKS) {
            try {
                sink.onSpeak(bot.getUUID(), bot.getName().getString(), entry.text());
            } catch (Throwable error) {
                io.github.amcp.AMCP.LOG.warn("[AMCP] voice sink onSpeak failed: {}", error.toString());
            }
        }
        int ticks = Math.max(1, (int) Math.ceil(entry.text().length() * 45.0 / 50.0));
        nextAllowedTick = Math.max(now + ticks, entry.dueTick());
    }

    /** A replaced or removed body must not speak the previous body's queued lines. */
    public synchronized void clear() {
        pending.clear();
        nextAllowedTick = 0;
    }

    /**
     * Stop queued speech (§11.3). A graceful interrupt leaves one short tail;
     * the caller decides whether anything was actually in flight.
     */
    public synchronized void interrupt(boolean graceful) {
        pending.clear();
        nextAllowedTick = 0;
        if (graceful) {
            enqueue("——你说。", 0);
        }
    }

    public synchronized boolean hasPending() {
        return !pending.isEmpty();
    }

    public synchronized List<String> pendingTexts() {
        return pending.stream().map(Entry::text).toList();
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized long nextAllowedTick() {
        return nextAllowedTick;
    }
}
