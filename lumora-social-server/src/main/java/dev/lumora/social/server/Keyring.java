package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * What the server keeps about the keys of an account: only public ones, and a backup it cannot read. Never changed, always
 * replaced as a whole ({@link DeviceService}), so it can be read without a lock.
 *
 * @param identity null before the account set one up
 * @param devices  by id, also those that are gone for good: their keys never count again
 * @param waiting  a new PC that asks to be let in, or null
 * @param reset    an identity that is to replace this one, or null
 * @param recovery the encrypted backup of the identity, or null
 */
record Keyring(Identity identity, Map<String, Device> devices, Waiting waiting, Reset reset, byte[] recovery) {
    static final Keyring NONE = new Keyring(null, Map.of(), null, null, null);

    /** @param signed the bytes of the newest {@link DeviceList}, {@code list} is what they say */
    record Identity(DeviceList list, byte[] signed, byte[] signature, long since) {
    }

    /**
     * @param name       of the PC, chosen by the player and shown to nobody else
     * @param since      when the server took it
     * @param lastActive the beginning of the day (UTC) it was seen last
     * @param revoked    when it was taken away, 0 if it still counts
     */
    record Device(String id, String pc, String name, boolean game, byte[] key, long since, long lastActive, long revoked) {
        boolean active() {
            return revoked == 0;
        }

        String kind() {
            return kindOf(game);
        }

        Device revoked(long at) {
            return new Device(id, pc, name, game, key, since, lastActive, active() ? at : revoked);
        }

        Device seen(long day) {
            return new Device(id, pc, name, game, key, since, day, revoked);
        }

        Device named(String name) {
            return new Device(id, pc, name, game, key, since, lastActive, revoked);
        }
    }

    record Waiting(String pc, String name, byte[] launcher, byte[] game, byte[] nonce, long expires) {
        byte[] key(boolean ofGame) {
            return ofGame ? game : launcher;
        }
    }

    record Reset(DeviceList list, byte[] signed, byte[] signature, String name, long requested, long due) {
    }

    static String kindOf(boolean game) {
        return game ? "game" : "launcher";
    }

    Keyring withWaiting(Waiting w) {
        return new Keyring(identity, devices, w, reset, recovery);
    }

    Keyring withReset(Reset r) {
        return new Keyring(identity, devices, waiting, r, recovery);
    }

    Keyring withRecovery(byte[] r) {
        return new Keyring(identity, devices, waiting, reset, r);
    }

    /** With these devices as {@code change} makes them. */
    Keyring change(Collection<String> ids, UnaryOperator<Device> change) {
        Map<String, Device> d = new HashMap<>(devices);
        ids.forEach(id -> d.computeIfPresent(id, (k, x) -> change.apply(x)));
        return new Keyring(identity, Map.copyOf(d), waiting, reset, recovery);
    }

    boolean listed(Device d) {
        return identity != null && identity.list.entry(d.id) != null;
    }

    boolean active(String device) {
        Device d = devices.get(device);
        return d != null && d.active();
    }

    /** Those of a PC that the player still sees: they count, or they are blocked and only the list still names them. */
    List<Device> ofPc(String pc) {
        return devices.values().stream().filter(d -> d.pc.equals(pc) && listed(d)).toList();
    }

    // ------------------------------------------------------------------ for the files

    JsonObject json() {
        Js.Obj o = Js.obj().put("devices", Js.array(List.copyOf(devices.values()), d -> Js.obj().put("id", d.id).put("pc", d.pc)
                .put("name", d.name).put("kind", d.kind()).put("key", KeyFormat.text(d.key)).put("since", d.since)
                .put("lastActive", d.lastActive).put("revoked", d.revoked).json()));
        if (identity != null) {
            o.put("list", KeyFormat.text(identity.signed)).put("sig", KeyFormat.text(identity.signature)).put("since", identity.since);
        }
        if (waiting != null) {
            o.put("waiting", Js.obj().put("pc", waiting.pc).put("name", waiting.name).put("launcher", KeyFormat.text(waiting.launcher))
                    .put("game", KeyFormat.text(waiting.game)).put("nonce", KeyFormat.text(waiting.nonce))
                    .put("expires", waiting.expires).json());
        }
        if (reset != null) {
            o.put("reset", Js.obj().put("list", KeyFormat.text(reset.signed)).put("sig", KeyFormat.text(reset.signature))
                    .put("name", reset.name).put("requested", reset.requested).put("due", reset.due).json());
        }
        return o.put("recovery", recovery == null ? null : KeyFormat.text(recovery)).json();
    }

    static Keyring read(JsonObject o) {
        Map<String, Device> devices = new HashMap<>();
        for (Device d : Js.list(o, "devices", d -> new Device(Js.str(d, "id", ""), Js.str(d, "pc", ""), Js.str(d, "name", ""),
                Js.str(d, "kind", "").equals("game"), bytes(d, "key"), Js.num(d, "since", 0), Js.num(d, "lastActive", 0),
                Js.num(d, "revoked", 0)))) {
            devices.put(d.id, d);
        }
        byte[] list = bytes(o, "list");
        JsonObject w = Js.obj(o, "waiting");
        JsonObject r = Js.obj(o, "reset");
        return new Keyring(list == null ? null : new Identity(DeviceList.parse(list), list, bytes(o, "sig"), Js.num(o, "since", 0)),
                Map.copyOf(devices),
                w == null ? null : new Waiting(Js.str(w, "pc", ""), Js.str(w, "name", ""), bytes(w, "launcher"), bytes(w, "game"),
                        bytes(w, "nonce"), Js.num(w, "expires", 0)),
                r == null ? null : new Reset(DeviceList.parse(bytes(r, "list")), bytes(r, "list"), bytes(r, "sig"), Js.str(r, "name", ""),
                        Js.num(r, "requested", 0), Js.num(r, "due", 0)),
                bytes(o, "recovery"));
    }

    private static byte[] bytes(JsonObject o, String key) {
        return KeyFormat.bytes(Js.str(o, key, null), 0, DeviceList.MAX_BYTES);
    }
}
