ALTER TABLE messages ADD COLUMN edited_at INTEGER;

CREATE INDEX IF NOT EXISTS idx_reminders_status_updated
ON reminders(status, updated_at);
