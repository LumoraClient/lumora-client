package dev.lumora.core.addon;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.core.addon.StoreFailure.Kind;
import dev.lumora.core.addon.StoreFailure.StoreException;
import dev.lumora.core.io.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * Whether Lumora released an addon: every version comes with a statement (id, version, hash and size of the jar)
 * signed with the release key, which is not on the server. A server that was taken over can therefore hide addons, but
 * not bring its own code into the game.
 */
final class StoreTrust {
    /** The launcher's public release key, copied into the jar by the build. */
    static final String KEY_RESOURCE = "/lumora/update-key.pub";
    static final String TYPE = "lumora-addon";
    private static final int MAX_STATEMENT = 4096;

    private StoreTrust() {
    }

    /** The release key from the client jar, null if it is missing or broken (then nothing can be installed). */
    static PublicKey releaseKey() {
        try (InputStream in = StoreTrust.class.getResourceAsStream(KEY_RESOURCE)) {
            return in == null ? null : key(new String(in.readNBytes(8192), StandardCharsets.UTF_8));
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    /** Base64 of the key (SubjectPublicKeyInfo); lines starting with {@code #} are comments. */
    static PublicKey key(String text) throws GeneralSecurityException {
        StringBuilder b = new StringBuilder();
        for (String line : text.split("\\R")) {
            if (!line.strip().startsWith("#")) {
                b.append(line.strip());
            }
        }
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b.toString())));
    }

    /** Checks the signature and that the signed statement is about exactly this release. */
    static void check(PublicKey key, StoreCatalog.Release r) throws StoreException {
        String what = r.descriptor().id() + " " + r.version();
        if (key == null) {
            throw new StoreException(Kind.SIGNATURE, what + ": the client has no release key");
        }
        JsonObject o;
        try {
            if (r.statement().length() > MAX_STATEMENT || r.signature().length() > MAX_STATEMENT) {
                throw new StoreException(Kind.SIGNATURE, what + ": statement too long");
            }
            byte[] statement = Base64.getDecoder().decode(r.statement());
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(statement);
            if (!s.verify(Base64.getDecoder().decode(r.signature()))) {
                throw new StoreException(Kind.SIGNATURE, what + ": wrong signature");
            }
            o = Json.parse(new String(statement, StandardCharsets.UTF_8)).getAsJsonObject();
            boolean same = TYPE.equals(string(o, "type")) && r.descriptor().id().equals(string(o, "id"))
                    && r.version().toString().equals(string(o, "version")) && r.sha256().equals(string(o, "sha256"))
                    && o.get("size").getAsBigDecimal().longValueExact() == r.size();
            if (!same) {
                throw new StoreException(Kind.SIGNATURE, what + ": the signed statement is about something else");
            }
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new StoreException(Kind.SIGNATURE, what + ": statement not readable: " + e);
        }
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
