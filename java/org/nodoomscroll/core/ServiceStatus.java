package org.nodoomscroll.core;

public final class ServiceStatus {
    public static final long STALE_AFTER_MS = 10_000;
    private long generation;
    private boolean connected;
    private long connectedAt = -1;
    private long lastSuccess = -1;
    private boolean failed;

    public record Snapshot(boolean connected, boolean healthy, long age, String state) { }

    public synchronized long connect(long now) {
        generation++;
        connected = true;
        connectedAt = now;
        lastSuccess = -1;
        failed = false;
        return generation;
    }

    public synchronized boolean current(long token) {
        return connected && token == generation;
    }

    public synchronized boolean latest(long token) {
        return token == generation;
    }

    public synchronized boolean disconnect(long token) {
        if (!current(token)) return false;
        connected = false;
        return true;
    }

    public synchronized boolean succeeded(long token, long now) {
        if (!current(token)) return false;
        boolean recovered = failed || lastSuccess < 0 || now - lastSuccess > STALE_AFTER_MS;
        lastSuccess = now;
        failed = false;
        return recovered;
    }

    public synchronized void failed(long token) {
        if (current(token)) failed = true;
    }

    public synchronized Snapshot snapshot(long now, boolean enabled) {
        long age = lastSuccess < 0 ? -1 : Math.max(0, now - lastSuccess);
        String state = !enabled ? "disabled" : !connected ? "disconnected" : failed ? "error"
                : lastSuccess < 0 ? (now - connectedAt > STALE_AFTER_MS ? "stalled" : "starting")
                : age > STALE_AFTER_MS ? "stalled" : "active";
        return new Snapshot(connected, state.equals("active"), age, state);
    }
}
