package dev.lumora.core.chat.autotext;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.api.input.Keys;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.core.io.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The player's {@link AutoText}s: stored in {@code config/lumora/autotext.json}, sent by their hotkeys (polled once per
 * tick) or by the player menu and the list at the chat input. Client thread only.
 */
public final class AutoTexts {
    /** What the game does for it. */
    public interface Host {
        boolean keyDown(int key);

        /** In a world, no menu open, window focused. */
        boolean acceptsKeys();

        /** Address of the server, "" in singleplayer. */
        String server();

        /** Name of the player in front of you, "" if there is none. */
        String playerInFront();

        /** Sends a message or a command (with its slash). */
        void send(String text);

        /** Puts the text into the chat input and opens the chat if it is closed. */
        void type(String text);

        /** The text needs a player and there is none. */
        void noPlayer(AutoText text);
    }

    static final int MAX = 100;
    /** F3 + key belongs to Minecraft. */
    private static final int F3 = Keys.F1 + 2;
    private static final Pattern PLAYER = Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");

    private final Host host;
    private final Path file;
    private final Consumer<String> warn;
    private final List<AutoText> all = new ArrayList<>();
    /** Hotkeys that were held in the last tick, also while a menu was open: a key typed there must not fire afterwards. */
    private Set<String> held = new HashSet<>();
    private Runnable changed = () -> { };

    /** @param file null keeps everything in memory */
    public AutoTexts(Host host, Path file, Consumer<String> warn) {
        this.host = host;
        this.file = file;
        this.warn = warn;
        load();
    }

    /** Runs after every change of the list. */
    public void onChange(Runnable action) {
        changed = action;
    }

    public List<AutoText> all() {
        return List.copyOf(all);
    }

    public boolean full() {
        return all.size() >= MAX;
    }

    public String newId() {
        int i = 1;
        while (contains("t" + i)) {
            i++;
        }
        return "t" + i;
    }

    private boolean contains(String id) {
        return all.stream().anyMatch(a -> a.id().equals(id));
    }

    /** Adds it, or replaces the one with the same id. */
    public void put(AutoText text) {
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id().equals(text.id())) {
                all.set(i, text);
                changed();
                return;
            }
        }
        if (!full()) {
            all.add(text);
            changed();
        }
    }

    public void remove(String id) {
        if (all.removeIf(a -> a.id().equals(id))) {
            changed();
        }
    }

    private void changed() {
        held = complete(); // the keys that were just recorded are still down
        save();
        changed.run();
    }

    // --- sending

    private Set<String> complete() {
        Set<String> out = new HashSet<>();
        for (AutoText a : all) {
            if (!a.keys().isEmpty() && a.keys().stream().allMatch(host::keyDown)) {
                out.add(a.id());
            }
        }
        return out;
    }

    /** Every client tick. */
    public void tick() {
        Set<String> down = complete();
        Set<String> before = held;
        held = down;
        if (down.isEmpty() || !host.acceptsKeys()) {
            return;
        }
        String server = host.server();
        List<AutoText> usable = all.stream().filter(a -> down.contains(a.id()) && a.worksOn(server)).toList();
        for (AutoText a : usable) {
            // Ctrl + G does not also send what is on G
            boolean partOfLonger = usable.stream().anyMatch(b -> b.keys().size() > a.keys().size() && b.keys().containsAll(a.keys()));
            if (!before.contains(a.id()) && !partOfLonger && (a.keys().contains(F3) || !host.keyDown(F3))) {
                run(a, null);
            }
        }
    }

    /** Sends the text; {@code player} is the one of the player menu, null for the one in front of you. */
    public void run(AutoText a, String player) {
        String text = a.message();
        if (a.needsPlayer()) {
            String name = player == null ? host.playerInFront() : player;
            if (!playerName(name)) {
                host.noPlayer(a);
                return;
            }
            text = text.replace(AutoText.PLAYER, name);
        }
        if (a.sendNow()) {
            host.send(text);
        } else {
            host.type(text);
        }
    }

    /** A real player's name; NPC names with spaces or signs do not belong into a command. */
    public static boolean playerName(String name) {
        return name != null && PLAYER.matcher(name).matches();
    }

    // --- file

    private void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonArray list = Json.parse(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("texts");
            for (JsonElement e : list) {
                AutoText a = read(e);
                if (a != null && !full() && !contains(a.id())) {
                    all.add(a);
                }
            }
        } catch (IOException | RuntimeException e) {
            warn.accept("Invalid " + file + ", AutoText starts empty (backup: " + AtomicFiles.backup(file, "corrupt") + ")");
        }
    }

    private static AutoText read(JsonElement e) {
        try {
            JsonObject o = e.getAsJsonObject();
            List<Integer> keys = new ArrayList<>();
            if (o.has("keys")) {
                for (JsonElement k : o.getAsJsonArray("keys")) {
                    keys.add(k.getAsInt());
                }
            }
            String id = text(o, "id");
            AutoText a = new AutoText(id, text(o, "name"), text(o, "message"), o.has("menu") && o.get("menu").getAsBoolean(), keys,
                    !o.has("send") || o.get("send").getAsBoolean(), text(o, "server"));
            return id.matches("[a-z0-9]{1,16}") && a.complete() ? a : null;
        } catch (RuntimeException ex) {
            return null; // one broken entry does not cost the others
        }
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsString() : "";
    }

    private void save() {
        if (file == null) {
            return;
        }
        JsonArray list = new JsonArray();
        for (AutoText a : all) {
            JsonObject o = new JsonObject();
            o.addProperty("id", a.id());
            o.addProperty("name", a.name());
            o.addProperty("message", a.message());
            o.addProperty("menu", a.menu());
            JsonArray keys = new JsonArray();
            for (int k : a.keys()) {
                keys.add(new com.google.gson.JsonPrimitive(k));
            }
            o.add("keys", keys);
            o.addProperty("send", a.sendNow());
            o.addProperty("server", a.server());
            list.add(o);
        }
        JsonObject root = new JsonObject();
        root.add("texts", list);
        try {
            AtomicFiles.write(file, root.toString());
        } catch (IOException e) {
            warn.accept("Could not save " + file + ": " + e);
        }
    }
}
