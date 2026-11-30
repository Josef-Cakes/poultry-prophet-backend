package com.poultryprophet.sync.dto;

import java.time.Instant;
import java.util.UUID;

/** Server-authoritative outcome for a scoped offline operation. */
public record SyncHistoryEntry(
        UUID operationId,
        String entityType,
        Long batchId,
        Instant occurredAt,
        Instant queuedAt,
        Instant updatedAt,
        String status,
        Instant syncedAt,
        String lastErrorMessage,
        Long serverId
) {
}
