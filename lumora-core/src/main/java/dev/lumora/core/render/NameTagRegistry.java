package dev.lumora.core.render;

import dev.lumora.api.Registration;
import dev.lumora.api.render.NameTags;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.RegistrationTracker;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Name tag icons of all addons. The version adapter's name tag and tab list mixins ask {@link #icon} for every drawn
 * name; the first decorator with an icon wins. The texts of all decorators ({@link #lines}, {@link #note}) are shown
 * together. A failing decorator is logged once and skipped from then on.
 * <p>
 * Besides the icons of the addons (drawn after the name) the core has decorators for an icon <em>before</em> the name
 * ({@link #registerLeading}, e.g. the Lumora Badge), asked through {@link #leading}. Both can show at the same time.
 */
public final class NameTagRegistry {
    /** Between the texts of two addons; resets the formatting before and after it. */
    static final String SEPARATOR = "§r §8| §r";

    private record Entry(String addon, NameTags.Decorator decorator) {}

    private final CoreLogger log;
    private final CopyOnWriteArrayList<Entry> entries = new CopyOnWriteArrayList<>();
    private final Set<NameTags.Decorator> broken = ConcurrentHashMap.newKeySet();
    /** Core decorators for the icon before the name (not part of the addon API). */
    private final CopyOnWriteArrayList<NameTags.Decorator> leading = new CopyOnWriteArrayList<>();

    /** Core decorators asked after those of the addons (symbols and titles of the cosmetics). */
    private final CopyOnWriteArrayList<Entry> fallback = new CopyOnWriteArrayList<>();

    public NameTagRegistry(CoreLogger log) {
        this.log = log;
    }

    /** Whether any decorator is registered (lets the mixins skip all work otherwise). */
    public boolean active() {
        return !entries.isEmpty() || !leading.isEmpty() || !fallback.isEmpty();
    }

    public Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
        if (player == null || place == NameTags.Place.FRIENDS) { // the friends list has notes only
            return Optional.empty();
        }
        Optional<NameTags.Icon> found = icon(entries, player, place);
        return found.isPresent() ? found : icon(fallback, player, place);
    }

    private Optional<NameTags.Icon> icon(CopyOnWriteArrayList<Entry> from, UUID player, NameTags.Place place) {
        for (Entry e : from) {
            if (broken.contains(e.decorator)) {
                continue;
            }
            try {
                Optional<NameTags.Icon> icon = e.decorator.icon(player, place);
                if (icon != null && icon.isPresent()) {
                    return icon;
                }
            } catch (RuntimeException | LinkageError error) {
                failed(e, error);
            }
        }
        return Optional.empty();
    }

    private void failed(Entry e, Throwable error) {
        broken.add(e.decorator);
        log.warn("Name tag decorator of " + e.addon + " failed and is skipped", error);
    }

    /** The icon before the name of {@code player} (core decorators only), or empty. */
    public Optional<NameTags.Icon> leading(UUID player, NameTags.Place place) {
        if (player == null || leading.isEmpty()) {
            return Optional.empty();
        }
        for (NameTags.Decorator d : leading) {
            if (broken.contains(d)) {
                continue;
            }
            try {
                Optional<NameTags.Icon> icon = d.icon(player, place);
                if (icon != null && icon.isPresent()) {
                    return icon;
                }
            } catch (RuntimeException | LinkageError error) {
                broken.add(d);
                log.warn("Leading name tag decorator failed and is skipped", error);
            }
        }
        return Optional.empty();
    }

    /** Registers a core decorator for the icon before the name; only its {@link NameTags.Decorator#icon} is asked. */
    public Registration registerLeading(NameTags.Decorator decorator) {
        if (decorator == null) {
            throw new IllegalArgumentException("decorator");
        }
        leading.add(decorator);
        return RegistrationTracker.of(() -> {
            leading.remove(decorator);
            broken.remove(decorator);
        });
    }

    /** Registers a core decorator: its icon shows only where no addon has one, its lines come after those of the addons. */
    public Registration registerFallback(NameTags.Decorator decorator) {
        if (decorator == null) {
            throw new IllegalArgumentException("decorator");
        }
        Entry entry = new Entry("lumora", decorator);
        fallback.add(entry);
        return RegistrationTracker.of(() -> {
            fallback.remove(entry);
            broken.remove(decorator);
        });
    }

    /**
     * Lines above and below the name tag of {@code player} (API 1.7). The lines of several decorators are joined in the
     * order they were registered, those of the core last; those of a single one are passed on as they are.
     */
    public Optional<NameTags.Lines> lines(UUID player) {
        if (player == null) {
            return Optional.empty();
        }
        return lines(fallback, player, lines(entries, player, Optional.empty()));
    }

    private Optional<NameTags.Lines> lines(CopyOnWriteArrayList<Entry> from, UUID player, Optional<NameTags.Lines> before) {
        Optional<NameTags.Lines> all = before;
        for (Entry e : from) {
            if (broken.contains(e.decorator)) {
                continue;
            }
            try {
                Optional<NameTags.Lines> lines = e.decorator.lines(player);
                if (lines != null && lines.isPresent() && !lines.get().isEmpty()) {
                    all = all.isEmpty() ? lines : Optional.of(new NameTags.Lines(
                            join(all.get().above(), lines.get().above()), join(all.get().below(), lines.get().below())));
                }
            } catch (RuntimeException | LinkageError error) {
                failed(e, error);
            }
        }
        return all;
    }

    /**
     * The short text beside the name of {@code player} (API 1.15): the notes of all decorators, joined like
     * {@link #lines}. Always empty for {@link NameTags.Place#WORLD}, which has the lines.
     */
    public Optional<String> note(UUID player, NameTags.Place place) {
        if (player == null || place == NameTags.Place.WORLD) {
            return Optional.empty();
        }
        Optional<String> all = Optional.empty();
        for (Entry e : entries) {
            if (broken.contains(e.decorator)) {
                continue;
            }
            try {
                Optional<String> note = e.decorator.note(player, place);
                if (note != null && note.isPresent() && !note.get().isBlank()) {
                    all = all.isEmpty() ? note : Optional.of(join(all.get(), note.get()));
                }
            } catch (RuntimeException | LinkageError error) {
                failed(e, error);
            }
        }
        return all;
    }

    private static String join(String first, String second) {
        return first.isEmpty() ? second : second.isEmpty() ? first : first + SEPARATOR + second;
    }

    public NameTags scoped(String addon, RegistrationTracker tracker, Runnable guard) {
        return decorator -> {
            guard.run();
            if (decorator == null) {
                throw new IllegalArgumentException("decorator");
            }
            Entry entry = new Entry(addon, decorator);
            entries.add(entry);
            Registration r = RegistrationTracker.of(() -> {
                entries.remove(entry);
                broken.remove(decorator);
            });
            return tracker.track(r);
        };
    }
}
