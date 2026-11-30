package com.poultryprophet.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class BackgroundSyncControllerSnapshotTest {
    @Test
    void returnsARefreshedScopedSnapshotWithAnAcknowledgedBatchEvent() {
        var commands = mock(BackgroundSyncCommandService.class);
        var snapshots = mock(BackgroundSnapshotService.class);
        var op = new SyncOperationRequest(UUID.randomUUID(), 1, "BATCH_EVENT", 4L, Instant.now(), new ObjectMapper().createObjectNode());
        var result = SyncOperationResult.applied(op.operationId(), 9L);
        var snapshot = mock(BackgroundSnapshotService.Snapshot.class);
        when(commands.execute("cookie", 7L, 12L, op)).thenReturn(result);
        when(snapshots.load("cookie", 7L, 12L, new BackgroundSnapshotService.Descriptor(4L, op.operationId(), "BATCH_EVENT", 9L))).thenReturn(snapshot);
        var response = new BackgroundSyncController(commands, snapshots).sync(new BackgroundSyncController.Request("cookie", 7L, 12L, op));
        assertThat(response.status()).isEqualTo("APPLIED");
        assertThat(response.snapshot()).isSameAs(snapshot);
    }

    @Test
    void doesNotLoadSnapshotsForRejectedCommands() {
        var commands = mock(BackgroundSyncCommandService.class);
        var snapshots = mock(BackgroundSnapshotService.class);
        var op = new SyncOperationRequest(UUID.randomUUID(), 1, "BATCH_EVENT", 4L, Instant.now(), new ObjectMapper().createObjectNode());
        when(commands.execute("cookie", 7L, 12L, op)).thenReturn(SyncOperationResult.rejected(op.operationId(), "invalid"));
        var response = new BackgroundSyncController(commands, snapshots).sync(new BackgroundSyncController.Request("cookie", 7L, 12L, op));
        assertThat(response.status()).isEqualTo("REJECTED");
        assertThat(response.snapshot()).isNull();
        verifyNoInteractions(snapshots);
    }

    @Test
    void returnsSnapshotForAcknowledgedTaskStatus() {
        var commands = mock(BackgroundSyncCommandService.class);
        var snapshots = mock(BackgroundSnapshotService.class);
        var op = new SyncOperationRequest(UUID.randomUUID(), 1, "TASK_STATUS", 0L, Instant.now(), new ObjectMapper().createObjectNode());
        var snapshot = mock(BackgroundSnapshotService.Snapshot.class);
        when(commands.execute("cookie", 7L, 12L, op)).thenReturn(SyncOperationResult.applied(op.operationId(), 9L));
        when(snapshots.load("cookie", 7L, 12L, new BackgroundSnapshotService.Descriptor(0L, op.operationId(), "TASK_STATUS", 9L))).thenReturn(snapshot);
        var response = new BackgroundSyncController(commands, snapshots).sync(new BackgroundSyncController.Request("cookie", 7L, 12L, op));
        assertThat(response.snapshot()).isSameAs(snapshot);
    }
}
