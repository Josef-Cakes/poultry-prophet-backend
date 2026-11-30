package com.poultryprophet.sync;

import com.poultryprophet.sync.dto.SyncOperationRequest;
import com.poultryprophet.sync.dto.SyncOperationResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class BackgroundSyncController {
    private final BackgroundSyncCommandService commands;
    private final BackgroundSnapshotService snapshots;
    public BackgroundSyncController(BackgroundSyncCommandService commands, BackgroundSnapshotService snapshots) {
        this.commands = commands;
        this.snapshots = snapshots;
    }

    public record Request(@NotBlank String refreshToken, @NotNull @Positive Long expectedUserId,
                          @NotNull @Positive Long expectedFarmId, @NotNull @Valid SyncOperationRequest operation) {}
    public record Response(UUID operationId, String status, Long serverId, Instant serverTime,
                           String message, Long programId, BackgroundSnapshotService.Snapshot snapshot) {}

    @PostMapping("/background-sync")
    public Response sync(@Valid @RequestBody Request request) {
        SyncOperationResult result = commands.execute(request.refreshToken(), request.expectedUserId(), request.expectedFarmId(), request.operation());
        boolean acknowledged = "APPLIED".equals(result.status()) || "ALREADY_APPLIED".equals(result.status());
        var snapshot = acknowledged ? snapshots.load(request.refreshToken(), request.expectedUserId(), request.expectedFarmId(),
                new BackgroundSnapshotService.Descriptor(request.operation().batchId(), request.operation().operationId(), request.operation().entityType(), result.serverId())) : null;
        return new Response(result.operationId(), result.status(), result.serverId(), result.serverTime(), result.message(), result.programId(), snapshot);
    }
}
