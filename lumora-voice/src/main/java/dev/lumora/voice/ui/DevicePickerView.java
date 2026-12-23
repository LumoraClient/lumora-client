package dev.lumora.voice.ui;

import dev.lumora.voice.audio.AudioDevices;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** "Choose microphone" / "Choose speakers": all devices as a list, a click picks one and closes. */
final class DevicePickerView extends ListDialog {
    private final List<AudioDevices.Device> devices;
    private final String current, problem;
    private final Consumer<String> pick;

    DevicePickerView(ViewHost host, String title, List<AudioDevices.Device> devices, String current, String problem, Consumer<String> pick) {
        super(host, title, host.text("lumoravoice.dialog.cancel"));
        this.devices = devices; this.current = current; this.problem = problem; this.pick = pick;
        for (int i = 0; i < devices.size(); i++) if (devices.get(i).id().equals(current)) startAt(i);
    }

    @Override
    protected List<Control> entries() {
        List<Control> out = new ArrayList<>();
        for (var device : devices) {
            boolean selected = device.id().equals(current);
            boolean standard = device.id().isEmpty();
            out.add(new Control(standard ? t("lumoravoice.device.default") : device.name(), standard ? t("lumoravoice.device.default.description") : device.name(),
                    () -> selected ? t("lumoravoice.device.selected") : "", () -> { pick.accept(device.id()); host.back(); }).toggle(() -> selected));
        }
        return out;
    }

    @Override
    protected String emptyText() { return t("lumoravoice.device.none"); }

    @Override
    protected String problem() { return problem; }

    @Override
    protected List<Control> buttons() { return List.of(); }
}
