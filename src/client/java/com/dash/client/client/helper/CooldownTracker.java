package com.dash.client.client.helper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Session-scoped timers. A use attempt never creates a timer without confirmation. */
public final class CooldownTracker {
    public record Timer(String group, String name, long endTick, String source) {}
    public record Pending(String group, String name, String kind, long expiresAt) {}
    private final Map<String, Timer> timers = new LinkedHashMap<>();
    private Pending pending;

    public void observeUse(String group, String name, String kind, long tick) {
        if (group == null || group.isBlank() || kind == null || kind.isBlank() || kind.equals("UNKNOWN")) return;
        pending = new Pending(group, name, kind, tick + 100);
    }

    public void confirmServer(String group, String name, int durationTicks, long tick) {
        if (group == null || group.isBlank() || name == null) return;
        if (durationTicks <= 0) {
            timers.remove(group);
        } else {
            makeRoom(group);
            timers.put(group, new Timer(group, name, tick + durationTicks, "Server cooldown packet"));
        }
        if (pending != null && pending.group().equals(group)) pending = null;
    }

    /** Text is normalized by the Minecraft adapter before reaching this dependency-free state machine. */
    public boolean confirmMessage(String message, String expectedMessage, double seconds, String source, long tick) {
        if (pending == null || tick > pending.expiresAt() || expectedMessage == null || expectedMessage.isBlank()
                || source == null || source.isBlank() || !Double.isFinite(seconds) || seconds <= 0 || seconds > 86400
                || message == null || !message.contains(expectedMessage)) return false;
        int ticks = (int) Math.ceil(seconds * 20);
        makeRoom(pending.group());
        timers.put(pending.group(), new Timer(pending.group(), pending.name(), tick + ticks, source));
        pending = null;
        return true;
    }

    public Pending pending(long tick) {
        if (pending != null && tick > pending.expiresAt()) pending = null;
        return pending;
    }

    public List<Timer> active(long tick) {
        timers.values().removeIf(timer -> timer.endTick() <= tick);
        return List.copyOf(timers.values());
    }

    public boolean active(String group, long tick) {
        Timer timer = timers.get(group);
        return timer != null && timer.endTick() > tick;
    }

    public static double remainingSeconds(Timer timer, long tick) {
        return Math.max(0, timer.endTick() - tick) / 20.0;
    }

    public void clear() {
        timers.clear();
        pending = null;
    }

    private void makeRoom(String group) {
        if (timers.size() >= 32 && !timers.containsKey(group)) timers.remove(timers.keySet().iterator().next());
    }
}
