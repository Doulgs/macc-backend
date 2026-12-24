package com.andromeda.almach.shared;

import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes expired idempotency replies and sessions, in batches so locks stay short. */
@Component
class RetentionPurge {
    private static final int BATCH = 5_000;
    private static final int MAX_BATCHES = 20;
    private final SqlStore store;

    RetentionPurge(SqlStore store) {
        this.store = store;
    }

    @Scheduled(initialDelayString = "${ALMACH_PURGE_INITIAL_DELAY_MS:60000}", fixedDelayString = "${ALMACH_PURGE_DELAY_MS:3600000}")
    void run() {
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int removed = store.scalar("select almach_purge_expired(?)", Integer.class, BATCH);
            total += removed;
            if (removed < BATCH) break;
        }
        if (total > 0) LoggerFactory.getLogger(RetentionPurge.class).info("Expired records removed count={}", total);
    }
}
