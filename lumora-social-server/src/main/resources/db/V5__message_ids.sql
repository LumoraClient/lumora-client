-- schema version 5: message ids are never given twice (also not after a group with the newest messages was deleted)
-- and a message that is sent again after a restart is recognised by its nonce
CREATE TABLE counters (
    name        VARCHAR(32) PRIMARY KEY,
    value       BIGINT      NOT NULL
);
INSERT INTO counters (name, value)
    SELECT 'next_message_id', 1 + GREATEST((SELECT COALESCE(MAX(id), 0) FROM messages),
                                           (SELECT COALESCE(MAX(last_read), 0) FROM conversation_members));
-- random value the client gives every message it sends; NULL for messages from before
ALTER TABLE messages ADD COLUMN nonce VARCHAR(40);
