package cn.team.integration.business.assets;

import java.time.Instant;

public record BudgetSyncResult(int syncedCount, Instant syncedAt) {
    public BudgetSyncResult {
        if (syncedCount < 0 || syncedAt == null) throw new IllegalArgumentException("Invalid budget sync result");
    }
}
