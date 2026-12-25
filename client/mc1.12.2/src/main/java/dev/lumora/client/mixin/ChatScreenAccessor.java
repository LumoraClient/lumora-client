package dev.lumora.client.mixin;

import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Input field of the chat ("Privat antworten" in the chat module's message menu). */
@Mixin(ChatScreen.class)
public interface ChatScreenAccessor {
    @Accessor("chatField")
    TextFieldWidget lumora$input();

    /** Position in the list of sent messages (arrow keys). */
    @Accessor("messageHistorySize")
    void lumora$historyPos(int position);

    /** The Tab completion of the text field (the mappings have a wrong name for this class). */
    @Accessor("field_13320")
    net.minecraft.entity.ai.pathing.PathNodeMaker lumora$completer();

    /** A key press (smoke test). */
    @Invoker("keyPressed")
    void lumora$press(char character, int code);
}
