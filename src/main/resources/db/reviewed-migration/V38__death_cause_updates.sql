-- Preserve original reports and signed population effects when a cause is revised.
ALTER TABLE batch_event
    ADD COLUMN IF NOT EXISTS death_cause_revision integer NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS original_death_type varchar(255),
    ADD COLUMN IF NOT EXISTS original_death_title varchar(255);

ALTER TABLE batch_event DROP CONSTRAINT IF EXISTS batch_event_event_type_check;
ALTER TABLE batch_event
    ADD CONSTRAINT batch_event_event_type_check
    CHECK (event_type IN (
        'MORTALITY',
        'HEALTH_DEATH',
        'ACCIDENTAL_DEATH',
        'DEATH_UNDER_INVESTIGATION',
        'DEATH_SUSPECTED_PREDATION',
        'DEATH_CONFIRMED_PREDATION',
        'SUSPECTED_PREDATION',
        'CONFIRMED_PREDATION',
        'MISSING',
        'FOUND_RETURNED',
        'TRANSFER_OUT',
        'TRANSFER_IN',
        'SALE',
        'CULLING',
        'COUNT_CORRECTION',
        'HEALTH_CONCERN',
        'VACCINE_MEDICINE',
        'BEHAVIOR_OBSERVATION'
    ));
