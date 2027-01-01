package dev.lumora.client.api;

import dev.lumora.core.browser.WorldPlan;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.Difficulty;

/** Hands the choices from Lumora's create world menu to Minecraft's screen, which then creates the world itself. */
public final class NewWorld {
    private static WorldPlan next;

    private NewWorld() {
    }

    /** Runs {@code open}, which opens Minecraft's create world screen, with the values of {@code plan} filled in. */
    static void with(WorldPlan plan, Runnable open) {
        next = plan;
        try {
            open.run();
        } finally {
            next = null;
        }
    }

    /** Called before the screen that is being opened builds its widgets; does nothing for other ones. */
    public static void fill(WorldCreationUiState state) {
        WorldPlan plan = next;
        next = null;
        if (plan == null) {
            return;
        }
        state.setName(plan.name());
        state.setGameMode(switch (plan.mode()) {
            case SURVIVAL -> WorldCreationUiState.SelectedGameMode.SURVIVAL;
            case CREATIVE -> WorldCreationUiState.SelectedGameMode.CREATIVE;
            case HARDCORE -> WorldCreationUiState.SelectedGameMode.HARDCORE;
        });
        if (!plan.hardcore()) {
            state.setDifficulty(Difficulty.valueOf(plan.difficulty().name()));
            state.setAllowCommands(plan.cheats());
            state.setBonusChest(plan.bonusChest());
        }
        state.setSeed(plan.seed());
        state.setGenerateStructures(plan.structures());
        if (plan.type() != WorldPlan.Type.NORMAL) {
            state.getNormalPresetList().stream()
                    .filter(e -> e.preset() != null && e.preset().unwrapKey()
                            .filter(k -> k.identifier().toString().equals("minecraft:" + plan.type().id())).isPresent())
                    .findFirst().ifPresent(state::setWorldType);
        }
    }
}
