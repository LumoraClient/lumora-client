package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.lumora.api.Version;
import dev.lumora.api.VersionRange;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What the store has to know about an addon, read from {@code lumora-addon.json} in the jar itself: the list can then
 * never say something else than the file. Nothing of a jar runs here. The client checks the descriptor in full
 * ({@code AddonDescriptorParser}); this only refuses what no client could load.
 */
final class AddonJar {
    /** As in the client's {@code JarAddonLoader}. */
    static final long MAX_BYTES = 128L << 20;
    static final int MAX_ICON = 256 << 10;
    private static final int MAX_DESCRIPTOR = 64 << 10;
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
    private static final Pattern VERSION = Pattern.compile("[0-9][A-Za-z0-9.-]{0,39}");
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_.*+-]{1,40}");
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private AddonJar() {
    }

    /**
     * The checked fields: id, name, description, authors, version, api, minecraft, permissions, depends.
     *
     * @throws IllegalArgumentException what is wrong with the file, for whoever uploads it
     */
    static JsonObject read(Path jar) throws IOException {
        if (Files.size(jar) > MAX_BYTES) {
            throw new IllegalArgumentException("jar_too_large");
        }
        JsonObject o;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry e = zip.getEntry("lumora-addon.json");
            if (e == null || e.isDirectory()) {
                throw new IllegalArgumentException("no lumora-addon.json");
            }
            try (InputStream in = zip.getInputStream(e)) {
                byte[] b = in.readNBytes(MAX_DESCRIPTOR + 1);
                if (b.length > MAX_DESCRIPTOR) {
                    throw new IllegalArgumentException("lumora-addon.json is too large");
                }
                o = JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        } catch (java.util.zip.ZipException e) {
            throw new IllegalArgumentException("not a jar");
        } catch (com.google.gson.JsonParseException | IllegalStateException e) {
            throw new IllegalArgumentException("lumora-addon.json is no JSON object");
        }
        JsonObject out = new JsonObject();
        String id = text(o, "id", null, 64);
        if (!ID.matcher(id).matches() || id.equals("lumora") || id.startsWith("lumora-")) {
            throw new IllegalArgumentException("id: " + id); // lumora and lumora-… are parts of the client
        }
        out.addProperty("id", id);
        out.addProperty("name", text(o, "name", id, 60));
        out.addProperty("description", text(o, "description", "", 2000));
        out.add("authors", strings(o, "authors", 20, null));
        out.addProperty("version", version(o, "version"));
        out.addProperty("api", version(o, "api"));
        JsonArray minecraft = strings(o, "minecraft", 60, WORD);
        if (minecraft.isEmpty()) {
            minecraft.add("*");
        }
        out.add("minecraft", minecraft);
        out.add("permissions", strings(o, "permissions", 60, WORD));
        JsonObject depends = new JsonObject();
        if (o.has("depends")) {
            if (!o.get("depends").isJsonObject() || o.getAsJsonObject("depends").size() > 50) {
                throw new IllegalArgumentException("depends");
            }
            for (Map.Entry<String, JsonElement> d : o.getAsJsonObject("depends").entrySet()) {
                String range = text(o.getAsJsonObject("depends"), d.getKey(), null, 60);
                if (!ID.matcher(d.getKey()).matches()) {
                    throw new IllegalArgumentException("depends: " + d.getKey());
                }
                VersionRange.parse(range);
                depends.addProperty(d.getKey(), range);
            }
        }
        out.add("depends", depends);
        text(o, "entrypoint", null, 300);
        return out;
    }

    /** A PNG of at most 512 x 512. */
    static boolean icon(Path file) throws IOException {
        if (Files.size(file) > MAX_ICON) {
            return false;
        }
        byte[] b = Files.readAllBytes(file);
        if (b.length < 24 || !java.util.Arrays.equals(b, 0, 8, PNG, 0, 8)) {
            return false;
        }
        int w = ByteBuffer.wrap(b).getInt(16);
        int h = ByteBuffer.wrap(b).getInt(20);
        return w > 0 && h > 0 && w <= 512 && h <= 512;
    }

    private static String version(JsonObject o, String key) {
        String v = text(o, key, null, 40);
        // the version is part of addresses and file names
        if (!VERSION.matcher(v).matches() || Version.tryParse(v) == null) {
            throw new IllegalArgumentException(key + ": " + v);
        }
        return v;
    }

    private static String text(JsonObject o, String key, String fallback, int max) {
        JsonElement e = o.get(key);
        if (e == null && fallback != null) {
            return fallback;
        }
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " is missing");
        }
        String s = e.getAsString().strip();
        if (s.length() > max || s.isEmpty() && fallback == null || s.chars().anyMatch(c -> c < ' ' && c != '\n' || c == '\u00a7')) {
            throw new IllegalArgumentException(key + " is not valid");
        }
        return s;
    }

    private static JsonArray strings(JsonObject o, String key, int max, Pattern pattern) {
        JsonArray out = new JsonArray();
        JsonElement e = o.get(key);
        if (e == null) {
            return out;
        }
        if (!e.isJsonArray() || e.getAsJsonArray().size() > max) {
            throw new IllegalArgumentException(key);
        }
        for (JsonElement s : e.getAsJsonArray()) {
            if (!s.isJsonPrimitive() || s.getAsString().length() > 60 || pattern != null && !pattern.matcher(s.getAsString()).matches()) {
                throw new IllegalArgumentException(key + ": " + s);
            }
            out.add(s.getAsString());
        }
        return out;
    }
}
