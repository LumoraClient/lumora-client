-- Every statement a server of phase 2 (commit a784ee05, schema version 7) sends, one in a line. Such a server has to
-- work with a newer database as well: never adjust this file to the database, only the database to this file.
SELECT COALESCE(MAX(version), 0) FROM schema_version
INSERT INTO schema_version (version, applied) VALUES (?, ?)
INSERT INTO counters (name, value) VALUES ('server_start', 1) ON CONFLICT (name) DO UPDATE SET value = counters.value + 1 RETURNING value
SELECT pg_try_advisory_lock(?)
SELECT value FROM counters WHERE name = 'server_start' AND value = ? FOR SHARE
SELECT uuid, name, first_seen, last_seen, last_visible, next_folder FROM users
SELECT user_a, user_b, since FROM friendships
SELECT from_uuid, to_uuid, created FROM friend_requests
SELECT from_uuid, to_uuid, COALESCE(expires, created + 604800000) FROM friend_requests
SELECT from_uuid, to_uuid, until FROM friend_request_cooldowns
SELECT blocker, blocked, created FROM blocked_users
SELECT id, name, description, icon, color, owner, created FROM user_groups
SELECT group_id, role_id, name, icon, color, manage FROM group_roles ORDER BY group_id, position
SELECT group_id, uuid, role, joined FROM group_members ORDER BY group_id, position
SELECT id FROM conversations
SELECT conv, uuid, last_read, muted, shown_read FROM conversation_members
SELECT conv, uuid, viewer, shown FROM conversation_shown_reads
SELECT uuid, request_policy, presence_mode, updated, show_badge FROM user_settings
SELECT GREATEST((SELECT COALESCE(MAX(id), 0) + 1 FROM messages), (SELECT value FROM counters WHERE name = 'next_message_id'))
SELECT sender, conv, nonce, id FROM messages WHERE nonce IS NOT NULL AND sent_at > 0 ORDER BY id
SELECT id, conv, sender, body, sent_at, edited_at, deleted FROM (SELECT m.*, row_number() OVER (PARTITION BY conv ORDER BY id DESC) AS rn FROM messages m) t WHERE rn <= ? ORDER BY conv, id
DELETE FROM friend_meta m WHERE NOT EXISTS (SELECT 1 FROM friendships f WHERE f.user_a = LEAST(m.owner, m.friend) AND f.user_b = GREATEST(m.owner, m.friend))
SELECT owner, id, position, color, icon FROM friend_folders
SELECT owner, friend, folder FROM friend_folder_members ORDER BY folder
SELECT owner, friend, favorite, pinned, position, color FROM friend_meta
SELECT uuid, key, level FROM user_privacy
SELECT uuid, player, key, allowed FROM user_privacy_exceptions
SELECT uuid, text, emoji, until, shown_text, shown_emoji, shown_until FROM user_status
SELECT id, reporter, target, reason, text, created, closed, closed_by, note FROM user_reports WHERE status = 'open' OR created > 0
SELECT GREATEST((SELECT COALESCE(MAX(id), 0) + 1 FROM user_reports), (SELECT value FROM counters WHERE name = 'next_report_id'))
SELECT COUNT(*) FROM messages
SELECT uuid, role, status FROM users WHERE role <> 'user' OR status = 'banned'
SELECT uuid, requested, due FROM deletion_jobs
SELECT key, value FROM settings_global
SELECT id, uuid, kind, reason, issued_by, issued, expires, lifted, lifted_by FROM account_sanctions WHERE lifted IS NULL AND (expires IS NULL OR expires > ?)
SELECT role, permission FROM role_permissions WHERE permission LIKE 'lumora.social.%'
SELECT COUNT(*) FROM users
SELECT id, uuid, kind, reason, issued_by, issued, expires, lifted, lifted_by FROM account_sanctions
DELETE FROM settings_global WHERE key = ?
INSERT INTO settings_global (key, value, changed_by, changed) VALUES (?, ?, ?, ?) ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, changed_by = EXCLUDED.changed_by, changed = EXCLUDED.changed
INSERT INTO account_sanctions (uuid, kind, reason, issued_by, issued, expires) VALUES (?, ?, ?, ?, ?, NULLIF(?, 0)) RETURNING id, uuid, kind, reason, issued_by, issued, expires, lifted, lifted_by
UPDATE account_sanctions SET lifted = ?, lifted_by = ? WHERE id = ? AND lifted IS NULL AND (expires IS NULL OR expires > ?)
SELECT id, uuid, kind, reason, issued_by, issued, expires, lifted, lifted_by FROM account_sanctions WHERE uuid = ? ORDER BY issued DESC, id DESC
INSERT INTO deletion_jobs (uuid, requested, due) VALUES (?, ?, ?) ON CONFLICT (uuid) DO NOTHING
DELETE FROM deletion_jobs WHERE uuid = ?
SELECT id, reporter, target, reason, text, created, closed, closed_by, note FROM user_reports
INSERT INTO user_reports (id, reporter, target, reason, text, created) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING
UPDATE counters SET value = GREATEST(value, ?) WHERE name = 'next_report_id'
SELECT id, reporter, target, reason, text, created, closed, closed_by, note FROM user_reports WHERE status = ? AND id < ? ORDER BY id DESC LIMIT ?
UPDATE user_reports SET status = 'closed', closed = ?, closed_by = ?, note = ? WHERE id = ? AND status = 'open' RETURNING id, reporter, target, reason, text, created, closed, closed_by, note
DELETE FROM user_reports WHERE status = 'closed' AND closed < ?
DELETE FROM account_sanctions s WHERE (kind = 'warning' OR lifted IS NOT NULL OR expires <= ?) AND NOT EXISTS (SELECT 1 FROM users u WHERE u.uuid = s.uuid)
SELECT name, first_seen FROM minecraft_accounts WHERE uuid = ? ORDER BY first_seen
SELECT id, conv, sender, body, sent_at, edited_at, deleted FROM messages WHERE sender = ? ORDER BY id
SELECT at, action, target, detail FROM audit_logs WHERE actor = ? ORDER BY id
SELECT id, reporter, target, reason, text, created, closed, closed_by, note FROM user_reports WHERE reporter = ? ORDER BY id
INSERT INTO users (uuid, name, first_seen, last_seen, last_visible, next_folder) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET name = EXCLUDED.name, first_seen = EXCLUDED.first_seen, last_seen = EXCLUDED.last_seen, last_visible = EXCLUDED.last_visible, next_folder = EXCLUDED.next_folder
INSERT INTO user_groups (id, name, description, icon, color, owner, created) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description, icon = EXCLUDED.icon, color = EXCLUDED.color, owner = EXCLUDED.owner
DELETE FROM friendships WHERE user_a = ? AND user_b = ?
DELETE FROM friend_requests WHERE from_uuid = ? AND to_uuid = ?
DELETE FROM blocked_users WHERE blocker = ? AND blocked = ?
DELETE FROM group_roles WHERE group_id = ? AND role_id = ?
DELETE FROM group_members WHERE group_id = ? AND uuid = ?
DELETE FROM conversation_shown_reads WHERE conv = ? AND uuid = ? AND viewer = ?
DELETE FROM conversation_members WHERE conv = ? AND uuid = ?
DELETE FROM user_settings WHERE uuid = ?
DELETE FROM friend_request_cooldowns WHERE from_uuid = ? AND to_uuid = ?
DELETE FROM friend_folder_members WHERE owner = ? AND friend = ? AND folder = CAST(? AS INTEGER)
DELETE FROM friend_meta WHERE owner = ? AND friend = ?
DELETE FROM friend_folders WHERE owner = ? AND id = CAST(? AS INTEGER)
DELETE FROM user_privacy WHERE uuid = ? AND key = ?
DELETE FROM user_privacy_exceptions WHERE uuid = ? AND player = ? AND key = ?
DELETE FROM user_status WHERE uuid = ?
INSERT INTO friendships (user_a, user_b, since) VALUES (?, ?, ?) ON CONFLICT (user_a, user_b) DO UPDATE SET since = EXCLUDED.since
INSERT INTO friend_requests (from_uuid, to_uuid, created, expires) VALUES (?, ?, ?, NULLIF(?, 0)) ON CONFLICT (from_uuid, to_uuid) DO UPDATE SET created = EXCLUDED.created, expires = EXCLUDED.expires
INSERT INTO friend_request_cooldowns (from_uuid, to_uuid, until) VALUES (?, ?, ?) ON CONFLICT (from_uuid, to_uuid) DO UPDATE SET until = EXCLUDED.until
INSERT INTO blocked_users (blocker, blocked, created) VALUES (?, ?, ?) ON CONFLICT (blocker, blocked) DO UPDATE SET created = EXCLUDED.created
INSERT INTO group_roles (group_id, role_id, name, icon, color, manage, position) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (group_id, role_id) DO UPDATE SET name = EXCLUDED.name, icon = EXCLUDED.icon, color = EXCLUDED.color, manage = EXCLUDED.manage, position = EXCLUDED.position
INSERT INTO group_members (group_id, uuid, role, joined, position) VALUES (?, ?, ?, ?, ?) ON CONFLICT (group_id, uuid) DO UPDATE SET role = EXCLUDED.role, joined = EXCLUDED.joined, position = EXCLUDED.position
INSERT INTO conversation_members (conv, uuid, last_read, muted, shown_read) VALUES (?, ?, ?, ?, ?) ON CONFLICT (conv, uuid) DO UPDATE SET last_read = EXCLUDED.last_read, muted = EXCLUDED.muted, shown_read = EXCLUDED.shown_read
INSERT INTO conversation_shown_reads (conv, uuid, viewer, shown) VALUES (?, ?, ?, ?) ON CONFLICT (conv, uuid, viewer) DO UPDATE SET shown = EXCLUDED.shown
INSERT INTO user_settings (uuid, request_policy, presence_mode, updated, show_badge) VALUES (?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET request_policy = EXCLUDED.request_policy, presence_mode = EXCLUDED.presence_mode, updated = EXCLUDED.updated, show_badge = EXCLUDED.show_badge
INSERT INTO friend_folders (owner, id, position, color, icon) VALUES (?, CAST(? AS INTEGER), ?, ?, ?) ON CONFLICT (owner, id) DO UPDATE SET position = EXCLUDED.position, color = EXCLUDED.color, icon = EXCLUDED.icon
INSERT INTO friend_meta (owner, friend, favorite, pinned, position, color) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (owner, friend) DO UPDATE SET favorite = EXCLUDED.favorite, pinned = EXCLUDED.pinned, position = EXCLUDED.position, color = EXCLUDED.color
INSERT INTO friend_folder_members (owner, friend, folder) VALUES (?, ?, CAST(? AS INTEGER)) ON CONFLICT (owner, friend, folder) DO NOTHING
INSERT INTO user_privacy (uuid, key, level) VALUES (?, ?, ?) ON CONFLICT (uuid, key) DO UPDATE SET level = EXCLUDED.level
INSERT INTO user_privacy_exceptions (uuid, player, key, allowed) VALUES (?, ?, ?, ?) ON CONFLICT (uuid, player, key) DO UPDATE SET allowed = EXCLUDED.allowed
INSERT INTO user_status (uuid, text, emoji, until, shown_text, shown_emoji, shown_until) VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET text = EXCLUDED.text, emoji = EXCLUDED.emoji, until = EXCLUDED.until, shown_text = EXCLUDED.shown_text, shown_emoji = EXCLUDED.shown_emoji, shown_until = EXCLUDED.shown_until
UPDATE counters SET value = ? WHERE name = 'next_message_id'
DELETE FROM conversations WHERE id = ?
DELETE FROM user_groups WHERE id = ?
INSERT INTO account_sanctions (uuid, kind, reason, issued) SELECT uuid, 'ban', '', ? FROM users u WHERE uuid = ? AND status = 'banned' AND NOT EXISTS (SELECT 1 FROM account_sanctions s WHERE s.uuid = u.uuid AND s.kind = 'ban' AND s.lifted IS NULL AND s.expires IS NULL)
DELETE FROM account_sanctions WHERE uuid = ? AND (kind = 'warning' OR lifted IS NOT NULL OR expires <= ?)
UPDATE account_sanctions SET issued_by = NULL WHERE issued_by = ?
UPDATE account_sanctions SET lifted_by = NULL WHERE lifted_by = ?
UPDATE settings_global SET changed_by = NULL WHERE changed_by = ?
DELETE FROM user_reports WHERE reporter = ? AND status = 'closed'
UPDATE audit_logs SET detail = NULL WHERE actor = ? AND action ~ '^(login$|launcher_|addon_|build_)'
UPDATE audit_logs SET actor = NULL WHERE actor = ?
UPDATE audit_logs SET target = NULL WHERE target = ?
DELETE FROM conversations WHERE kind = 'dm' AND (id LIKE ? OR id LIKE ?)
UPDATE user_groups g SET owner = (SELECT m.uuid FROM group_members m WHERE m.group_id = g.id AND m.uuid <> g.owner ORDER BY m.position LIMIT 1) WHERE owner = ? AND EXISTS (SELECT 1 FROM group_members m WHERE m.group_id = g.id AND m.uuid <> g.owner)
DELETE FROM user_groups WHERE owner = ?
DELETE FROM users WHERE uuid = ?
INSERT INTO conversations (id, kind, created) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING
INSERT INTO messages (id, conv, sender, body, sent_at, edited_at, deleted, nonce) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING
UPDATE messages SET body = ?, edited_at = ?, deleted = ? WHERE id = ?
INSERT INTO minecraft_accounts (uuid, name, first_seen) VALUES (?, ?, ?) ON CONFLICT (uuid, name) DO NOTHING
INSERT INTO audit_logs (at, actor, action, target, detail) VALUES (?, ?, ?, ?, ?)
SELECT build_id, build_number, version, status, recommended, commit_hash, created, data_schema_version, minecraft_versions, description, notes, known_bugs FROM builds
SELECT CASE WHEN u.status = 'banned' OR EXISTS (SELECT 1 FROM account_sanctions s WHERE s.uuid = u.uuid AND s.kind = 'ban' AND s.lifted IS NULL AND (s.expires IS NULL OR s.expires > ?)) THEN 'user' ELSE u.role END FROM users u WHERE u.uuid = ?
SELECT permission FROM role_permissions WHERE role = ?
SELECT name, permission FROM release_tokens WHERE token_hash = ? AND expires > ?
DELETE FROM release_tokens WHERE name = ?
INSERT INTO release_tokens (token_hash, name, permission, created, expires) VALUES (?, ?, ?, ?, ?)
UPDATE users SET role = ? WHERE uuid = ?
UPDATE users SET status = ? WHERE uuid = ?
SELECT manifest, signature FROM builds WHERE channel = ? AND build_id = ? AND (? OR status <> 'draft')
SELECT DISTINCT b.channel FROM build_files f JOIN builds b USING (channel, build_id) WHERE f.sha256 = ? AND b.status <> 'draft'
SELECT size FROM release_files WHERE sha256 = ?
INSERT INTO release_files (sha256, size, added) VALUES (?, ?, ?) ON CONFLICT (sha256) DO UPDATE SET added = excluded.added
DELETE FROM release_files r WHERE added < ? AND NOT EXISTS (SELECT 1 FROM build_files f WHERE f.sha256 = r.sha256) AND NOT EXISTS (SELECT 1 FROM launcher_files l WHERE l.sha256 = r.sha256) AND NOT EXISTS (SELECT 1 FROM addon_versions a WHERE a.sha256 = r.sha256) AND NOT EXISTS (SELECT 1 FROM addons i WHERE i.icon = r.sha256) RETURNING sha256
SELECT build_id FROM builds WHERE channel = 'snapshot' ORDER BY build_number DESC LIMIT 1
SELECT build_id FROM builds WHERE channel = 'snapshot' AND build_number <= ?
DELETE FROM build_files WHERE channel = 'snapshot' AND build_id = ?
DELETE FROM builds WHERE channel = 'snapshot' AND build_id = ?
SELECT version, prerelease, status, notes FROM launcher_releases WHERE ? OR status = 'active' ORDER BY registered DESC LIMIT 20
SELECT name, size FROM launcher_files JOIN release_files USING (sha256) WHERE version = ? ORDER BY name
SELECT sums, signature FROM launcher_releases WHERE version = ? AND (? OR status = 'active')
SELECT sha256 FROM launcher_files JOIN launcher_releases USING (version) WHERE version = ? AND name = ? AND (? OR status = 'active')
SELECT sums, status FROM launcher_releases WHERE version = ? FOR UPDATE
SELECT sha256 FROM release_files WHERE sha256 = ?
DELETE FROM launcher_releases WHERE version = ? AND status = 'draft'
INSERT INTO launcher_releases (version, prerelease, status, notes, sums, signature, registered) VALUES (?, ?, 'draft', ?, ?, ?, ?)
INSERT INTO launcher_files (version, name, sha256) VALUES (?, ?, ?)
UPDATE launcher_releases SET status = ? WHERE version = ?
SELECT a.id, a.icon, a.created, a.downloads, v.descriptor, v.sha256, f.size, v.statement, v.signature, v.notes, v.status, v.published FROM addons a JOIN addon_versions v ON v.addon = a.id JOIN release_files f ON f.sha256 = v.sha256 WHERE ? OR v.status = 'active' ORDER BY a.id
SELECT sha256 FROM addon_versions WHERE addon = ? AND version = ? AND status = 'active'
UPDATE addons SET downloads = downloads + 1 WHERE id = ?
SELECT icon FROM addons a WHERE id = ? AND icon IS NOT NULL AND EXISTS (SELECT 1 FROM addon_versions v WHERE v.addon = a.id AND v.status = 'active')
INSERT INTO addons (id, created) VALUES (?, ?) ON CONFLICT DO NOTHING
SELECT id FROM addons WHERE id = ? FOR UPDATE
SELECT sha256 FROM addon_versions WHERE addon = ? AND version = ?
SELECT version FROM addon_versions WHERE addon = ?
INSERT INTO addon_versions (addon, version, descriptor, sha256, statement, signature, status, published) VALUES (?, ?, ?, ?, ?, ?, 'active', ?)
UPDATE addon_versions SET notes = ? WHERE addon = ? AND version = ?
UPDATE addons SET icon = ? WHERE id = ?
UPDATE addon_versions SET status = ? WHERE addon = ? AND version = ?
SELECT build_id FROM builds WHERE (channel = 'snapshot' AND build_number > ?) OR (channel = 'production' AND status <> 'draft' AND build_number >= ?) LIMIT 1
SELECT manifest, build_number FROM builds WHERE channel = ? AND (build_id = ? OR build_number = ?)
INSERT INTO builds (channel, build_id, build_number, version, commit_hash, created, data_schema_version, minecraft_versions, manifest, signature, status, registered) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
INSERT INTO build_files (channel, build_id, path, sha256) VALUES (?, ?, ?, ?)
UPDATE builds SET recommended = FALSE WHERE channel = ? AND recommended AND build_number < (SELECT build_number FROM builds WHERE channel = ? AND build_id = ?)
UPDATE builds SET description = ? WHERE channel = ? AND build_id = ?
UPDATE builds SET notes = ? WHERE channel = ? AND build_id = ?
UPDATE builds SET known_bugs = ? WHERE channel = ? AND build_id = ?
SELECT status FROM builds WHERE channel = ? AND build_id = ? FOR UPDATE
UPDATE builds SET status = ?, recommended = recommended AND ? = 'active' WHERE channel = ? AND build_id = ?
SELECT build_number FROM builds WHERE channel = ? AND build_id = ?
SELECT build_id FROM builds WHERE channel = ? AND build_id = ? AND status = 'active' FOR UPDATE
UPDATE builds SET recommended = FALSE WHERE channel = ? AND recommended
UPDATE builds SET recommended = TRUE WHERE channel = ? AND build_id = ?
SELECT build_id, build_number, version, status, recommended, commit_hash, created, data_schema_version, minecraft_versions, description, notes, known_bugs FROM builds WHERE channel = ? AND (? OR status <> 'draft') ORDER BY build_number DESC
SELECT build_id, build_number, version, status, recommended, commit_hash, created, data_schema_version, minecraft_versions, description, notes, known_bugs FROM builds WHERE channel = ? AND build_id = ? AND (? OR status <> 'draft')
SELECT build_id, build_number, version, status, recommended, commit_hash, created, data_schema_version, minecraft_versions, description, notes, known_bugs FROM builds WHERE channel = ? AND status = 'active' ORDER BY recommended DESC, build_number DESC LIMIT 1
