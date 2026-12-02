package com.poultryprophet.event;

public record DeathCauseChangedEvent(Long eventId, EventType cause, String title) {}
