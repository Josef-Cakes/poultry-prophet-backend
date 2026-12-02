package com.poultryprophet.event.dto;

import com.poultryprophet.event.EventType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.UUID;

public record UpdateDeathCauseRequest(
        @NotNull EventType eventType,
        @NotNull @PositiveOrZero Integer expectedRevision,
        @NotNull UUID operationId
) {}
