package dev.lumora.voice.ui;

import dev.lumora.api.render.HudGraphics;
import java.util.List;
import java.util.Objects;

/**
 * A small dialog with a paged list (audio devices, voice channels, block list): entries, page arrows next to the
 * title, a message line and a button row ("Fertig" on the left, the dialog's own buttons on the right). As many rows
 * as fit into the GUI height make one page (two to six), so the buttons stay on screen at every GUI scale. The list is
 * rebuilt whenever {@link #state()} changes, e.g. when the voice service announces new channels. A dialog with several
 * lists ({@link #tabbed()}) gets a row of tabs above the rows.
 */
abstract class ListDialog extends Dialog {
    static final int PAGE = 6, MIN_PAGE = 2, ROW = 26;
    /** Title, message line and button row around the rows. */
    private static final int FRAME = 112;
    /** Additional height of the tab row, and the gap between two tabs. */
    private static final int TABS = 24, TAB_GAP = 6;
    private int page, startIndex = -1;
    private Object shownState;
    private boolean laidOut, tabs;
    private final String closeLabel;

    ListDialog(ViewHost host, String title) { this(host, title, host.text("lumoravoice.dialog.done")); }

    ListDialog(ViewHost host, String title, String closeLabel) {
        super(host, title, FRAME + PAGE * ROW);
        this.closeLabel = closeLabel;
    }

    /** Entries for the current state, top to bottom; the dialog sets their bounds and list style. */
    protected abstract List<Control> entries();

    /** Shown instead of the list when there are no entries. */
    protected abstract String emptyText();

    /** A lasting problem (e.g. no microphone), shown above the buttons while there is no other message; empty = none. */
    protected String problem() { return ""; }

    /** Something to know while the dialog is open, above the message line (a problem hides it); empty = none. */
    protected String note() { return ""; }

    /** Whether there are several lists to choose from, with one of {@link #tabs()} each. */
    protected boolean tabbed() { return false; }

    /** The buttons that switch between the lists, left to right. */
    protected List<Control> tabs() { return List.of(); }

    /** Width of one of {@code count} tabs. */
    protected final int tabWidth(int count) { return (w - 36 - TAB_GAP * (count - 1)) / count; }

    /** Buttons of the bottom row, right of the close button (the first one is drawn rightmost). */
    protected abstract List<Control> buttons();

    /** Changes when the entries have to be rebuilt; {@code null} = only on resize and {@link #refresh()}. */
    protected Object state() { return null; }

    /** Opens on the page that shows entry {@code index} (e.g. the selected device). */
    protected final void startAt(int index) { startIndex = index; }

    /** Rows per page for the current GUI height. */
    int pageSize() {
        if (height <= 0) return PAGE;
        return Math.clamp((height - 24 - frame()) / ROW, MIN_PAGE, PAGE);
    }

    private int frame() { return tabs ? FRAME + TABS : FRAME; }

    private int listTop() { return y + (tabs ? 44 + TABS : 44); }

    @Override
    protected int dialogHeight() { return frame() + pageSize() * ROW; }

    @Override
    protected void place() { tabs = tabbed(); super.place(); }

    int page() { return page; }

    int pages() { return pages(entries().size()); }

    private int pages(int count) { return Math.max(1, (count + pageSize() - 1) / pageSize()); }

    /** Rebuilds the list (after an entry changed something). */
    protected final void refresh() {
        controls.clear();
        place(); // the tab row may have come or gone
        layout();
    }

    @Override
    protected final void layout() {
        laidOut = true;
        shownState = state();
        List<Control> items = entries();
        int size = pageSize(), pages = pages(items.size());
        if (startIndex >= 0) { page = startIndex / size; startIndex = -1; }
        page = Math.clamp(page, 0, pages - 1);
        if (tabs) {
            var row = tabs();
            int width = tabWidth(Math.max(1, row.size())), left = x + 18;
            for (Control tab : row) { controls.add(tab.bounds(left, y + 38, width, 20)); left += width + TAB_GAP; }
        }
        int top = listTop();
        for (int i = page * size; i < Math.min(items.size(), (page + 1) * size); i++) {
            controls.add(items.get(i).listItem().bounds(x + 18, top, w - 36, ROW - 4));
            top += ROW;
        }
        if (pages > 1) {
            controls.add(new Control("›", t("lumoravoice.dialog.next_page"), () -> "", () -> turn(1)).compact().bounds(x + w - 40, y + 12, 22, 18));
            controls.add(new Control("‹", t("lumoravoice.dialog.previous_page"), () -> "", () -> turn(-1)).compact().bounds(x + w - 66, y + 12, 22, 18));
        }
        int bottom = y + dialogHeight() - 34, inner = w - 36;
        controls.add(new Control(closeLabel, t("lumoravoice.dialog.done.description"), () -> "", host::back).compact().bounds(x + 18, bottom, 84, 24));
        List<Control> own = buttons();
        if (own.isEmpty()) return;
        int buttonWidth = Math.min(118, (inner - 84 - 8 * own.size()) / own.size());
        int right = x + w - 18;
        for (Control button : own) {
            right -= buttonWidth;
            controls.add(button.bounds(right, bottom, buttonWidth, 24));
            right -= 8;
        }
    }

    private void turn(int direction) {
        page = Math.floorMod(page + direction, pages());
        refresh();
    }

    @Override
    public void render(HudGraphics g, int width, int height, int mouseX, int mouseY) {
        if (laidOut && !Objects.equals(state(), shownState)) refresh();
        super.render(g, width, height, mouseX, mouseY);
    }

    @Override
    protected void submit() { }

    @Override
    protected void drawContent(HudGraphics g) {
        if (entries().isEmpty()) {
            int lineY = listTop() + 6;
            for (String line : Ui.wrap(g, emptyText(), w - 36, 4)) { Ui.label(g, line, x + 18, lineY, Ui.muted()); lineY += 11; }
        }
        int pages = pages();
        if (pages > 1) Ui.right(g, (page + 1) + " / " + pages, x + w - 72, y + 17, Ui.muted());
        String problem = error.isEmpty() && info.isEmpty() ? problem() : "";
        if (problem.isEmpty()) {
            Ui.label(g, Ui.fit(g, note(), w - 36), x + 18, y + dialogHeight() - 65, Ui.muted());
            drawMessage(g, y + dialogHeight() - 52);
            return;
        }
        int lineY = y + dialogHeight() - 64;
        for (String line : Ui.wrap(g, problem, w - 36, 2)) { Ui.label(g, line, x + 18, lineY, Theme.color("error")); lineY += 11; }
    }
}
