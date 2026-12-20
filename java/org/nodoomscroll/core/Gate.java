package org.nodoomscroll.core;

/**
 * Lets one job run at a time, and reopens by itself if the job never reports back. A window read that
 * is lost (thread stopped, call never returned) must not silence enforcement until the service is
 * reconnected. Each entry gets a ticket, so a late finisher cannot release somebody else's hold.
 */
public final class Gate {
    private final long expiry;
    private long ticket;
    private long holder;
    private long since;

    public Gate(long expiryMillis) {
        expiry = expiryMillis;
    }

    /** A ticket (never 0) if the caller may run, or 0 if a job is still in progress. */
    public synchronized long enter(long now) {
        if (holder != 0 && now - since < expiry) return 0;
        holder = ++ticket;
        since = now;
        return holder;
    }

    /** Releases the hold only if it still belongs to this ticket. */
    public synchronized void leave(long entered) {
        if (entered != 0 && holder == entered) holder = 0;
    }

    /** Drops any hold. Tickets issued before this can no longer release anything. */
    public synchronized void reset() {
        holder = 0;
    }

    public synchronized boolean busy(long now) {
        return holder != 0 && now - since < expiry;
    }
}
