ALTER TABLE reminders ADD COLUMN repeat_days INTEGER NOT NULL DEFAULT 0;
ALTER TABLE reminders ADD COLUMN time_zone TEXT NOT NULL DEFAULT 'UTC';
ALTER TABLE reminders ADD COLUMN next_due_at INTEGER;

CREATE INDEX IF NOT EXISTS idx_reminders_next_repeat
ON reminders(repeat_days, next_due_at);