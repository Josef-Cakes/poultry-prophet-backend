package com.poultryprophet.sync.dto;

import java.util.List;

public record SyncHistoryResponse(List<SyncHistoryEntry> entries) {
}
