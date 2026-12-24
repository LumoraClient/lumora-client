package dev.lumora.core.addon;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.api.LumoraAPI;
import dev.lumora.api.Version;
import dev.lumora.api.VersionRange;
import dev.lumora.api.addon.AddonDependency;
import dev.lumora.api.addon.AddonDescriptor;
import dev.lumora.api.addon.AddonPermission;
import dev.lumora.core.io.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The list of the addon store ({@code GET addons}). Unknown fields are ignored and a broken entry is left out, so a
 * mistake in one addon never empties the store. Everything in here is only what the server says; what an addon really
 * is gets checked before it is installed ({@link StoreTrust}).
 */
public final class StoreCatalog {
    static final int MAX_ADDONS = 500;
    static final int MAX_VERSIONS = 50;
    static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    /** Goes into a URL and a file name: nothing but version characters. */
    static final Pattern VERSION = Pattern.compile("[0-9][0-9A-Za-z.+-]{0,63}");
    static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    static final StoreCatalog EMPTY = new StoreCatalog(Map.of());

    /**
     * One released version.
     *
     * @param descriptor  id, version, API, Minecraft versions and dependencies as the store lists them
     * @param permissions names of the permissions, also those this Lumora version does not know
     * @param statement   the signed bytes, base64
     * @param signature   Ed25519 signature of them, base64
     */
    public record Release(AddonDescriptor descriptor, List<String> permissions, long size, String sha256, String notes,
                          String statement, String signature) {
        public Version version() {
            return descriptor.version();
        }
    }

    /**
     * One addon with its versions, newest first (never empty).
     *
     * @param icon SHA-256 of the icon, null if it has none
     */
    public record Addon(String id, String name, String description, List<String> authors, String icon, long created,
                        long downloads, List<Release> releases) {
        public Release newest() {
            return releases.get(0);
        }
    }

    /** Why a release does not run here. {@code OUTDATED}: made for an older Lumora API that no longer exists. */
    public enum Reason { TOO_OLD, TOO_NEW, NOT_LISTED, LUMORA_TOO_OLD, OUTDATED }

    /**
     * @param current   running Minecraft version (Lumora API version for the last two reasons)
     * @param supported what would work, oldest first
     */
    public record Unfit(Reason reason, String current, List<String> supported) {
    }

    private final Map<String, Addon> addons;

    private StoreCatalog(Map<String, Addon> addons) {
        this.addons = addons;
    }

    public List<Addon> addons() {
        return List.copyOf(addons.values());
    }

    Addon find(String id) {
        return addons.get(id);
    }

    // --- choosing a version

    /** Why this release does not run in this game, null if it does (the same checks the addon manager makes at start). */
    static Unfit unfit(AddonDescriptor d, String minecraft) {
        Version api = Version.parse(LumoraAPI.API_VERSION);
        Version need = d.apiVersion();
        if (need.major() != api.major()) {
            return new Unfit(need.major() > api.major() ? Reason.LUMORA_TOO_OLD : Reason.OUTDATED, api.toString(),
                    List.of(need.toString()));
        }
        VersionSupport.Problem p = VersionSupport.check(d, minecraft);
        if (p != null) {
            return new Unfit(switch (p.kind()) {
                case TOO_OLD -> Reason.TOO_OLD;
                case TOO_NEW -> Reason.TOO_NEW;
                case NOT_LISTED -> Reason.NOT_LISTED;
                case LUMORA_TOO_OLD -> Reason.LUMORA_TOO_OLD;
            }, p.current(), p.supported());
        }
        for (AddonDependency dep : d.dependencies()) {
            if (dep.id().equals(AddonManager.API_ID) && !dep.optional() && !dep.versions().matches(api)) {
                return new Unfit(Reason.LUMORA_TOO_OLD, api.toString(), List.of(dep.versions().toString()));
            }
        }
        return null;
    }

    /** The newest release that runs here and is in the range, null if there is none. */
    static Release best(Addon a, String minecraft, VersionRange range) {
        for (Release r : a.releases()) {
            if (range.matches(r.version()) && unfit(r.descriptor(), minecraft) == null) {
                return r;
            }
        }
        return null;
    }

    // --- parsing

    /** Reads the list; throws if it is no store list at all (then the last known one stays). */
    static StoreCatalog parse(String json) throws IOException {
        JsonElement root;
        try {
            root = Json.parse(json);
        } catch (RuntimeException | StackOverflowError e) {
            throw new IOException("addon list is no JSON: " + e);
        }
        if (root == null || !root.isJsonObject() || !(root.getAsJsonObject().get("addons") instanceof JsonArray list)) {
            throw new IOException("addon list without \"addons\"");
        }
        Map<String, Addon> out = new LinkedHashMap<>();
        for (JsonElement e : list) {
            if (out.size() >= MAX_ADDONS) {
                break;
            }
            try {
                Addon a = e.isJsonObject() ? addon(e.getAsJsonObject()) : null;
                if (a != null) {
                    out.putIfAbsent(a.id(), a);
                }
            } catch (RuntimeException ignored) {
                // a broken entry is left out
            }
        }
        return new StoreCatalog(out);
    }

    private static Addon addon(JsonObject o) {
        String id = text(o, "id", 64);
        if (!ID.matcher(id).matches() || id.equals(AddonManager.API_ID) || !(o.get("versions") instanceof JsonArray versions)) {
            return null;
        }
        String name = text(o, "name", 48);
        if (name.isEmpty()) {
            name = id;
        }
        String description = text(o, "description", 2000);
        List<String> authors = texts(o.get("authors"), 8, 48);
        List<Release> releases = new ArrayList<>();
        Set<Version> seen = new HashSet<>();
        for (JsonElement e : versions) {
            if (releases.size() >= MAX_VERSIONS) {
                break;
            }
            try {
                Release r = e.isJsonObject() ? release(e.getAsJsonObject(), id, name, description, authors) : null;
                if (r != null && seen.add(r.version())) {
                    releases.add(r);
                }
            } catch (RuntimeException ignored) {
                // a broken version is left out, the others stay
            }
        }
        if (releases.isEmpty()) {
            return null;
        }
        releases.sort((a, b) -> b.version().compareTo(a.version()));
        String icon = text(o, "icon", 64).toLowerCase(Locale.ROOT);
        return new Addon(id, name, description, authors, SHA256.matcher(icon).matches() ? icon : null,
                number(o, "created"), Math.max(0, number(o, "downloads")), List.copyOf(releases));
    }

    private static Release release(JsonObject o, String id, String name, String description, List<String> authors) {
        String version = text(o, "version", 64);
        String sha = text(o, "sha256", 64).toLowerCase(Locale.ROOT);
        String statement = raw(o, "statement");
        String signature = raw(o, "signature");
        long size = o.get("size").getAsBigDecimal().longValueExact();
        List<String> minecraft = o.has("minecraft") ? texts(o.get("minecraft"), 64, 32) : List.of("*");
        if (!VERSION.matcher(version).matches() || !SHA256.matcher(sha).matches() || size <= 0 || minecraft.isEmpty()
                || statement.isEmpty() || signature.isEmpty()) {
            return null;
        }
        List<AddonDependency> depends = new ArrayList<>();
        if (o.get("depends") instanceof JsonObject d) {
            for (Map.Entry<String, JsonElement> e : d.entrySet()) {
                if (!ID.matcher(e.getKey()).matches()) {
                    return null;
                }
                depends.add(new AddonDependency(e.getKey(), VersionRange.parse(e.getValue().getAsString()), false));
            }
        }
        List<String> permissions = texts(o.get("permissions"), 64, 32);
        Set<AddonPermission> known = EnumSet.noneOf(AddonPermission.class);
        for (String p : permissions) {
            AddonPermission perm = AddonPermission.byId(p);
            if (perm != null) {
                known.add(perm);
            }
        }
        AddonDescriptor descriptor = new AddonDescriptor(id, name, Version.parse(version), description, authors,
                Version.parse(text(o, "api", 64)), minecraft, "", depends, known, false, "store");
        return new Release(descriptor, permissions, size, sha, text(o, "notes", 4000), statement, signature);
    }

    private static String raw(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static String text(JsonObject o, String key, int max) {
        return clean(raw(o, key), max);
    }

    /** Text for the screen: no colour codes or control characters (line breaks stay), limited length. */
    static String clean(String s, int max) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < max; i++) {
            char c = s.charAt(i);
            if (c == '\t') {
                b.append(' ');
            } else if (c == '\n' || c != '§' && !Character.isISOControl(c)) {
                b.append(c);
            }
        }
        return b.toString().strip();
    }

    private static long number(JsonObject o, String key) {
        JsonElement e = o.get(key);
        try {
            return e == null || !e.isJsonPrimitive() ? 0 : e.getAsLong();
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static List<String> texts(JsonElement e, int max, int length) {
        List<String> out = new ArrayList<>();
        if (e instanceof JsonArray a) {
            for (JsonElement x : a) {
                String s = x.isJsonPrimitive() ? clean(x.getAsString(), length) : "";
                if (!s.isEmpty() && out.size() < max) {
                    out.add(s);
                }
            }
        }
        return List.copyOf(out);
    }
}
