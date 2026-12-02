package com.poultryprophet.event;

public enum EventType {
    /** Legacy ambiguous value retained for read-only reconciliation of existing rows. */
    @Deprecated
    MORTALITY(-1, false, true, true),
    HEALTH_DEATH(-1, true, true, true),
    ACCIDENTAL_DEATH(-1, false, true, true),
    DEATH_UNDER_INVESTIGATION(-1, false, true, true),
    DEATH_SUSPECTED_PREDATION(-1, false, true, true),
    DEATH_CONFIRMED_PREDATION(-1, false, true, true),
    SUSPECTED_PREDATION(-1, false, true),
    CONFIRMED_PREDATION(-1, false, true),
    MISSING(-1, false, true),
    FOUND_RETURNED(1, false, true),
    TRANSFER_OUT(-1, false, true),
    TRANSFER_IN(1, false, true),
    SALE(-1, false, true),
    CULLING(-1, false, true),
    COUNT_CORRECTION(0, false, true),
    HEALTH_CONCERN,
    VACCINE_MEDICINE,
    BEHAVIOR_OBSERVATION;

    private final int populationSign;
    private final boolean healthMortality;
    private final boolean populationLedgerEvent;
    private final boolean deathEvent;

    EventType() {
        this(0, false, false, false);
    }

    EventType(int populationSign, boolean healthMortality, boolean populationLedgerEvent) {
        this(populationSign, healthMortality, populationLedgerEvent, false);
    }

    EventType(int populationSign, boolean healthMortality, boolean populationLedgerEvent, boolean deathEvent) {
        this.populationSign = populationSign;
        this.healthMortality = healthMortality;
        this.populationLedgerEvent = populationLedgerEvent;
        this.deathEvent = deathEvent;
    }

    public boolean isHealthMortality() {
        return healthMortality;
    }

    /** True for population events that represent a bird death, including accidental deaths. */
    public boolean isDeathEvent() {
        return deathEvent;
    }

    public String deathCauseTitle() {
        return switch (this) {
            case HEALTH_DEATH -> "Health-related death";
            case ACCIDENTAL_DEATH -> "Accidental death";
            case DEATH_UNDER_INVESTIGATION -> "Found dead — cause under investigation";
            case DEATH_SUSPECTED_PREDATION -> "Found dead — suspected predation";
            case DEATH_CONFIRMED_PREDATION -> "Found dead — confirmed predation";
            default -> throw new IllegalArgumentException("An editable death cause is required");
        };
    }

    public boolean isEditableDeath() {
        return isDeathEvent() && this != MORTALITY;
    }

    public boolean isPopulationLedgerEvent() {
        return populationLedgerEvent;
    }

    public int populationDelta(int affectedCount, Integer requestedDelta) {
        if (this == COUNT_CORRECTION) {
            if (requestedDelta == null || requestedDelta == 0) {
                throw new IllegalArgumentException("COUNT_CORRECTION requires a non-zero populationDelta");
            }
            return requestedDelta;
        }
        return populationSign * affectedCount;
    }
}
