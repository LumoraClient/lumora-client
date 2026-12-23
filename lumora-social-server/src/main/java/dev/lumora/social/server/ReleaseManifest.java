package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A build manifest as the launcher will check it again ({@code lumora-builds}, manifest.rs): signature over the exact
 * bytes, schema version, plain paths, complete hashes. A manifest that players could not install is refused here.
 */
final class ReleaseManifest {
    static final Pattern ID = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9._-]{0,38}[A-Za-z0-9])?");
    static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_+-](?:[A-Za-z0-9._+-]*[A-Za-z0-9_+-])?");
    private static final Pattern DEVICE = Pattern.compile("(?i)(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?");
    private static final long MAX_FILE = 512L << 20;

    record Entry(String path, String sha256, long size) {
    }

    final String channel;
    final String buildId;
    final long buildNumber;
    final String version;
    final String commit;
    final String created;
    final int dataSchemaVersion;
    final JsonArray minecraftVersions;
    final List<Entry> files = new ArrayList<>();

    /** @throws IllegalArgumentException if anything is wrong with it */
    ReleaseManifest(byte[] bytes) {
        try {
            JsonObject o = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            require(o.get("manifestVersion").getAsInt() == 1, "manifestVersion");
            channel = o.get("channel").getAsString();
            buildId = o.get("buildId").getAsString();
            buildNumber = o.get("buildNumber").getAsLong();
            version = o.get("version").getAsString();
            commit = o.has("commit") ? o.get("commit").getAsString() : "";
            created = o.get("created").getAsString();
            dataSchemaVersion = o.get("dataSchemaVersion").getAsInt();
            minecraftVersions = o.has("minecraftVersions") ? o.getAsJsonArray("minecraftVersions") : new JsonArray();
            require(validId(buildId), "buildId");
            require(buildNumber >= 0 && dataSchemaVersion >= 0, "numbers");
            require(!version.isBlank() && version.length() <= 40 && commit.length() <= 64 && created.length() <= 40, "texts");
            Set<String> seen = new HashSet<>();
            for (JsonElement e : o.getAsJsonArray("files")) {
                JsonObject f = e.getAsJsonObject();
                Entry x = new Entry(f.get("path").getAsString(), f.get("sha256").getAsString(), f.get("size").getAsLong());
                require(validPath(x.path) && seen.add(x.path.toLowerCase(Locale.ROOT)), "path " + x.path);
                require(SHA256.matcher(x.sha256).matches() && x.size > 0 && x.size <= MAX_FILE, "file " + x.path);
                files.add(x);
            }
            require(!files.isEmpty() && files.size() <= 4096, "files");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a manifest");
        }
    }

    private static void require(boolean ok, String what) {
        if (!ok) {
            throw new IllegalArgumentException("invalid " + what);
        }
    }

    static boolean validId(String id) {
        return ID.matcher(id).matches() && !DEVICE.matcher(id).matches();
    }

    static boolean validPath(String path) {
        if (path.length() > 200) {
            return false;
        }
        for (String part : path.split("/", -1)) {
            if (!NAME.matcher(part).matches() || DEVICE.matcher(part).matches()) {
                return false;
            }
        }
        return true;
    }

    /** @param key public key, base64 of the X.509 form (as in update-key.pub) */
    static PublicKey key(String key) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key.strip())));
    }

    static boolean signed(byte[] bytes, String signature, PublicKey key) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(bytes);
            return s.verify(Base64.getDecoder().decode(signature.strip()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}
