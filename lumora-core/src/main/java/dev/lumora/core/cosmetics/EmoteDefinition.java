package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

/**
 * One emote: a whole-body (or partial) player animation in the GeckoLib format. Bones {@code head}, {@code body},
 * {@code right_arm}, {@code left_arm}, {@code right_leg}, {@code left_leg} move the model parts, {@code root} the whole
 * player (sitting, lying, spinning); parts the animation does not move keep Minecraft's own motion (walking legs
 * while waving). {@code body} bends at the hip and carries head and arms, like the waist of the Bedrock player rig.
 * <p>
 * How it behaves is put together from properties that know nothing of each other, so every combination works:
 * {@link MovementType}, {@link BodyType}, {@link AnimationType}, {@link SyncType}, beats, sound and particles.
 *
 * @param keyframes what the player does; with {@link SyncType#PARTNER} the part of the player who was there first
 * @param waiting   {@link SyncType#PARTNER}: until somebody joins, {@code null}: {@code keyframes} already
 * @param partner   {@link SyncType#PARTNER}: the part of the player who joins, otherwise {@code null}
 * @param beats     beats of the music the animation takes while a beat is known ({@link BeatClock}), 0: always at its own speed
 * @param sound     sound keyframes are played
 * @param particles particle keyframes are shown
 */
public record EmoteDefinition(String id, String name, String description, boolean translated, EmoteCategory category,
                              Rarity rarity, boolean unlocked, String icon, boolean custom, Animation keyframes,
                              Animation waiting, Animation partner, MovementType movement, BodyType body,
                              AnimationType animation, SyncType sync, int beats, boolean sound, boolean particles) {
    /** Most beats one animation can take. */
    public static final int MAX_BEATS = 64;

    /** The emote ends when the player walks or jumps. */
    public boolean stopOnMove() {
        return movement == MovementType.STATIONARY;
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
        private EmoteCategory category = EmoteCategory.SPECIAL;
        private Rarity rarity = Rarity.COMMON;
        private boolean unlocked = true;
        private String icon = "";
        private boolean custom;
        private Animation keyframes;
        private Animation waiting;
        private Animation partner;
        private MovementType movement;
        private BodyType body = BodyType.FULL_BODY;
        private AnimationType animation;
        private SyncType sync = SyncType.NONE;
        private int beats;
        private boolean sound = true;
        private boolean particles = true;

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

        public Builder category(EmoteCategory v) {
            category = v;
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

        /** Default: {@link MovementType#STATIONARY} if the emote moves the legs or the whole player. */
        public Builder movement(MovementType v) {
            movement = v;
            return this;
        }

        public Builder body(BodyType v) {
            body = v;
            return this;
        }

        /** Default: what the animation file says. */
        public Builder animation(AnimationType v) {
            animation = v;
            return this;
        }

        public Builder sync(SyncType v) {
            sync = v;
            return this;
        }

        /** {@link SyncType#PARTNER} with the part of the player who joins and, if there is one, the pose to wait in. */
        public Builder partner(Animation joins, Animation waits) {
            sync = SyncType.PARTNER;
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

        /** @throws IllegalArgumentException if something is missing */
        public EmoteDefinition build() {
            if (id == null || keyframes == null) {
                throw new IllegalArgumentException("emote without id or animation: " + id);
            }
            if (sync == SyncType.PARTNER && partner == null) {
                throw new IllegalArgumentException(id + ": sync \"partner\" needs the partner's animation");
            }
            Animation main = body.limit(keyframes);
            AnimationType type = animation != null ? animation : AnimationType.of(main.loop());
            boolean two = sync == SyncType.PARTNER;
            // waiting has no end of its own
            Animation waits = !two || waiting == null ? null : waiting.loop() == Animation.Loop.PLAY_ONCE
                    ? waiting.with(Animation.Loop.HOLD_ON_LAST_FRAME) : waiting;
            return new EmoteDefinition(id, name == null ? id : name, description, translated, category, rarity, unlocked, icon, custom,
                    main.with(type.loop), body.limit(waits), two ? body.limit(partner).with(type.loop) : null,
                    movement != null ? movement : movesLegs(main) ? MovementType.STATIONARY : MovementType.TRAVERSAL, body, type,
                    sync, Math.max(0, Math.min(MAX_BEATS, beats)), sound, particles);
        }

        private static boolean movesLegs(Animation a) {
            return a.boneIndex("right_leg") >= 0 || a.boneIndex("left_leg") >= 0 || a.boneIndex("root") >= 0;
        }
    }
}
