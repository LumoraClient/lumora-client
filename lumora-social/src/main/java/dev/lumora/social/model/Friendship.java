package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.util.ArrayList;
import java.util.List;

/**
 * How far a friendship has come, from what both friends see anyway: how long it lasts and how much they played together.
 *
 * @param level   from 1 to {@link #MAX}
 * @param percent of the way to the next level, 100 at the highest one
 * @param badges  "days_&lt;n&gt;" and "hours_&lt;n&gt;", smallest first
 */
public record Friendship(int level, int percent, List<String> badges) {
    /** The points each level begins with. A day is one point, an hour together two. */
    private static final long[] LEVELS = {0, 10, 30, 75, 150, 300, 600, 1000, 1750, 3000};
    public static final int MAX = LEVELS.length;
    private static final int[] DAYS = {30, 180, 365, 730};
    private static final int[] HOURS = {10, 50, 100, 500};

    /** @param minutes the two were on the same server */
    public static Friendship of(long since, long minutes, long now) {
        long days = Math.max(0, now - since) / 86_400_000;
        long points = days + minutes / 30;
        int level = MAX;
        while (points < LEVELS[level - 1]) {
            level--;
        }
        long from = LEVELS[level - 1];
        int percent = level == MAX ? 100 : (int) ((points - from) * 100 / (LEVELS[level] - from));
        List<String> badges = new ArrayList<>();
        for (int d : DAYS) {
            if (days >= d) {
                badges.add("days_" + d);
            }
        }
        for (int h : HOURS) {
            if (minutes >= h * 60L) {
                badges.add("hours_" + h);
            }
        }
        return new Friendship(level, percent, List.copyOf(badges));
    }

    static Friendship read(JsonObject o) {
        if (o == null) {
            return null;
        }
        List<String> badges = Js.strings(o, "badges");
        badges.removeIf(b -> !b.matches("(days|hours)_[0-9]{1,5}"));
        return new Friendship((int) Math.max(1, Math.min(MAX, Js.num(o, "level", 1))), (int) Math.max(0, Math.min(100, Js.num(o, "percent", 0))),
                List.copyOf(badges));
    }

    public JsonObject json() {
        return Js.obj().put("level", level).put("percent", percent).put("badges", Js.array(badges, Js::prim)).json();
    }
}
