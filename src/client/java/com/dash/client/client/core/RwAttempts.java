package com.dash.client.client.core;

import java.util.SplittableRandom;

/** Draw without replacement. A blocked attempt stays at the front until it is actually performed. */
public final class RwAttempts {
    private final SplittableRandom random;
    private int chance, remaining, misses;
    private boolean pending, miss;

    public RwAttempts() {
        this(new SplittableRandom());
    }

    RwAttempts(SplittableRandom random) {
        this.random = random;
    }

    public void reset() {
        chance = remaining = misses = 0;
        pending = miss = false;
    }

    public boolean nextMiss(int percent) {
        if (percent < 50 || percent > 100) throw new IllegalArgumentException("RW hit chance");
        if (chance != percent || remaining == 0) {
            chance = percent;
            remaining = 100;
            misses = 100 - percent;
            pending = false;
        }
        if (!pending) {
            miss = misses > 0 && (misses == remaining || random.nextInt(remaining) < misses);
            pending = true;
        }
        return miss;
    }

    public boolean pendingMiss() {
        return pending && miss;
    }

    public void performed() {
        if (!pending) return;
        remaining--;
        if (miss) misses--;
        pending = false;
    }
}
