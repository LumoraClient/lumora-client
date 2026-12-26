package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lumora.api.Version;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Builds, launcher versions, roles and pipeline tokens in PostgreSQL ({@code db/V2__releases.sql}, {@code V3__launcher.sql},
 * {@code V4__addons.sql}). It has its own connection, so a busy
 * release never delays the chat. {@link PgStore} runs the migrations before this is used.
 */
final class ReleaseStore implements AutoCloseable {
    static final String SNAPSHOT_ACCESS = "lumora.channel.snapshot.access";
    static final String UPLOAD = "lumora.release.upload";
    static final String MANAGE = "lumora.release.manage";
    static final Set<String> ROLES = Set.of("user", "lac_plus", "gremium", "team", "founder");
    static final Set<String> STATUS = Set.of("active", "deprecated", "withdrawn", "blocked", "archived");

    private static final String INFO = "SELECT build_id, build_number, version, status, recommended, commit_hash, created, "
            + "data_schema_version, minecraft_versions, description, notes, known_bugs FROM builds ";

    private final String url;
    private final Properties props = new Properties();
    private Connection db;

    ReleaseStore(String url, String user, String password) {
        this.url = url;
        if (user != null) {
            props.setProperty("user", user);
        }
        if (password != null) {
            props.setProperty("password", password);
        }
        props.setProperty("ApplicationName", "lumora-releases");
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    /** One transaction. */
    private synchronized <T> T tx(Work<T> work) throws SQLException {
        if (db == null || !db.isValid(3)) {
            close();
            db = DriverManager.getConnection(url, props);
            db.setAutoCommit(false);
        }
        try {
            T r = work.run(db);
            db.commit();
            return r;
        } catch (SQLException | RuntimeException e) {
            try {
                db.rollback();
            } catch (SQLException ignored) {
                // a fresh connection next time
            }
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        if (db != null) {
            try {
                db.close();
            } catch (SQLException ignored) {
                // already broken
            }
            db = null;
        }
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        for (int i = 0; i < args.length; i++) {
            ps.setObject(i + 1, args[i]);
        }
        return ps;
    }

    private static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args)) {
            return ps.executeUpdate();
        }
    }

    private static List<String> strings(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args); ResultSet rs = ps.executeQuery()) {
            List<String> out = new ArrayList<>();
            while (rs.next()) {
                out.add(rs.getString(1).strip());
            }
            return out;
        }
    }

    // ---------------------------------------------------------------- who may do what

    /** The role of an account; someone who never used Lumora Social or is banned has the normal one. */
    String role(String uuid) throws SQLException {
        return tx(c -> strings(c, "SELECT CASE WHEN status = 'banned' THEN 'user' ELSE role END FROM users WHERE uuid = ?", uuid))
                .stream().findFirst().orElse("user");
    }

    Set<String> permissions(String role) throws SQLException {
        return new HashSet<>(tx(c -> strings(c, "SELECT permission FROM role_permissions WHERE role = ?", role)));
    }

    /** Name and permission of a pipeline token, or null. */
    String[] token(String hash, long now) throws SQLException {
        return tx(c -> {
            try (PreparedStatement ps = prepare(c, "SELECT name, permission FROM release_tokens WHERE token_hash = ? AND expires > ?", hash, now);
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new String[]{rs.getString(1), rs.getString(2)} : null;
            }
        });
    }

    /** A new token replaces the one of the same name. */
    void saveToken(String hash, String name, String permission, long now, long expires) throws SQLException {
        tx(c -> {
            update(c, "DELETE FROM release_tokens WHERE name = ?", name);
            update(c, "INSERT INTO release_tokens (token_hash, name, permission, created, expires) VALUES (?, ?, ?, ?, ?)", hash, name, permission, now, expires);
            return audit(c, null, "release_token", name, permission);
        });
    }

    /** @param player UUID without dashes: names can change hands. Returns false if the account is unknown. */
    boolean setRole(String player, String role) throws SQLException {
        return tx(c -> {
            boolean ok = update(c, "UPDATE users SET role = ? WHERE uuid = ?", role, player) == 1;
            if (ok) {
                audit(c, null, "set_role", player, role);
            }
            return ok;
        });
    }

    /** Bans an account from Lumora Social or lifts the ban; false if the account does not exist. */
    boolean setBanned(String player, boolean banned) throws SQLException {
        return tx(c -> {
            boolean ok = update(c, "UPDATE users SET status = ? WHERE uuid = ?", banned ? "banned" : "active", player) == 1;
            if (ok) {
                audit(c, null, banned ? "ban" : "unban", player, null);
            }
            return ok;
        });
    }

    private static Void audit(Connection c, String actor, String action, String target, String detail) throws SQLException {
        update(c, "INSERT INTO audit_logs (at, actor, action, target, detail) VALUES (?, ?, ?, ?, ?)",
                System.currentTimeMillis(), actor, action, target, detail == null ? null : detail.substring(0, Math.min(500, detail.length())));
        return null;
    }

    // ---------------------------------------------------------------- reading

    private static JsonObject info(ResultSet rs) throws SQLException {
        JsonObject o = new JsonObject();
        o.addProperty("buildId", rs.getString(1));
        o.addProperty("buildNumber", rs.getLong(2));
        o.addProperty("version", rs.getString(3));
        o.addProperty("status", rs.getString(4));
        o.addProperty("recommended", rs.getBoolean(5));
        o.addProperty("commit", rs.getString(6));
        o.addProperty("created", rs.getString(7));
        o.addProperty("dataSchemaVersion", rs.getInt(8));
        o.add("minecraftVersions", JsonParser.parseString(rs.getString(9)));
        o.addProperty("description", rs.getString(10));
        o.addProperty("notes", rs.getString(11));
        o.add("knownBugs", JsonParser.parseString(rs.getString(12)));
        return o;
    }

    private JsonArray infos(String where, Object... args) throws SQLException {
        return tx(c -> {
            try (PreparedStatement ps = prepare(c, INFO + where, args); ResultSet rs = ps.executeQuery()) {
                JsonArray out = new JsonArray();
                while (rs.next()) {
                    out.add(info(rs));
                }
                return out;
            }
        });
    }

    /** All builds of a channel, newest first; withdrawn and blocked ones too, so launchers learn about it. */
    JsonArray builds(String channel, boolean drafts) throws SQLException {
        return infos("WHERE channel = ? AND (? OR status <> 'draft') ORDER BY build_number DESC", channel, drafts);
    }

    JsonObject build(String channel, String id, boolean drafts) throws SQLException {
        JsonArray a = infos("WHERE channel = ? AND build_id = ? AND (? OR status <> 'draft')", channel, id, drafts);
        return a.isEmpty() ? null : a.get(0).getAsJsonObject();
    }

    /** The recommended build, otherwise the active one with the highest number (as in the launcher). */
    JsonObject latest(String channel) throws SQLException {
        JsonArray a = infos("WHERE channel = ? AND status = 'active' ORDER BY recommended DESC, build_number DESC LIMIT 1", channel);
        return a.isEmpty() ? null : a.get(0).getAsJsonObject();
    }

    record Signed(byte[] manifest, String signature) {
    }

    Signed manifest(String channel, String id, boolean drafts) throws SQLException {
        return tx(c -> {
            try (PreparedStatement ps = prepare(c, "SELECT manifest, signature FROM builds WHERE channel = ? AND build_id = ? AND (? OR status <> 'draft')", channel, id, drafts);
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Signed(rs.getBytes(1), rs.getString(2)) : null;
            }
        });
    }

    /** Channels in which a published build has this file. */
    Set<String> channelsOf(String sha256) throws SQLException {
        return new HashSet<>(tx(c -> strings(c, "SELECT DISTINCT b.channel FROM build_files f JOIN builds b USING (channel, build_id) "
                + "WHERE f.sha256 = ? AND b.status <> 'draft'", sha256)));
    }

    // ---------------------------------------------------------------- publishing

    long fileSize(String sha256) throws SQLException {
        return tx(c -> strings(c, "SELECT size FROM release_files WHERE sha256 = ?", sha256)).stream().mapToLong(Long::parseLong).findFirst().orElse(-1);
    }

    /** Also for a file that is already there: {@link #cleanUp} leaves alone what was just asked for or uploaded. */
    void addFile(String sha256, long size) throws SQLException {
        tx(c -> update(c, "INSERT INTO release_files (sha256, size, added) VALUES (?, ?, ?) ON CONFLICT (sha256) DO UPDATE SET added = excluded.added",
                sha256, size, System.currentTimeMillis()));
    }

    /**
     * Forgets every file that nothing uses any more. Files added after {@code before} stay: their build may be about to
     * be registered.
     *
     * @return the forgotten files, to be deleted from the disk
     */
    List<String> cleanUp(long before) throws SQLException {
        return tx(c -> strings(c, "DELETE FROM release_files r WHERE added < ? AND NOT EXISTS (SELECT 1 FROM build_files f WHERE f.sha256 = r.sha256) "
                + "AND NOT EXISTS (SELECT 1 FROM launcher_files l WHERE l.sha256 = r.sha256) "
                + "AND NOT EXISTS (SELECT 1 FROM addon_versions a WHERE a.sha256 = r.sha256) AND NOT EXISTS (SELECT 1 FROM addons i WHERE i.icon = r.sha256) RETURNING sha256", before));
    }

    /** The id of the open snapshot, or null: the next upload goes there. */
    String openSnapshot() throws SQLException {
        return tx(ReleaseStore::openSnapshot);
    }

    private static String openSnapshot(Connection c) throws SQLException {
        return strings(c, "SELECT build_id FROM builds WHERE channel = 'snapshot' ORDER BY build_number DESC LIMIT 1").stream().findFirst().orElse(null);
    }

    /** Snapshots up to this build number are gone: their content is released or replaced by newer content. */
    private static void forgetSnapshots(Connection c, long number, String actor, String why) throws SQLException {
        for (String id : strings(c, "SELECT build_id FROM builds WHERE channel = 'snapshot' AND build_number <= ?", number)) {
            update(c, "DELETE FROM build_files WHERE channel = 'snapshot' AND build_id = ?", id);
            update(c, "DELETE FROM builds WHERE channel = 'snapshot' AND build_id = ?", id);
            audit(c, actor, "build_cleanup", "snapshot/" + id, why);
        }
    }

    // ---------------------------------------------------------------- the launcher itself

    /** Versions of the launcher, the latest registered first. Without {@code all} only the released ones. */
    JsonArray launchers(boolean all) throws SQLException {
        return tx(c -> {
            JsonArray out = new JsonArray();
            try (PreparedStatement ps = prepare(c, "SELECT version, prerelease, status, notes FROM launcher_releases WHERE ? OR status = 'active' "
                    + "ORDER BY registered DESC LIMIT 20", all); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("version", rs.getString(1));
                    o.addProperty("prerelease", rs.getBoolean(2));
                    o.addProperty("status", rs.getString(3));
                    o.addProperty("notes", rs.getString(4));
                    out.add(o);
                }
            }
            for (var e : out) {
                JsonArray files = new JsonArray();
                try (PreparedStatement ps = prepare(c, "SELECT name, size FROM launcher_files JOIN release_files USING (sha256) WHERE version = ? ORDER BY name",
                        e.getAsJsonObject().get("version").getAsString()); ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        JsonObject o = new JsonObject();
                        o.addProperty("name", rs.getString(1));
                        o.addProperty("size", rs.getLong(2));
                        files.add(o);
                    }
                }
                e.getAsJsonObject().add("files", files);
            }
            return out;
        });
    }

    /** The signed list of checksums of a version, or null. */
    Signed launcherSums(String version, boolean all) throws SQLException {
        return tx(c -> {
            try (PreparedStatement ps = prepare(c, "SELECT sums, signature FROM launcher_releases WHERE version = ? AND (? OR status = 'active')", version, all);
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Signed(rs.getBytes(1), rs.getString(2)) : null;
            }
        });
    }

    /** Hash of a file of a version, or null. */
    String launcherFile(String version, String name, boolean all) throws SQLException {
        return tx(c -> strings(c, "SELECT sha256 FROM launcher_files JOIN launcher_releases USING (version) WHERE version = ? AND name = ? AND (? OR status = 'active')",
                version, name, all)).stream().findFirst().orElse(null);
    }

    /** Registers a version as a draft. A draft of the same version is replaced, a released one never changes. */
    Registered registerLauncher(String version, boolean prerelease, String notes, Signed sums, Map<String, String> files, String actor, String by) throws SQLException {
        return tx(c -> {
            try (PreparedStatement ps = prepare(c, "SELECT sums, status FROM launcher_releases WHERE version = ? FOR UPDATE", version); ResultSet rs = ps.executeQuery()) {
                if (rs.next() && !rs.getString(2).equals("draft")) {
                    return java.util.Arrays.equals(rs.getBytes(1), sums.manifest()) ? Registered.SAME : Registered.CONFLICT;
                }
            }
            for (String sha256 : files.values()) {
                if (strings(c, "SELECT sha256 FROM release_files WHERE sha256 = ?", sha256).isEmpty()) {
                    return Registered.FILE_MISSING;
                }
            }
            update(c, "DELETE FROM launcher_releases WHERE version = ? AND status = 'draft'", version);
            update(c, "INSERT INTO launcher_releases (version, prerelease, status, notes, sums, signature, registered) VALUES (?, ?, 'draft', ?, ?, ?, ?)",
                    version, prerelease, notes, sums.manifest(), sums.signature(), System.currentTimeMillis());
            for (Map.Entry<String, String> f : files.entrySet()) {
                update(c, "INSERT INTO launcher_files (version, name, sha256) VALUES (?, ?, ?)", version, f.getKey(), f.getValue());
            }
            audit(c, actor, "launcher_register", version, by);
            return Registered.NEW;
        });
    }

    boolean setLauncherStatus(String version, String status, String actor, String by) throws SQLException {
        return tx(c -> {
            boolean ok = update(c, "UPDATE launcher_releases SET status = ? WHERE version = ?", status, version) == 1;
            if (ok) {
                audit(c, actor, "launcher_status", version, by + ": " + status);
            }
            return ok;
        });
    }

    // ---------------------------------------------------------------- addon store

    /**
     * The addons with their versions, the newest version first. Without {@code all} only released versions; an addon
     * without one is not in the list.
     */
    JsonArray addons(boolean all) throws SQLException {
        Map<String, JsonObject> addons = new LinkedHashMap<>();
        Map<String, List<JsonObject>> versions = new LinkedHashMap<>();
        tx(c -> {
            try (PreparedStatement ps = prepare(c, "SELECT a.id, a.icon, a.created, a.downloads, v.descriptor, v.sha256, f.size, v.statement, v.signature, "
                    + "v.notes, v.status, v.published FROM addons a JOIN addon_versions v ON v.addon = a.id JOIN release_files f ON f.sha256 = v.sha256 "
                    + "WHERE ? OR v.status = 'active' ORDER BY a.id", all); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (!addons.containsKey(id)) {
                        JsonObject a = new JsonObject();
                        a.addProperty("id", id);
                        a.addProperty("icon", rs.getString(2));
                        a.addProperty("created", rs.getLong(3));
                        a.addProperty("downloads", rs.getLong(4));
                        addons.put(id, a);
                        versions.put(id, new ArrayList<>());
                    }
                    JsonObject v = JsonParser.parseString(rs.getString(5)).getAsJsonObject();
                    v.addProperty("sha256", rs.getString(6));
                    v.addProperty("size", rs.getLong(7));
                    v.addProperty("statement", Base64.getEncoder().encodeToString(rs.getBytes(8)));
                    v.addProperty("signature", rs.getString(9));
                    v.addProperty("notes", rs.getString(10));
                    v.addProperty("status", rs.getString(11));
                    v.addProperty("published", rs.getLong(12));
                    versions.get(id).add(v);
                }
            }
            return null;
        });
        JsonArray out = new JsonArray();
        addons.forEach((id, a) -> {
            List<JsonObject> list = versions.get(id);
            list.sort(Comparator.comparing((JsonObject v) -> Version.parse(v.get("version").getAsString())).reversed());
            a.addProperty("updated", list.stream().mapToLong(v -> v.get("published").getAsLong()).max().orElse(0));
            JsonArray vs = new JsonArray();
            for (JsonObject v : list) {
                v.remove("id");
                // what the addon is called: as in its newest version
                for (String k : new String[]{"name", "description", "authors"}) {
                    JsonElement e = v.remove(k);
                    if (!a.has(k)) {
                        a.add(k, e);
                    }
                }
                vs.add(v);
            }
            a.add("versions", vs);
            out.add(a);
        });
        return out;
    }

    /** Hash of the jar of a released version, or null; counts the download if asked to. */
    String addonFile(String id, String version, boolean count) throws SQLException {
        return tx(c -> {
            String sha256 = strings(c, "SELECT sha256 FROM addon_versions WHERE addon = ? AND version = ? AND status = 'active'", id, version)
                    .stream().findFirst().orElse(null);
            if (sha256 != null && count) {
                update(c, "UPDATE addons SET downloads = downloads + 1 WHERE id = ?", id);
            }
            return sha256;
        });
    }

    /** Hash of the picture of an addon that has a released version, or null. */
    String addonIcon(String id) throws SQLException {
        return tx(c -> strings(c, "SELECT icon FROM addons a WHERE id = ? AND icon IS NOT NULL AND EXISTS "
                + "(SELECT 1 FROM addon_versions v WHERE v.addon = a.id AND v.status = 'active')", id)).stream().findFirst().orElse(null);
    }

    /**
     * Publishes a version at once. A published version never changes its file; publishing the same file again only
     * renews the notes and the picture.
     *
     * @param notes null = unchanged
     * @param icon  null = unchanged
     */
    Registered publishAddon(JsonObject descriptor, String sha256, Signed statement, String notes, String icon, String actor, String by) throws SQLException {
        String id = descriptor.get("id").getAsString();
        String version = descriptor.get("version").getAsString();
        return tx(c -> {
            for (String f : icon == null ? List.of(sha256) : List.of(sha256, icon)) {
                if (strings(c, "SELECT sha256 FROM release_files WHERE sha256 = ?", f).isEmpty()) {
                    return Registered.FILE_MISSING;
                }
            }
            long now = System.currentTimeMillis();
            update(c, "INSERT INTO addons (id, created) VALUES (?, ?) ON CONFLICT DO NOTHING", id, now);
            strings(c, "SELECT id FROM addons WHERE id = ? FOR UPDATE", id); // one publication of an addon at a time
            List<String> old = strings(c, "SELECT sha256 FROM addon_versions WHERE addon = ? AND version = ?", id, version);
            if (!old.isEmpty() && !old.get(0).equals(sha256)) {
                return Registered.CONFLICT;
            }
            if (old.isEmpty()) {
                // "1.2" and "1.2.0" are the same version for the client
                Version v = Version.parse(version);
                for (String other : strings(c, "SELECT version FROM addon_versions WHERE addon = ?", id)) {
                    if (Version.parse(other).compareTo(v) == 0) {
                        return Registered.CONFLICT;
                    }
                }
                update(c, "INSERT INTO addon_versions (addon, version, descriptor, sha256, statement, signature, status, published) VALUES (?, ?, ?, ?, ?, ?, 'active', ?)",
                        id, version, descriptor.toString(), sha256, statement.manifest(), statement.signature(), now);
            }
            if (notes != null) {
                update(c, "UPDATE addon_versions SET notes = ? WHERE addon = ? AND version = ?", notes, id, version);
            }
            if (icon != null) {
                update(c, "UPDATE addons SET icon = ? WHERE id = ?", icon, id);
            }
            audit(c, actor, "addon_publish", id + "/" + version, by);
            return old.isEmpty() ? Registered.NEW : Registered.SAME;
        });
    }

    /** Takes a version out of the store or puts it back. */
    boolean setAddonStatus(String id, String version, String status, String actor, String by) throws SQLException {
        return tx(c -> {
            boolean ok = update(c, "UPDATE addon_versions SET status = ? WHERE addon = ? AND version = ?", status, id, version) == 1;
            if (ok) {
                audit(c, actor, "addon_status", id + "/" + version, by + ": " + status);
            }
            return ok;
        });
    }

    enum Registered { NEW, SAME, SUPERSEDED, CONFLICT, SNAPSHOT_OPEN, FILE_MISSING }

    /**
     * Registers a build with all its files. A production build is never changed. There is at most one snapshot, and it is
     * open until its version is released: newer content replaces it under its id, another id is refused. A snapshot
     * older than the open one or than the released version is left out (two pipelines may finish in the other order).
     */
    Registered register(ReleaseManifest m, byte[] manifest, String signature, String status, JsonObject texts, String actor, String by) throws SQLException {
        return tx(c -> {
            boolean snapshot = m.channel.equals("snapshot");
            if (snapshot && !strings(c, "SELECT build_id FROM builds WHERE (channel = 'snapshot' AND build_number > ?) "
                    + "OR (channel = 'production' AND status <> 'draft' AND build_number >= ?) LIMIT 1", m.buildNumber, m.buildNumber).isEmpty()) {
                return Registered.SUPERSEDED;
            }
            try (PreparedStatement ps = prepare(c, "SELECT manifest, build_number FROM builds WHERE channel = ? AND (build_id = ? OR build_number = ?)", m.channel, m.buildId, m.buildNumber);
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    if (java.util.Arrays.equals(rs.getBytes(1), manifest)) {
                        return Registered.SAME;
                    }
                    if (!snapshot || rs.getLong(2) == m.buildNumber) {
                        return Registered.CONFLICT;
                    }
                }
            }
            String open = snapshot ? openSnapshot(c) : null;
            if (open != null && !open.equals(m.buildId)) {
                return Registered.SNAPSHOT_OPEN;
            }
            for (ReleaseManifest.Entry f : m.files) {
                if (!strings(c, "SELECT size FROM release_files WHERE sha256 = ?", f.sha256()).equals(List.of(Long.toString(f.size())))) {
                    return Registered.FILE_MISSING;
                }
            }
            if (snapshot) {
                forgetSnapshots(c, m.buildNumber, actor, by + ": newer content");
            }
            update(c, "INSERT INTO builds (channel, build_id, build_number, version, commit_hash, created, data_schema_version, minecraft_versions, "
                            + "manifest, signature, status, registered) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", m.channel, m.buildId, m.buildNumber,
                    m.version, m.commit, m.created, m.dataSchemaVersion, m.minecraftVersions.toString(), manifest, signature, status, System.currentTimeMillis());
            for (ReleaseManifest.Entry f : m.files) {
                update(c, "INSERT INTO build_files (channel, build_id, path, sha256) VALUES (?, ?, ?, ?)", m.channel, m.buildId, f.path(), f.sha256());
            }
            texts(c, m.channel, m.buildId, texts);
            if (status.equals("active")) {
                newest(c, m.channel, m.buildId);
            }
            audit(c, actor, "build_register", m.channel + "/" + m.buildId, by + ": " + status);
            return Registered.NEW;
        });
    }

    /** A newly released build is offered instead of an older one that was recommended until now. */
    private static void newest(Connection c, String channel, String id) throws SQLException {
        update(c, "UPDATE builds SET recommended = FALSE WHERE channel = ? AND recommended AND build_number < "
                + "(SELECT build_number FROM builds WHERE channel = ? AND build_id = ?)", channel, channel, id);
    }

    private static int texts(Connection c, String channel, String id, JsonObject t) throws SQLException {
        int n = 0;
        for (String[] f : new String[][]{{"description", "description"}, {"notes", "notes"}, {"knownBugs", "known_bugs"}}) {
            if (t.has(f[0])) {
                String v = f[0].equals("knownBugs") ? t.getAsJsonArray(f[0]).toString() : t.get(f[0]).getAsString();
                n = update(c, "UPDATE builds SET " + f[1] + " = ? WHERE channel = ? AND build_id = ?", v, channel, id);
            }
        }
        return n;
    }

    boolean setTexts(String channel, String id, JsonObject t, String actor, String by) throws SQLException {
        return tx(c -> {
            boolean ok = texts(c, channel, id, t) == 1;
            if (ok) {
                audit(c, actor, "build_texts", channel + "/" + id, by);
            }
            return ok;
        });
    }

    /** Releases a draft or withdraws, blocks, archives ... a build. A published build never becomes a draft again. */
    boolean setStatus(String channel, String id, String status, String actor, String by) throws SQLException {
        return tx(c -> {
            List<String> old = strings(c, "SELECT status FROM builds WHERE channel = ? AND build_id = ? FOR UPDATE", channel, id);
            if (old.isEmpty()) {
                return false;
            }
            update(c, "UPDATE builds SET status = ?, recommended = recommended AND ? = 'active' WHERE channel = ? AND build_id = ?", status, status, channel, id);
            if (old.get(0).equals("draft") && status.equals("active")) {
                newest(c, channel, id);
            }
            if (channel.equals("production") && status.equals("active")) {
                long number = Long.parseLong(strings(c, "SELECT build_number FROM builds WHERE channel = ? AND build_id = ?", channel, id).get(0));
                forgetSnapshots(c, number, actor, by + ": released as " + id);
            }
            audit(c, actor, "build_status", channel + "/" + id, by + ": " + old.get(0) + " -> " + status);
            return true;
        });
    }

    /** Offers this active build to everyone; an older one is a central rollback. */
    boolean recommend(String channel, String id, String actor, String by) throws SQLException {
        return tx(c -> {
            if (strings(c, "SELECT build_id FROM builds WHERE channel = ? AND build_id = ? AND status = 'active' FOR UPDATE", channel, id).isEmpty()) {
                return false;
            }
            update(c, "UPDATE builds SET recommended = FALSE WHERE channel = ? AND recommended", channel);
            update(c, "UPDATE builds SET recommended = TRUE WHERE channel = ? AND build_id = ?", channel, id);
            audit(c, actor, "build_recommend", channel + "/" + id, by);
            return true;
        });
    }
}
