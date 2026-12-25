package dev.lumora.core.perf;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.ChoiceSetting;
import dev.lumora.api.config.IntegerSetting;
import dev.lumora.api.config.Setting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientStoppingEvent;
import dev.lumora.core.Platform;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Built-in module "Performance": the switches of Lumora's performance engine. Every optimization the running Minecraft
 * version supports gets its own switch (all on by default); the others stay off and are listed with the reason under
 * "Status". Switching the module off turns every optimization off.
 * <p>
 * The limits below them ({@link RenderLimits}) do change what is seen; they start at Minecraft's own values.
 * <p>
 * The startup optimization works before the module is loaded: the Lumora Loader reads this module's saved settings
 * ({@code config/lumora/addons.json} and {@code config/lumora/addons/lumora-performance.json}) at the next start.
 */
public final class PerformanceModule implements LumoraAddon {
    public static final String ID = "lumora-performance";
    static final String K = "lumora.performance.";
    private static final String UNLIMITED = "unlimited";

    private final Platform platform;
    private final Map<Optimization, BooleanSetting> switches = new EnumMap<>(Optimization.class);
    private final List<Runnable> limits = new ArrayList<>();
    private boolean enabled;

    public PerformanceModule(Platform platform) {
        this.platform = platform;
        PerformanceEngine.declareSupported(platform.optimizations());
    }

    @Override
    public void onInitialize(AddonContext context) {
        SettingsGroup s = context.configuration().settings();
        for (Optimization o : Optimization.values()) {
            if (!PerformanceEngine.isSupported(o)) {
                continue;
            }
            BooleanSetting b = s.toggle(o.key(), true).name(K + o.key()).description(K + o.key() + ".description")
                    .section(K + "section");
            b.onChange(v -> apply(o));
            switches.put(o, b);
        }
        limits(s);
        s.button("status", () -> context.notifications().info(context.translations().translate(K + "status.title"), status(context)))
                .name(K + "status").section(K + "section.status");
    }

    private void limits(SettingsGroup s) {
        Set<RenderLimit> supported = platform.renderLimits();
        String particles = K + "section.particles";
        if (supported.contains(RenderLimit.PARTICLE_LIMIT)) {
            ChoiceSetting max = s.dropdown("particle_limit", UNLIMITED, UNLIMITED, "8000", "4000", "2000", "1000", "500", "250")
                    .name(K + "particle_limit").description(K + "particle_limit.description").section(particles);
            limit(max, () -> RenderLimits.particleLimit = max.get().equals(UNLIMITED) ? 0 : Integer.parseInt(max.get()));
        }
        if (supported.contains(RenderLimit.PARTICLE_KINDS)) {
            for (ParticleKind kind : ParticleKind.values()) {
                BooleanSetting show = s.toggle("particle_" + kind.key(), true).name(K + "particle_" + kind.key()).section(particles);
                limit(show, () -> RenderLimits.hide(kind, !show.get()));
            }
        }
        String distances = K + "section.distances";
        if (supported.contains(RenderLimit.WEATHER_RADIUS)) {
            IntegerSetting radius = blocks(s, "weather_radius", RenderLimits.WEATHER_MAX, 2, 1).section(distances);
            limit(radius, () -> RenderLimits.weatherRadius = radius.get());
        }
        if (supported.contains(RenderLimit.BLOCK_ENTITY_DISTANCE)) {
            for (BlockEntityKind kind : BlockEntityKind.values()) {
                IntegerSetting distance = blocks(s, "distance_" + kind.key(), RenderLimits.BLOCK_ENTITY_MAX, 8, 8).section(distances);
                limit(distance, () -> RenderLimits.distance(kind, distance.get()));
            }
        }
        if (supported.contains(RenderLimit.SHADOW_DISTANCE)) {
            IntegerSetting shadows = blocks(s, "distance_shadows", RenderLimits.SHADOW_MAX, 2, 2).section(distances);
            limit(shadows, () -> RenderLimits.shadowDistanceSq = (double) shadows.get() * shadows.get());
        }
    }

    private static IntegerSetting blocks(SettingsGroup s, String key, int max, int min, int step) {
        return s.slider(key, max, min, max).step(step).name(K + key).description(K + key + ".description");
    }

    /** The limit follows its setting while the module is on. */
    private void limit(Setting<?> setting, Runnable apply) {
        limits.add(apply);
        setting.onChange(v -> {
            if (enabled) {
                apply.run();
            }
        });
    }

    @Override
    public void onEnable(AddonContext context) {
        enabled = true;
        for (Optimization o : Optimization.values()) {
            apply(o);
        }
        limits.forEach(Runnable::run);
        context.events().subscribe(ClientStoppingEvent.class, e -> PerformanceEngine.allOff());
    }

    @Override
    public void onDisable(AddonContext context) {
        enabled = false;
        PerformanceEngine.allOff();
        RenderLimits.reset();
    }

    private void apply(Optimization o) {
        BooleanSetting b = switches.get(o);
        boolean on = enabled && b != null && b.get();
        PerformanceEngine.set(o, on);
    }

    /** One line per optimization: on, off or why not available; the culling numbers of the last pass. */
    String status(AddonContext context) {
        var tr = context.translations();
        StringBuilder sb = new StringBuilder();
        for (Optimization o : Optimization.values()) {
            String state;
            if (!PerformanceEngine.isSupported(o)) {
                String note = platform.optimizationNote(o);
                state = tr.translate(note != null ? note : K + "unsupported");
            } else {
                state = tr.translate(PerformanceEngine.isActive(o) ? K + "on" : K + "off");
            }
            sb.append(tr.translate(K + o.key())).append(": ").append(state).append('\n');
        }
        OcclusionCuller c = PerformanceEngine.culler();
        if (c != null && PerformanceEngine.entityCulling) {
            sb.append(tr.translate(K + "status.culling", c.lastHidden(), c.lastChecked(),
                    String.format(java.util.Locale.ROOT, "%.2f", c.lastPassNanos() / 1e6))).append('\n');
        }
        sb.append(tr.translate(K + "status.particles", Particles.live()));
        return sb.toString().strip();
    }
}
