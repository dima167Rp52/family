CREATE TABLE IF NOT EXISTS attachments (
  id TEXT PRIMARY KEY,
  family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE,
  object_key TEXT NOT NULL UNIQUE,
  file_name TEXT NOT NULL,
  mime_type TEXT NOT NULL,
  size INTEGER NOT NULL,
  uploaded_by_uid TEXT NOT NULL REFERENCES users(id),
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS push_tokens (
  token TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at INTEGER NOT NULL
);

ALTER TABLE messages ADD COLUMN attachment_id TEXT REFERENCES attachments(id);

CREATE INDEX IF NOT EXISTS idx_attachments_family ON attachments(family_id, created_at);
CREATE INDEX IF NOT EXISTS idx_push_tokens_user ON push_tokens(user_id);
