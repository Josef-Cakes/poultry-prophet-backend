package com.poultryprophet.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SyncHistoryServiceTest {
    @Mock private JdbcTemplate jdbc;

    @Test
    void recordsServerOutcomeWhenHistoryMigrationIsAvailable() {
        when(jdbc.queryForObject("SELECT to_regclass('offline_sync_history') IS NOT NULL", Boolean.class)).thenReturn(true);
        var service = new SyncHistoryService(jdbc);
        UUID operationId = UUID.randomUUID();
        var operation = new SyncOperationRequest(operationId, 1, "FARM_INPUT", 7L,
                Instant.parse("2026-11-30T02:00:00Z"), new ObjectMapper().createObjectNode());

        service.record(operation, 2L, 4L, SyncOperationResult.applied(operationId, 41L));

        verify(jdbc).update(org.mockito.ArgumentMatchers.startsWith("INSERT INTO offline_sync_history"), any(Object[].class));
    }

    @Test
    void keepsLocalHistoryAsFallbackBeforeMigrationIsApplied() {
        when(jdbc.queryForObject("SELECT to_regclass('offline_sync_history') IS NOT NULL", Boolean.class)).thenReturn(false);
        var service = new SyncHistoryService(jdbc);

        var entries = service.list(2L, 4L, 40);

        assertTrue(entries.isEmpty());
        verify(jdbc, never()).query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), eq(2L), eq(4L), eq(40));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
