package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

import java.util.ArrayList;
import java.util.List;

/**
 * The beat of the music that is playing, for emotes with {@link EmoteDefinition#beats}. Either whoever plays the music
 * knows its tempo ({@link #play}, a jam track) or the player taps along ({@link #tap}). Without a beat emotes run at
 * their own speed. Times are seconds on {@link Cosmetics#now()}'s clock.
 */
public final class BeatClock {
    static final double MIN_BPM = 40;
    static final double MAX_BPM = 240;
    /** Fewer taps say too little about the tempo. */
    public static final int MIN_TAPS = 4;
    /** After a longer pause (seconds) tapping starts anew. */
    private static final double TAP_PAUSE = 2;
    private static final int MAX_TAPS = 32;
    /** An emote started this shortly after a beat (in beats) still belongs to it. */
    private static final double LATE = 0.2;

    private final List<Double> taps = new ArrayList<>();
    private double first;
    /** Seconds from beat to beat, 0 without a beat. */
    private double period;

    /** A track with a known tempo, whose first beat is or was at {@code firstBeat}. */
    public void play(double bpm, double firstBeat) {
        taps.clear();
        if (bpm >= MIN_BPM && bpm <= MAX_BPM) {
            period = 60 / bpm;
            first = firstBeat;
        } else {
            period = 0;
        }
    }

    /** The music ended. */
    public void stop() {
        taps.clear();
        period = 0;
    }

    /** The player taps on a beat. The tempo so far stays until there are enough taps for a new one. */
    public void tap(double now) {
        if (!taps.isEmpty() && now - taps.get(taps.size() - 1) > TAP_PAUSE) {
            taps.clear();
        }
        if (taps.size() == MAX_TAPS) {
            taps.remove(0);
        }
        taps.add(now);
        int n = taps.size();
        if (n < MIN_TAPS) {
            return;
        }
        // straight line through the taps (least squares): single taps that miss the beat hardly count
        double meanIndex = (n - 1) / 2.0;
        double origin = taps.get(0);
        double meanTime = 0;
        for (double t : taps) {
            meanTime += (t - origin) / n;
        }
        double up = 0;
        double down = 0;
        for (int i = 0; i < n; i++) {
            up += (i - meanIndex) * (taps.get(i) - origin - meanTime);
            down += (i - meanIndex) * (i - meanIndex);
        }
        double p = up / down;
        if (p >= 60 / MAX_BPM && p <= 60 / MIN_BPM) {
            period = p;
            first = origin + meanTime - p * meanIndex;
        }
    }

    /** Taps so far that are still too few for a tempo, 0 otherwise (also after the player gave up). */
    public int counting(double now) {
        return taps.size() < MIN_TAPS && !taps.isEmpty() && now - taps.get(taps.size() - 1) <= TAP_PAUSE ? taps.size() : 0;
    }

    public boolean running() {
        return period > 0;
    }

    /** Rounded tempo, 0 without a beat. */
    public int bpm() {
        return period > 0 ? (int) Math.round(60 / period) : 0;
    }

    /** Beats since the first one. */
    double beat(double now) {
        return (now - first) / period;
    }

    /**
     * How far (seconds) the animation {@code a} of an emote started at {@code start} is right now, {@link Double#NaN} if no
     * beat says so. Loops are always at the same point of the bar, so all players dance alike; everything else begins
     * with the next beat.
     */
    double time(EmoteDefinition e, Animation a, double start, double now) {
        if (period <= 0 || e.beats() <= 0 || a.length() <= 0) {
            return Double.NaN;
        }
        double beats = e.beats();
        double at = beat(now);
        if (a.loop() == Animation.Loop.LOOP) {
            return (at - Math.floor(at / beats) * beats) / beats * a.length();
        }
        return Math.max(0, at - Math.ceil(beat(start) - LATE)) / beats * a.length();
    }
}
