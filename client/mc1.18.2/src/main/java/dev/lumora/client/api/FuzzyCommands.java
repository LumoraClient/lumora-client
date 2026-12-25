package dev.lumora.client.api;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import dev.lumora.core.chat.text.FuzzyMatch;
import dev.lumora.core.extras.ChatModule;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Command suggestions with gaps and typos (chat module): only when Minecraft finds nothing for the typed word, all
 * possible words at this place are matched loosely ({@link FuzzyMatch}).
 */
public final class FuzzyCommands {
    private static final int MAX = 30;

    private FuzzyCommands() {
    }

    public static <S> CompletableFuture<Suggestions> suggest(CommandDispatcher<S> commands, ParseResults<S> parse, int cursor) {
        CompletableFuture<Suggestions> vanilla = commands.getCompletionSuggestions(parse, cursor);
        if (!ChatModule.fuzzyCommands()) {
            return vanilla;
        }
        String text = parse.getReader().getString();
        int first = text.startsWith("/") ? 1 : 0;
        if (cursor > text.length() || cursor <= first) {
            return vanilla;
        }
        int start = Math.max(first, text.lastIndexOf(' ', cursor - 1) + 1);
        String word = text.substring(start, cursor);
        if (word.length() < 2 || !word.matches("[\\p{L}\\p{N}_.:/+-]+")) {
            return vanilla; // selectors, quotes and data tags stay as they are
        }
        return vanilla.thenCompose(found -> {
            if (!found.isEmpty()) {
                return CompletableFuture.completedFuture(found);
            }
            StringReader before = new StringReader(text.substring(0, start));
            before.setCursor(first);
            return commands.getCompletionSuggestions(commands.parse(before, parse.getContext().getSource()), start)
                    .thenApply(all -> ranked(all, word, StringRange.between(start, cursor)));
        });
    }

    private static Suggestions ranked(Suggestions all, String word, StringRange range) {
        List<String> names = new ArrayList<>();
        for (Suggestion s : all.getList()) {
            names.add(s.getText());
        }
        List<Suggestion> out = new ArrayList<>();
        for (String name : FuzzyMatch.rank(word, names, MAX)) {
            out.add(new Suggestion(range, name));
        }
        return new Suggestions(range, out);
    }
}
