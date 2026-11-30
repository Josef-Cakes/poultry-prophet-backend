package com.poultryprophet.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public record CancelTaskRequest(@NotBlank String reasonCode, @Size(max = 2000) String reason,
                                UUID operationId, Instant occurredAt) {}
