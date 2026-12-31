package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

/**
 * One emote: a whole-body (or partial) player animation in the GeckoLib format. Bones {@code head}, {@code body},
 * {@code right_arm}, {@code left_arm}, {@code right_leg}, {@code left_leg} move the model parts, {@code root} the whole
 * player (sitting, lying, spinning); parts the animation does not move keep Minecraft's own motion (walking legs
 * while waving). {@code body} bends at the hip and carries head and arms, like the waist of the Bedrock player rig.
 * <p>
 * How it behaves is put together from properties that know nothing of each other, so every combination works:
 * {@link EmoteType}, {@link EmoteDuration}, {@link BodyType}, beats, sound and particles.
 *
 * @param keyframes what the player does; with {@link EmoteType#SYNCED} the part of the player who was there first
 * @param waiting   {@link EmoteType#SYNCED}: until somebody joins, {@code null}: {@code keyframes} already
 * @param partner   {@link EmoteType#SYNCED}: the part of the player who joins, otherwise {@code null}
 * @param distance  {@link EmoteType#SYNCED}: how far apart the two are drawn, facing each other (blocks); 0: where they stand
 * @param together  whoever starts the same emote nearby moves in time with the others (dances)
 * @param beats     beats of the music the animation takes while a beat is known ({@link BeatClock}), 0: always at its own speed
 * @param sound     sound keyframes are played
 * @param particles particle keyframes are shown
 * @param choice    what this player shows if the emote is a game, {@code null} for the emote itself
 * @param season    the time of the year it belongs to, {@code null} for none
 */
public record EmoteDefinition(String id, String name, String description, boolean translated,
                              Rarity rarity, boolean unlocked, String icon, boolean custom, Animation keyframes,
                              Animation waiting, Animation partner, double distance, EmoteType type, EmoteDuration duration,
                              BodyType body, boolean together, int beats, boolean sound, boolean particles, EmoteChoice choice,
                              Season season) {
    /** Most beats one animation can take. */
    public static final int MAX_BEATS = 64;

    /** The emote ends when the player walks or jumps. */
    public boolean stopOnMove() {
        return type != EmoteType.TRAVEL;
    }

    /** Two players perform it with each other. */
    public boolean synced() {
        return type == EmoteType.SYNCED;
    }

    /** Other players can join in. */
    public boolean joinable() {
        return synced() || together;
    }

    /** How close players have to be to join (blocks). */
    double range() {
        return synced() ? 3 : 10;
    }

    /** The emote as it is in the menu, whatever is chosen in it. */
    public EmoteDefinition game() {
        return choice == null ? this : choice.game();
    }

    /** The same emote with something chosen; it is sent as {@code id/name}. */
    EmoteDefinition with(String name, EmoteChoice c) {
        return new EmoteDefinition(id + "/" + name, this.name, description, translated, rarity, unlocked, icon, custom, keyframes, waiting,
                partner, distance, type, duration, body, together, beats, sound, particles, c, season);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Only {@link #id} and {@link #keyframes} are needed; what is not set follows from the animation. */
    public static final class Builder {
        private String id;
        private String name;
        private String description = "";
        private boolean translated;
        private Rarity rarity = Rarity.COMMON;
        private boolean unlocked = true;
        private String icon = "";
        private boolean custom;
        private Animation keyframes;
        private Animation waiting;
        private Animation partner;
        private double distance;
        private EmoteType type;
        private EmoteDuration duration;
        private BodyType body = BodyType.FULL_BODY;
        private boolean together;
        private int beats;
        private boolean sound = true;
        private boolean particles = true;
        private Season season;

        private Builder() {
        }

        public Builder id(String v) {
            id = v;
            return this;
        }

        /** Shown as it is, unlike {@link #translated}. */
        public Builder text(String name, String description) {
            this.name = name;
            this.description = description;
            translated = false;
            return this;
        }

        /** Language keys. */
        public Builder translated(String name, String description) {
            this.name = name;
            this.description = description;
            translated = true;
            return this;
        }

        public Builder rarity(Rarity v) {
            rarity = v;
            return this;
        }

        public Builder unlocked(boolean v) {
            unlocked = v;
            return this;
        }

        public Builder icon(String v) {
            icon = v;
            return this;
        }

        /** From the player's own files: other players do not have it. */
        public Builder custom(boolean v) {
            custom = v;
            return this;
        }

        public Builder keyframes(Animation v) {
            keyframes = v;
            return this;
        }

        /** Default: {@link EmoteType#STATIONARY} if the emote moves the legs or the whole player. */
        public Builder type(EmoteType v) {
            type = v;
            return this;
        }

        public Builder body(BodyType v) {
            body = v;
            return this;
        }

        /** Default: what the animation file says. */
        public Builder duration(EmoteDuration v) {
            duration = v;
            return this;
        }

        public Builder together(boolean v) {
            together = v;
            return this;
        }

        /** {@link EmoteType#SYNCED}: how far apart the two are drawn. */
        public Builder distance(double v) {
            distance = v;
            return this;
        }

        /** {@link EmoteType#SYNCED} with the part of the player who joins and, if there is one, the pose to wait in. */
        public Builder partner(Animation joins, Animation waits) {
            type = EmoteType.SYNCED;
            partner = joins;
            waiting = waits;
            return this;
        }

        public Builder beats(int v) {
            beats = v;
            return this;
        }

        public Builder sound(boolean v) {
            sound = v;
            return this;
        }

        public Builder particles(boolean v) {
            particles = v;
            return this;
        }

        public Builder season(Season v) {
            season = v;
            return this;
        }

        /** @throws IllegalArgumentException if something is missing */
        public EmoteDefinition build() {
            if (id == null || keyframes == null) {
                throw new IllegalArgumentException("emote without id or animation: " + id);
            }
            if (type == EmoteType.SYNCED && partner == null) {
                throw new IllegalArgumentException(id + ": type \"synced\" needs the partner's animation");
            }
            Animation main = body.limit(keyframes);
            EmoteDuration lasts = duration != null ? duration : EmoteDuration.of(main);
            boolean two = type == EmoteType.SYNCED;
            // waiting has no end of its own
            Animation waits = !two || waiting == null ? null : waiting.loop() == Animation.Loop.PLAY_ONCE
                    ? waiting.with(Animation.Loop.HOLD_ON_LAST_FRAME) : waiting;
            return new EmoteDefinition(id, name == null ? id : name, description, translated, rarity, unlocked, icon, custom,
                    lasts.apply(main), body.limit(waits), two ? lasts.apply(body.limit(partner)) : null,
                    two ? Math.max(0, Math.min(3, distance)) : 0,
                    type != null ? type : movesLegs(main) ? EmoteType.STATIONARY : EmoteType.TRAVEL, lasts, body,
                    together && !two, Math.max(0, Math.min(MAX_BEATS, beats)), sound, particles, null, season);
        }

        private static boolean movesLegs(Animation a) {
            return a.boneIndex("right_leg") >= 0 || a.boneIndex("left_leg") >= 0 || a.boneIndex("root") >= 0;
        }
    }
}
