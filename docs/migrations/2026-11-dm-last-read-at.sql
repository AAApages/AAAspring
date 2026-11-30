-- DM "Seen <time>": remember when each participant's read marker last moved forward.
-- spring.jpa.hibernate.ddl-auto=none, so this column is NOT created automatically.
-- Nullable: rows saved before this change keep NULL and the page shows "Seen" with no time.
-- Run once per database (SQLite will error with "duplicate column name" if it already ran).
ALTER TABLE direct_message_read_state ADD COLUMN last_read_at TIMESTAMP;
-- MySQL equivalent (production, if it runs MySQL):
--   ALTER TABLE direct_message_read_state ADD COLUMN last_read_at TIMESTAMP NULL;
