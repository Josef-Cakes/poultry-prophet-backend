package com.poultryprophet.sync;

import com.poultryprophet.security.CustomUserDetails;
import com.poultryprophet.sync.BackgroundSnapshotService.Descriptor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/offline")
public class OfflineReconciliationController {
    private final BackgroundSnapshotService snapshots;
    public OfflineReconciliationController(BackgroundSnapshotService snapshots) { this.snapshots = snapshots; }
    public record Request(@NotEmpty @Size(max = 25) List<@Valid Descriptor> operations, boolean scoped) {}

    @PostMapping("/reconcile-snapshot")
    public BackgroundSnapshotService.Snapshot snapshot(@Valid @RequestBody Request request,
                                                        @AuthenticationPrincipal CustomUserDetails principal) {
        return snapshots.forUser(principal.getUser(), request.operations(), request.scoped());
    }
}
