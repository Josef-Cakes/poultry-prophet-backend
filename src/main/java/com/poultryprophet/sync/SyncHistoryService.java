package com.poultryprophet.sync;

import com.poultryprophet.sync.dto.SyncHistoryEntry;
import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Server-authoritative history for the browser outbox. The reviewed migration
 * is deliberately optional at runtime: older deployments keep using their
 * local outbox until this table is installed.
 */
@Service
public class SyncHistoryService {
    private static final int MAX_LIMIT = 100;

    private final JdbcTemplate jdbc;

    public SyncHistoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SyncHistoryEntry> list(Long farmId, Long userId, int requestedLimit) {
        if (!tableReady()) return List.of();
        int limit = Math.max(1, Math.min(MAX_LIMIT, requestedLimit));
        try {
            return jdbc.query("""
                    SELECT operation_id, entity_type, batch_id, occurred_at, queued_at,
                           updated_at, status, synced_at, last_error_message, server_id
                    FROM offline_sync_history
                    WHERE farm_id = ? AND user_id = ?
                    ORDER BY updated_at DESC
                    LIMIT ?
                    """, (rs, rowNum) -> new SyncHistoryEntry(
                    rs.getObject("operation_id", java.util.UUID.class),
                    rs.getString("entity_type"),
                    rs.getLong("batch_id"),
                    rs.getTimestamp("occurred_at").toInstant(),
                    rs.getTimestamp("queued_at").toInstant(),
                    rs.getTimestamp("updated_at").toInstant(),
                    rs.getString("status"),
                    timestampInstant(rs.getTimestamp("synced_at")),
                    rs.getString("last_error_message"),
                    (Long) rs.getObject("server_id")
            ), farmId, userId, limit);
        } catch (DataAccessException ex) {
            // The local outbox remains the fallback while a deployment is
            // applying or repairing the reviewed history migration.
            return List.of();
        }
    }

    public void record(SyncOperationRequest operation, Long farmId, Long userId, SyncOperationResult result) {
        if (!tableReady()) return;
        String status = switch (result.status()) {
            case "APPLIED", "ALREADY_APPLIED" -> "SYNCED";
            case "RETRYABLE" -> "PENDING";
            default -> "FAILED";
        };
        Instant syncedAt = "SYNCED".equals(status) ? result.serverTime() : null;
        String error = "SYNCED".equals(status) ? null : truncate(result.message());
        try {
            jdbc.update("""
                    INSERT INTO offline_sync_history
                        (operation_id, farm_id, user_id, entity_type, batch_id, occurred_at,
                         queued_at, status, synced_at, server_id, last_error_message)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (operation_id) DO UPDATE SET
                        status = CASE WHEN offline_sync_history.status = 'SYNCED' THEN 'SYNCED' ELSE EXCLUDED.status END,
                        updated_at = now(),
                        synced_at = COALESCE(offline_sync_history.synced_at, EXCLUDED.synced_at),
                        server_id = COALESCE(EXCLUDED.server_id, offline_sync_history.server_id),
                        last_error_message = CASE WHEN offline_sync_history.status = 'SYNCED' THEN NULL ELSE EXCLUDED.last_error_message END
                    WHERE offline_sync_history.farm_id = EXCLUDED.farm_id
                      AND offline_sync_history.user_id = EXCLUDED.user_id
                      AND offline_sync_history.entity_type = EXCLUDED.entity_type
                      AND offline_sync_history.batch_id = EXCLUDED.batch_id
                    """, operation.operationId(), farmId, userId, operation.entityType(), operation.batchId(),
                    Timestamp.from(operation.occurredAt()), Timestamp.from(operation.occurredAt()), status,
                    syncedAt == null ? null : Timestamp.from(syncedAt), result.serverId(), error);
        } catch (DataAccessException ex) {
            // History is observability. A history write must never turn a
            // successfully committed farm operation into a retryable command.
        }
    }

    private boolean tableReady() {
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT to_regclass('offline_sync_history') IS NOT NULL", Boolean.class));
        } catch (DataAccessException ex) {
            return false;
        }
    }

    private static Instant timestampInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String truncate(String value) {
        if (value == null || value.isBlank()) return null;
        return value.length() <= 1000 ? value : value.substring(0, 1000);
    }
}
