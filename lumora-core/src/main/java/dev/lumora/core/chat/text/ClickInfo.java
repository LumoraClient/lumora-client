package dev.lumora.core.chat.text;

/**
 * What a click on a piece of chat text does.
 *
 * @param value the link, command, file or text; never null
 */
public record ClickInfo(Kind kind, String value) {
    public enum Kind {
        OPEN_URL, OPEN_FILE, RUN_COMMAND, SUGGEST_COMMAND, COPY, OTHER;

        /** Kind for Minecraft's name of a click action ("open_url", "run_command", ...). */
        public static Kind of(String action) {
            if (action == null) {
                return OTHER;
            }
            return switch (action.toLowerCase(java.util.Locale.ROOT)) {
                case "open_url" -> OPEN_URL;
                case "open_file" -> OPEN_FILE;
                case "run_command" -> RUN_COMMAND;
                case "suggest_command" -> SUGGEST_COMMAND;
                case "copy_to_clipboard" -> COPY;
                default -> OTHER;
            };
        }
    }

    public ClickInfo {
        value = value == null ? "" : value;
    }
}
