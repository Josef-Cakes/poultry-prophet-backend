-- Preserve task and completion history when a manager removes a task from lists.
ALTER TABLE public.handler_task ADD COLUMN deleted_at timestamp with time zone;
ALTER TABLE public.handler_task ADD COLUMN deleted_by bigint;
