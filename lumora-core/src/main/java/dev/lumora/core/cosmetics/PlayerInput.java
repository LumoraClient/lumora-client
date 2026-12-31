package dev.lumora.core.cosmetics;

import java.util.UUID;

/**
 * What a version adapter tells the core about a player it is about to draw: identity and motion this frame. One
 * instance is reused for all players (fill it, then call {@link Cosmetics#frame}); values are in blocks per tick,
 * degrees and ticks as Minecraft has them.
 */
public final class PlayerInput {
    public UUID id;
    /** The player of this client. */
    public boolean self;
    /** Drawn in the cosmetics menu preview (only for the own player, never sent anywhere). */
    public boolean preview;
    /** Age in ticks plus the partial tick. */
    public double age;
    public float groundSpeed;
    public float verticalSpeed;
    public boolean onGround = true;
    public boolean sneaking;
    public boolean sprinting;
    public boolean swimming;
    public boolean gliding;
    public boolean invisible;
    public boolean firstPerson;
    /** The own player is seen from the front (F5 pressed twice). */
    public boolean seenFromFront;
    /** The eyes are under water. */
    public boolean underwater;
    /** Head turn relative to the body (degrees). */
    public float headYaw;
    public float headPitch;
    public float bodyYaw;
    public float limbSwing;
    public float limbAmount;
    /** Where the player's feet are drawn in the world (between two ticks). */
    public double x;
    public double y;
    public double z;
    /** Sits in or on something, sleeps or is dead: pets are away meanwhile. */
    public boolean riding;
    /** How much lower than {@link #y} Minecraft draws the model (sneaking), in blocks. */
    public float drop;
    /** Size of the player (attribute "scale", Minecraft 1.20.5 and newer). */
    public float scale = 1;
    /**
     * The texture id of the player's skin (standard layout of 64 x 64), the default one too, as the version's texture functions
     * take it; {@code null} if unknown.
     */
    public String skin;
    /** The skin is made for arms three pixels wide. */
    public boolean slim;
    /** The blocks around the player, {@code null} if the version cannot tell. */
    public Follower.Blocks blocks;
    /**
     * Number of the picture being drawn, 0 if unknown. A player can be drawn more than once in one (shadows of a shader
     * pack), but its pets move on only once.
     */
    public int frame;
    /** Only the pets are wanted ({@link Cosmetics#pets}). */
    boolean petsOnly;

    /** Back to defaults before filling it for the next player. */
    public PlayerInput reset() {
        id = null;
        self = false;
        preview = false;
        age = 0;
        groundSpeed = 0;
        verticalSpeed = 0;
        onGround = true;
        sneaking = false;
        sprinting = false;
        swimming = false;
        gliding = false;
        invisible = false;
        firstPerson = false;
        seenFromFront = false;
        underwater = false;
        headYaw = 0;
        headPitch = 0;
        bodyYaw = 0;
        limbSwing = 0;
        limbAmount = 0;
        x = 0;
        y = 0;
        z = 0;
        riding = false;
        drop = 0;
        scale = 1;
        skin = null;
        slim = false;
        blocks = null;
        frame = 0;
        petsOnly = false;
        return this;
    }

    /** Player state name for cosmetic animations. */
    String state() {
        if (swimming) {
            return "swim";
        }
        if (gliding) {
            return "fly";
        }
        // before the air: crouching bends the body there too, wings raised for a jump would reach above the head
        if (sneaking) {
            return "sneak";
        }
        if (!onGround) {
            return verticalSpeed > 0.02f ? "jump" : "fall";
        }
        if (groundSpeed > 0.2f || sprinting && groundSpeed > 0.05f) {
            return "run";
        }
        if (groundSpeed > 0.02f) {
            return "walk";
        }
        return "idle";
    }

    /** Fallback chain: run → walk → idle, jump/fall → air → idle, fly → air → idle. */
    static String fallback(String state) {
        return switch (state) {
            case "run" -> "walk";
            case "jump", "fall", "fly" -> "air";
            default -> "idle";
        };
    }
}
