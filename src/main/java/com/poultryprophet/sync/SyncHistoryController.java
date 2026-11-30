package com.poultryprophet.sync;

import com.poultryprophet.security.CustomUserDetails;
import com.poultryprophet.sync.dto.SyncHistoryResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/sync/v2")
public class SyncHistoryController {
    private final SyncHistoryService history;

    public SyncHistoryController(SyncHistoryService history) {
        this.history = history;
    }

    @GetMapping("/history")
    public SyncHistoryResponse history(
            @RequestParam(defaultValue = "40") int limit,
            @AuthenticationPrincipal CustomUserDetails principal) {
        return new SyncHistoryResponse(history.list(principal.getFarmId(), principal.getId(), limit));
    }
}
