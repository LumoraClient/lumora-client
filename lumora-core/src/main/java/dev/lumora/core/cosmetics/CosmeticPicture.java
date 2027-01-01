package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pictures of single cosmetics and emotes for the menus, computed without Minecraft: the cosmetic on the part of a figure it
 * belongs to (a hat on a head, shoes on legs, a pet alone) or the figure in the pose of the emote, as large as it fits. The same in all versions and also outside a world.
 * Not for more than one thread at a time.
 */
public final class CosmeticPicture {
    /** Every pixel is the mean of this many in both directions. */
    private static final int FINE = 2;
    /** Size of the first try, which only tells where something is painted. */
    private static final int TRY = 192;
    private static final int TRY_SCALE = 2;
    private static final int MIN_ALPHA = 26;
    /** The figure that wears them, in the layout of a skin. */
    private static final String FIGURE = "lumora:textures/cosmetics/mini_me.png";
    /** The moment of the animations that is shown (seconds). */
    private static final double START = 100;
    private static final double LATER = 2.2;
    private static final double PITCH = Math.toRadians(14);

    /** A box of the figure: x, y (down from the neck), z, width, height, depth, its place in the skin and that of its second layer. */
    private enum Part {
        HEAD(-4, -8, -4, 8, 8, 8, 0, 0, 32, 0, 0.5f),
        BODY(-4, 0, -2, 8, 12, 4, 16, 16, 16, 32, 0.25f),
        RIGHT_ARM(-8, 0, -2, 4, 12, 4, 40, 16, 40, 32, 0.25f),
        LEFT_ARM(4, 0, -2, 4, 12, 4, 32, 48, 48, 48, 0.25f),
        RIGHT_LEG(-4, 12, -2, 4, 12, 4, 0, 16, 0, 32, 0.25f),
        LEFT_LEG(0, 12, -2, 4, 12, 4, 16, 48, 0, 48, 0.25f);

        final int[] box;
        final float outer;

        Part(int x, int y, int z, int w, int h, int d, int u, int v, int u2, int v2, float outer) {
            box = new int[] {x, y, z, w, h, d, u, v, u2, v2};
            this.outer = outer;
        }
    }

    private static final Part[] BUST = {Part.HEAD, Part.BODY, Part.RIGHT_ARM, Part.LEFT_ARM};

    /** Blocks per pixel of the player's model. */
    private static final double BLOCK = 0.9375 / 16;
    /** So many moments of an emote are compared to find the one that shows it best. */
    private static final int MOMENTS = 24;
    /** Two players are at least this far apart (blocks), or their heads would be one. */
    private static final double APART = 0.62;
    /** Bent further than this (radians) is more than a nod. */
    private static final double LEANS = 0.5;

    /** Somebody in the picture: what is seen of the body, what it wears or holds, and where each part is ({@code null}: standing still). */
    private record Figure(Part[] parts, PlayerFrame frame, double[][] places, float white) {
    }

    private record Image(int width, int height, int[] pixels) {
    }

    /** Has only the one cosmetic on that is being drawn; what the player wears is not touched. */
    private final Cosmetics cosmetics;
    /** The second player of a synced emote. */
    private final Cosmetics partner;
    private final CosmeticRegistry registry;
    private final CosmeticsState state = new CosmeticsState(null);
    private final Map<String, Image> textures = new ConcurrentHashMap<>();
    // the picture being drawn
    private int w;
    private int h;
    private int[] color;
    private float[] depth;
    private double cos;
    private double sin;
    private double scale;
    private double midX;
    private double midY;
    /** Of the figure being painted, and of its part. */
    private double[][] places;
    private double[] place;
    private float white;

    public CosmeticPicture(CosmeticRegistry registry) {
        this.registry = registry;
        partner = new Cosmetics(registry, new CosmeticsState(null));
        cosmetics = new Cosmetics(registry, state);
        cosmetics.options(true, false, true, false);
        cosmetics.uploader((key, width, height, argb) -> {
            textures.put(key, new Image(width, height, argb));
            return key;
        });
    }

    /** ARGB, row by row; {@code null} if there is nothing to see (name tags, broken files). */
    public int[] draw(CosmeticDefinition d, CosmeticsState.Options o, int width, int height) {
        if (d.model() == null || width <= 0 || height <= 0) {
            return null;
        }
        state.setOptionsQuiet(d.id(), o);
        cosmetics.setPreview(java.util.List.of(d.id()));
        // a pet turns to the side, wings and capes are seen from behind
        double yaw = d.previewYaw() == 0 ? 28 : Math.abs(d.previewYaw()) > 90 ? d.previewYaw() + 24 : d.previewYaw();
        cosmetics.previewYaw(yaw);
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.preview = true;
        in.groundSpeed = CosmeticSlot.of(d.slot()) == CosmeticSlot.PARTICLES ? 0.1f : 0; // a trail needs somebody who walks
        // anew from the start, so that it is always the same picture, and far enough into it for the pose to be reached
        cosmetics.reset();
        cosmetics.moment(START);
        cosmetics.frame(in);
        cosmetics.moment(START + LATER);
        in.age = LATER * 20;
        PlayerFrame f = cosmetics.frame(in);
        for (int i = 0; i < 100 && cosmetics.preparing(); i++) { // a picked colour needs its textures first
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            f = cosmetics.frame(in);
        }
        if (f == null || f.count() == 0) {
            return null;
        }
        return picture(yaw, width, height, new Figure(figure(d), f, null, 0));
    }

    /** The player at the moment an emote is known by, a synced one with both players; {@code null} if nothing is to be seen. */
    public int[] draw(EmoteDefinition e, int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        // in a game the winner and the loser
        java.util.List<EmoteDefinition> choices = registry.choices(e);
        EmoteDefinition one = choices.size() > 1 ? choices.get(1) : e;
        EmoteDefinition other = choices.isEmpty() ? e : choices.get(0);
        double yaw = e.synced() ? 62 : 16;
        double apart = Math.max(APART, e.distance());
        cosmetics.setPreview(java.util.List.of());
        double best = 0;
        double most = Double.NEGATIVE_INFINITY;
        double length = Math.max(0.1, e.keyframes().length() - 0.3);
        for (int i = 0; i <= MOMENTS; i++) {
            double t = 0.25 + length * i / MOMENTS;
            PlayerFrame a = pose(cosmetics, one, e.keyframes(), t, yaw);
            PlayerFrame b = e.synced() ? pose(partner, other, e.partner(), t, yaw) : null;
            double shown = a == null || e.synced() && b == null ? -1000 : shown(a, b, apart);
            if (shown > most + 1e-6) {
                most = shown;
                best = t;
            }
        }
        PlayerFrame a = pose(cosmetics, one, e.keyframes(), best, yaw);
        if (a == null) {
            return null;
        }
        if (!e.synced() && Math.abs(a.pose().rootRotX()) + Math.abs(a.pose().rotation(AttachPoint.BODY.ordinal(), 0, 0)) > LEANS) {
            yaw = 58; // who lies or bends down is seen better from the side
            a = pose(cosmetics, one, e.keyframes(), best, yaw);
        }
        Part[] parts = !e.synced() && (a.pose().hasRoot() || a.pose().moves(AttachPoint.RIGHT_LEG.ordinal())
                || a.pose().moves(AttachPoint.LEFT_LEG.ordinal()) || a.pose().painted() > 0) ? Part.values() : BUST;
        Figure first = new Figure(parts, a, places(a.pose(), 0, false), a.pose().flash());
        PlayerFrame b = e.synced() ? pose(partner, other, e.partner(), best, yaw) : null;
        return b == null ? picture(yaw, width, height, first)
                : picture(yaw, width, height, first, new Figure(parts, b, places(b.pose(), apart, true), b.pose().flash()));
    }

    /** One player {@code t} seconds into a part of an emote. */
    private static PlayerFrame pose(Cosmetics c, EmoteDefinition e, dev.lumora.core.cosmetics.anim.Animation part, double t, double yaw) {
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.preview = true;
        in.age = t * 20;
        c.previewYaw(yaw);
        c.reset();
        c.moment(START);
        c.previewPart(e, part);
        c.moment(START + t);
        return c.frame(in);
    }

    /** How well a moment shows what the emote is: how far everything is from standing still, and for two how close their hands are. */
    private static double shown(PlayerFrame a, PlayerFrame b, double distance) {
        EmotePose p = a.pose();
        if (p.hasScale() && p.scaleY() < 0.9f) {
            return -500; // about to vanish
        }
        double[][] at = places(p, 0, false);
        double sum = 60 * p.painted() * p.paintSeen() + 30 * p.choice() + 12 * p.flash();
        for (AttachPoint part : AttachPoint.values()) {
            if (part != AttachPoint.ROOT) {
                sum += moved(at, part);
            }
        }
        if (b != null) {
            double[] hand = put(at[AttachPoint.RIGHT_ARM.ordinal()], -6, 11, 0);
            double[] theirs = put(places(b.pose(), distance, true)[AttachPoint.RIGHT_ARM.ordinal()], -6, 11, 0);
            sum += 30 * b.pose().choice() - 3 * Math.sqrt(sq(hand[0] - theirs[0]) + sq(hand[1] - theirs[1]) + sq(hand[2] - theirs[2]));
        }
        return sum;
    }

    /** How far the end of a part is from where it is on somebody standing still. */
    private static double moved(double[][] at, AttachPoint part) {
        double x = part.pivotX;
        double y = part == AttachPoint.HEAD ? -6 : part == AttachPoint.BODY ? 0 : 24 - part.pivotY + 10;
        double z = part == AttachPoint.HEAD ? -4 : 0;
        double[] to = put(at[part.ordinal()], x, y, z);
        return Math.sqrt(sq(to[0] - x) + sq(to[1] - y) + sq(to[2] - z));
    }

    private static double sq(double v) {
        return v * v;
    }

    /** Where every part is in an emote, as three rows of a matrix each; the partner stands opposite. */
    private static double[][] places(EmotePose pose, double distance, boolean opposite) {
        double[] all = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
        if (pose.hasRoot()) {
            // Minecraft moves the whole player in blocks from the feet, x and y the other way round
            double[] in = {-BLOCK, 0, 0, 0, 0, -BLOCK, 0, 24 * BLOCK, 0, 0, BLOCK, 0};
            double[] back = {-1 / BLOCK, 0, 0, 0, 0, -1 / BLOCK, 0, 24, 0, 0, 1 / BLOCK, 0};
            double[] size = {pose.scaleX(), 0, 0, 0, 0, pose.scaleY(), 0, 0, 0, 0, pose.scaleZ(), 0};
            all = times(back, times(turn(pose.rootRotX(), pose.rootRotY(), pose.rootRotZ(), pose.rootX(), pose.rootY(), pose.rootZ()), times(size, in)));
        }
        if (opposite) {
            all = times(new double[] {-1, 0, 0, 0, 0, 1, 0, 0, 0, 0, -1, -distance / BLOCK}, all);
        }
        double[][] out = new double[AttachPoint.values().length][];
        for (AttachPoint p : AttachPoint.values()) {
            int i = p.ordinal();
            if (p == AttachPoint.ROOT) {
                out[i] = all;
                continue;
            }
            double y = 24 - p.pivotY;
            double[] part = turn(pose.rotation(i, 0, 0), pose.rotation(i, 1, 0), pose.rotation(i, 2, 0),
                    pose.position(i, 0, p.pivotX), pose.position(i, 1, (float) y), pose.position(i, 2, p.pivotZ));
            out[i] = times(all, times(part, new double[] {1, 0, 0, -p.pivotX, 0, 1, 0, -y, 0, 0, 1, -p.pivotZ}));
        }
        return out;
    }

    /** First around x, then y, then z, then moved. */
    private static double[] turn(double rx, double ry, double rz, double x, double y, double z) {
        double cx = Math.cos(rx);
        double sx = Math.sin(rx);
        double cy = Math.cos(ry);
        double sy = Math.sin(ry);
        double cz = Math.cos(rz);
        double sz = Math.sin(rz);
        return new double[] {cz * cy, cz * sy * sx - sz * cx, cz * sy * cx + sz * sx, x,
                sz * cy, sz * sy * sx + cz * cx, sz * sy * cx - cz * sx, y,
                -sy, cy * sx, cy * cx, z};
    }

    private static double[] times(double[] a, double[] b) {
        double[] out = new double[12];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 4; c++) {
                out[r * 4 + c] = a[r * 4] * b[c] + a[r * 4 + 1] * b[4 + c] + a[r * 4 + 2] * b[8 + c] + (c == 3 ? a[r * 4 + 3] : 0);
            }
        }
        return out;
    }

    private static double[] put(double[] m, double x, double y, double z) {
        return new double[] {m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11]};
    }

    private int[] picture(double yaw, int width, int height, Figure... figures) {
        cos = Math.cos(Math.toRadians(-yaw));
        sin = Math.sin(Math.toRadians(-yaw));
        // where something is painted: first roughly, then as large as the small picture allows; then the picture itself
        w = TRY;
        h = TRY;
        scale = TRY_SCALE;
        midX = 0;
        midY = 0;
        paint(figures);
        if (!fit(TRY, TRY)) {
            return null;
        }
        paint(figures);
        if (!fit(width * FINE, height * FINE)) {
            return null;
        }
        paint(figures);
        return smaller(width, height);
    }

    /** Sets middle and size so that what is painted now fills a picture of this size. */
    private boolean fit(int width, int height) {
        int[] at = painted();
        if (at == null) {
            return false;
        }
        midX += ((at[0] + at[2]) / 2.0 - w / 2.0) / scale;
        midY += ((at[1] + at[3]) / 2.0 - h / 2.0) / scale;
        scale *= Math.min(width * 0.92 / (at[2] - at[0]), height * 0.92 / (at[3] - at[1]));
        w = width;
        h = height;
        return true;
    }

    private static Part[] figure(CosmeticDefinition d) {
        CosmeticSlot s = CosmeticSlot.of(d.slot());
        if (d.follow() != null) {
            return new Part[0];
        }
        if (s == null) {
            return Part.values();
        }
        return switch (s) {
            case HEAD, FACE, EYES, EARS, FOREHEAD, ABOVE_HEAD, BEHIND_HEAD -> new Part[] {Part.HEAD};
            case NECK, SHOULDERS, CHEST, BACK, WINGS, CAPE, SHOULDER_PET -> BUST;
            case ARMS, HANDS -> new Part[] {Part.BODY, Part.RIGHT_ARM, Part.LEFT_ARM};
            case WAIST -> new Part[] {Part.BODY, Part.RIGHT_ARM, Part.LEFT_ARM, Part.RIGHT_LEG, Part.LEFT_LEG};
            case LEGS, FEET -> new Part[] {Part.RIGHT_LEG, Part.LEFT_LEG};
            default -> Part.values();
        };
    }

    private void paint(Figure... figures) {
        color = new int[w * h];
        depth = new float[w * h];
        Arrays.fill(depth, -Float.MAX_VALUE);
        for (Figure f : figures) {
            places = f.places;
            white = f.white;
            paint(f.parts, f.frame);
        }
    }

    private void paint(Part[] parts, PlayerFrame f) {
        Image skin = texture(FIGURE);
        if (skin != null) {
            for (Part p : parts) {
                place = places == null ? null : places[p.ordinal()]; // the same order as the attach points
                int[] b = p.box;
                box(b, b[6], b[7], 0, skin);
                box(b, b[8], b[9], p.outer, skin);
            }
        }
        float[][] v = new float[4][5];
        for (int i = 0; i < f.count(); i++) {
            PlayerFrame.Item item = f.item(i);
            Image t = texture(item.texture());
            if (t == null) {
                continue;
            }
            boolean glows = item.render() == RenderMode.EMISSIVE;
            for (AttachPoint p : AttachPoint.values()) {
                place = places == null ? null : places[p.ordinal()];
                float[] m = item.mesh().data(p);
                for (int q = 0; q < item.mesh().vertices(p); q += 4) {
                    for (int k = 0; k < 4; k++) {
                        int o = (q + k) * CosmeticMesh.STRIDE;
                        v[k][0] = m[o] * 16 + p.pivotX;
                        v[k][1] = m[o + 1] * 16 + 24 - p.pivotY;
                        v[k][2] = m[o + 2] * 16 + p.pivotZ;
                        v[k][3] = m[o + 3];
                        v[k][4] = m[o + 4];
                    }
                    int o = q * CosmeticMesh.STRIDE;
                    quad(v, t, item.color(), glows ? 1 : light(m[o + 5], m[o + 6], m[o + 7]), !glows);
                }
            }
        }
    }

    /** Six sides in the layout of a skin; {@code g}: how much larger than the box. */
    private void box(int[] b, int u, int v, float g, Image skin) {
        float x0 = b[0] - g;
        float y0 = b[1] - g;
        float z0 = b[2] - g;
        float x1 = b[0] + b[3] + g;
        float y1 = b[1] + b[4] + g;
        float z1 = b[2] + b[5] + g;
        int wide = b[3];
        int high = b[4];
        int deep = b[5];
        side(new float[] {x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0}, u + deep, v + deep, wide, high, 0, 0, -1, skin);
        side(new float[] {x1, y0, z1, x0, y0, z1, x0, y1, z1, x1, y1, z1}, u + 2 * deep + wide, v + deep, wide, high, 0, 0, 1, skin);
        side(new float[] {x0, y0, z1, x0, y0, z0, x0, y1, z0, x0, y1, z1}, u, v + deep, deep, high, -1, 0, 0, skin);
        side(new float[] {x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0}, u + deep + wide, v + deep, deep, high, 1, 0, 0, skin);
        side(new float[] {x0, y0, z1, x1, y0, z1, x1, y0, z0, x0, y0, z0}, u + deep, v, wide, deep, 0, -1, 0, skin);
        side(new float[] {x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1}, u + deep + wide, v, wide, deep, 0, 1, 0, skin);
    }

    private void side(float[] c, float u, float v, float uw, float vh, float nx, float ny, float nz, Image skin) {
        float[][] q = new float[4][];
        for (int k = 0; k < 4; k++) {
            q[k] = new float[] {c[k * 3], c[k * 3 + 1], c[k * 3 + 2], (u + (k == 1 || k == 2 ? uw : 0)) / 64, (v + (k > 1 ? vh : 0)) / 64};
        }
        quad(q, skin, -1, light(nx, ny, nz), true);
    }

    /** Two lamps as in Minecraft's menus, one to the left and one to the right above the viewer. */
    private float light(float nx, float ny, float nz) {
        double x = nx;
        double y = ny;
        double z = nz;
        if (place != null) {
            x = place[0] * nx + place[1] * ny + place[2] * nz;
            y = place[4] * nx + place[5] * ny + place[6] * nz;
            z = place[8] * nx + place[9] * ny + place[10] * nz;
        }
        double x2 = x * cos + z * sin;
        double z2 = -x * sin + z * cos;
        double left = Math.max(0, (-0.55 * x2 - 0.75 * y - 0.6 * z2) / 1.11);
        double right = Math.max(0, (0.7 * x2 - 0.5 * y - 0.3 * z2) / 0.91);
        return (float) Math.min(1, 0.48 + 0.55 * left + 0.2 * right);
    }

    private void quad(float[][] v, Image t, int tint, float light, boolean solid) {
        double[][] p = new double[4][];
        for (int k = 0; k < 4; k++) {
            double[] at = place == null ? new double[] {v[k][0], v[k][1], v[k][2]} : put(place, v[k][0], v[k][1], v[k][2]);
            double x = at[0] * cos + at[2] * sin;
            double z = -at[0] * sin + at[2] * cos;
            double y = at[1] - 8;
            p[k] = new double[] {w / 2.0 + (x - midX) * scale, h / 2.0 + (y * Math.cos(PITCH) - z * Math.sin(PITCH) - midY) * scale,
                    -(y * Math.sin(PITCH) + z * Math.cos(PITCH))};
        }
        triangle(p, v, 0, 1, 2, t, tint, light, solid);
        triangle(p, v, 0, 2, 3, t, tint, light, solid);
    }

    private void triangle(double[][] p, float[][] v, int i, int j, int k, Image t, int tint, float light, boolean solid) {
        double[] a = p[i];
        double[] b = p[j];
        double[] c = p[k];
        double area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
        if (Math.abs(area) < 1e-6) {
            return;
        }
        int x0 = (int) Math.max(0, Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
        int x1 = (int) Math.min(w - 1, Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int y0 = (int) Math.max(0, Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
        int y1 = (int) Math.min(h - 1, Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                double px = x + 0.5;
                double py = y + 0.5;
                double wa = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / area;
                double wb = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / area;
                double wc = 1 - wa - wb;
                if (wa < 0 || wb < 0 || wc < 0) {
                    continue;
                }
                float z = (float) (wa * a[2] + wb * b[2] + wc * c[2]);
                int at = y * w + x;
                if (z <= depth[at]) {
                    continue;
                }
                int u = Math.floorMod((int) Math.floor((wa * v[i][3] + wb * v[j][3] + wc * v[k][3]) * t.width), t.width);
                int r = Math.floorMod((int) Math.floor((wa * v[i][4] + wb * v[j][4] + wc * v[k][4]) * t.height), t.height);
                int texel = t.pixels[r * t.width + u];
                int alpha = (texel >>> 24) * (tint >>> 24) / 255;
                if (alpha < MIN_ALPHA) {
                    continue;
                }
                color[at] = over(color[at], alpha, channel(texel, tint, 16, light), channel(texel, tint, 8, light), channel(texel, tint, 0, light));
                if (solid) {
                    depth[at] = z;
                }
            }
        }
    }

    private int channel(int texel, int tint, int shift, float light) {
        float c = (texel >> shift & 255) * (tint >> shift & 255) / 255 * light;
        return (int) (c + (255 - c) * white);
    }

    /** A colour painted over another one, which may be see-through itself. */
    private static int over(int below, int alpha, int r, int g, int b) {
        int rest = (below >>> 24) * (255 - alpha) / 255;
        int all = alpha + rest;
        return all << 24 | (r * alpha + (below >> 16 & 255) * rest) / all << 16 | (g * alpha + (below >> 8 & 255) * rest) / all << 8
                | (b * alpha + (below & 255) * rest) / all;
    }

    /** Left, top, right and bottom edge of what is painted, {@code null} for nothing. */
    private int[] painted() {
        int[] at = {w, h, 0, 0};
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (color[y * w + x] >>> 24 >= MIN_ALPHA) {
                    at[0] = Math.min(at[0], x);
                    at[1] = Math.min(at[1], y);
                    at[2] = Math.max(at[2], x + 1);
                    at[3] = Math.max(at[3], y + 1);
                }
            }
        }
        return at[2] > at[0] ? at : null;
    }

    private int[] smaller(int width, int height) {
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int a = 0;
                int r = 0;
                int g = 0;
                int b = 0;
                for (int k = 0; k < FINE * FINE; k++) {
                    int c = color[(y * FINE + k / FINE) * w + x * FINE + k % FINE];
                    int alpha = c >>> 24;
                    a += alpha;
                    r += (c >> 16 & 255) * alpha;
                    g += (c >> 8 & 255) * alpha;
                    b += (c & 255) * alpha;
                }
                out[y * width + x] = a == 0 ? 0 : a / (FINE * FINE) << 24 | r / a << 16 | g / a << 8 | b / a;
            }
        }
        return out;
    }

    private Image texture(String id) {
        Image t = textures.get(id);
        if (t == null) {
            t = load(id);
            textures.put(id, t);
        }
        return t.width == 0 ? null : t;
    }

    private static Image load(String id) {
        try (InputStream in = CosmeticPicture.class.getResourceAsStream("/assets/" + id.replace(':', '/'))) {
            BufferedImage b = in == null ? null : ImageIO.read(in);
            if (b != null) {
                return new Image(b.getWidth(), b.getHeight(), b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth()));
            }
        } catch (IOException e) {
            // as if it was missing
        }
        return new Image(0, 0, new int[0]);
    }
}
