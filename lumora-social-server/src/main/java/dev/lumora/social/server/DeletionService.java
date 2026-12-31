package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import dev.lumora.social.Js;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Accounts whose owners asked for the deletion. Once it is due, everything goes from the memory at once and from the
 * store with the next write, together with the job: after a crash or without a database it is simply done again. Until it
 * is stored nobody can sign in with the account, so nothing new can get between.
 */
final class DeletionService {
    /** The time to think it over (shortened by tests). */
    static long graceMs = 7L * 24 * 3600 * 1000;

    private final Hub hub;
    private final Map<String, Persistence.Deletion> jobs = new HashMap<>();
    /** Gone from the memory, not yet from the store. */
    private final Set<String> running = new HashSet<>();
    /** Counts what is stored: tells whether jobs read from the store are still up to date. */
    private volatile long finished;

    DeletionService(Hub hub) {
        this.hub = hub;
    }

    long finished() {
        return finished;
    }

    /** The jobs as stored. */
    void apply(Map<String, Persistence.Deletion> stored) {
        Set<String> changed = new HashSet<>(jobs.keySet());
        changed.addAll(stored.keySet());
        changed.removeIf(u -> stored.containsKey(u) && stored.get(u).equals(jobs.get(u)));
        jobs.clear();
        jobs.putAll(stored);
        changed.forEach(hub.accounts::send);
    }

    Persistence.Deletion of(String uuid) {
        return jobs.get(uuid);
    }

    void add(String uuid, Persistence.Deletion d) {
        jobs.put(uuid, d);
        hub.accounts.send(uuid);
    }

    /** From now on it does not start; null if there is none. Refused once it has started. */
    Persistence.Deletion remove(String uuid) {
        if (running(uuid)) {
            throw new Hub.Refusal("account.deleting");
        }
        return jobs.remove(uuid);
    }

    /** Whether the account is being deleted right now, or would be within a second. */
    boolean running(String uuid) {
        Persistence.Deletion d = jobs.get(uuid);
        return running.contains(uuid) || d != null && d.due() <= System.currentTimeMillis();
    }

    /** {@code {"requested", "due"}} or JSON null. */
    JsonElement json(String uuid) {
        Persistence.Deletion d = jobs.get(uuid);
        return d == null ? JsonNull.INSTANCE : Js.obj().put("requested", d.requested()).put("due", d.due()).json();
    }

    /** Every second: starts what is due. */
    void run() {
        for (String uuid : List.copyOf(jobs.keySet())) {
            if (running(uuid) && running.add(uuid)) {
                try {
                    delete(uuid);
                } catch (RuntimeException e) {
                    running.remove(uuid); // tried again
                    Log.warn("Deleting an account failed, trying again: " + e.getClass().getName());
                }
            }
        }
    }

    /** Also for an account that is gone already: then a crash came before the store had finished. */
    private void delete(String uuid) {
        hub.end(uuid, "account.deleted");
        for (State.GroupRec g : hub.groups.of(uuid)) {
            hub.groups.removeMember(g, uuid);
        }
        hub.circles.forgetAccount(uuid);
        hub.discover.forgetAccount(uuid);
        hub.friends.forgetAccount(uuid);
        hub.conversations.forgetAccount(uuid);
        hub.accounts.forgetAccount(uuid);
        hub.privacySettings.forgetAccount(uuid);
        hub.presence.forgetAccount(uuid);
        hub.profiles.forgetAccount(uuid);
        hub.notices.forgetAccount(uuid);
        hub.chat.forgetAccount(uuid);
        hub.files.forgetAccount(uuid);
        hub.devices.forgetAccount(uuid);
        hub.limits.forget(uuid);
        hub.state.remove(uuid);
        hub.audit(null, "account_deleted", null, null);
        hub.store.deleteAccount(uuid);
        hub.whenStored(() -> {
            running.remove(uuid);
            jobs.remove(uuid);
            finished++;
        });
    }
}
