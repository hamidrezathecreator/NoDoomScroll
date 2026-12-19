package org.nodoomscroll.core;

/** Wall time that ignores manual clock changes within a boot. All values in milliseconds. */
public class TrustedClock {
    long wall, elapsed;
    int boot = -1;

    public long now(long deviceWall, long deviceElapsed, int deviceBoot, boolean autoTime) {
        long t;
        if (deviceBoot != boot) t = Math.max(deviceWall, wall); // never earlier than last seen
        else t = autoTime ? deviceWall : wall + (deviceElapsed - elapsed);
        wall = t;
        elapsed = deviceElapsed;
        boot = deviceBoot;
        return t;
    }
}
