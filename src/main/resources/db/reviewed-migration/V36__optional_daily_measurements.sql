-- Match the existing physical column names used by the current Hibernate mapping.
-- Missing observations remain NULL rather than inventing zero measurements.
-- Fail atomically if the target does not have the expected columns.
DO $$
BEGIN
    IF (SELECT count(*) FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'daily_record'
          AND column_name IN ('temperaturec', 'feed_intakeg', 'water_intake_ml')
          AND data_type = 'double precision') <> 3 THEN
        RAISE EXCEPTION 'Unexpected daily_record measurement columns; audit the schema before V36';
    END IF;
END $$;

ALTER TABLE public.daily_record ALTER COLUMN temperaturec DROP NOT NULL;
ALTER TABLE public.daily_record ALTER COLUMN feed_intakeg DROP NOT NULL;
ALTER TABLE public.daily_record ALTER COLUMN water_intake_ml DROP NOT NULL;
