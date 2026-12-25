// State of the instance choice and of game starts, kept outside the pages so the start page banner, the play bar and
// the dashboard show the same thing (as the Swing launcher's heroPlay / playButton / dashboard).
import { api, isUiError, type InstanceInfo, type PlayEvent, type QuickPlay, type RunningGame, type Selection } from "./api";
import { t } from "./i18n";

class PlayState {
  /** The start in progress or the last result (null = nothing to show). */
  last = $state<PlayEvent | null>(null);
  running = $state<RunningGame[]>([]);
  selection = $state<Selection | null>(null);
  /** All instances on the list (picker, instance page). */
  instances = $state<InstanceInfo[]>([]);
  selectError = $state<string | null>(null);

  get busy(): boolean {
    const s = this.last?.state;
    return s === "preparing" || s === "signing_in" || s === "launching";
  }

  /** Key of the selected instance (`custom:<id>` or a built-in id such as `26.1` / `26.1-vanilla`). */
  get instanceId(): string {
    return this.selection?.selected.key ?? "";
  }

  get selected(): InstanceInfo | null {
    return this.selection?.selected ?? null;
  }

  get runningHere(): RunningGame | undefined {
    return this.running.find((g) => g.instanceId === this.instanceId);
  }

  /** The event of the selected instance (progress or last result). */
  get event(): PlayEvent | null {
    return this.last && this.last.instanceId === this.instanceId ? this.last : null;
  }

  /** Text and state of the play buttons (LauncherWindow.setPlay / resetPlayButton). */
  get button(): { text: string; enabled: boolean; progress: number } {
    const e = this.event;
    const multi = this.selection?.multipleInstances ?? false;
    if (this.busy && e) {
      const text =
        e.state === "signing_in"
          ? t("play.signing_in")
          : e.state === "launching"
            ? t("play.launching")
            : e.stage
              ? t("play.installing")
              : t("play.preparing");
      return { text, enabled: false, progress: e.fraction };
    }
    const running = this.running.length > 0;
    return { text: running && !multi ? t("play.running") : t("play.play"), enabled: !running || multi, progress: -1 };
  }

  /** Text of the last error, as in the Java launcher ("Start fehlgeschlagen" with details). */
  get errorText(): string | null {
    const e = this.last?.error;
    return e ? t(e[0], ...e[1]) : null;
  }

  /** Overline of the banner: "MINECRAFT 1.21.11  ·  LUMORA CLIENT" for the Lumora versions, "NAME  ·  FABRIC  ·  MINECRAFT 1.21.4" for own instances. */
  get overline(): string {
    const i = this.selected;
    if (!i) return " ";
    if (i.builtIn) return `MINECRAFT ${i.minecraftVersion}  ·  ${i.kind === "lumora" ? "LUMORA CLIENT" : "VANILLA"}`;
    return `${i.name.toUpperCase()}  ·  ${i.kindLabel.toUpperCase()}  ·  MINECRAFT ${i.minecraftVersion}`;
  }

  async init() {
    this.running = await api.playRunning();
    await api.onPlay((e) => {
      this.last = e;
      if (e.state === "running" || e.state === "exited") {
        api.playRunning().then((r) => (this.running = r));
      }
      if (e.state === "exited") this.refresh();
    });
    await this.refresh();
  }

  /** Reloads the selection and the instance list (after a change or a finished game: play times). */
  async refresh() {
    const [selection, instances] = await Promise.all([api.playSelection(), api.instances()]);
    this.selection = selection;
    this.instances = instances;
  }

  async choose(key: string) {
    this.selectError = null;
    const i = this.instances.find((x) => x.key === key);
    if (i && this.selection) this.selection = { ...this.selection, selected: i };
    try {
      await api.playSelect(key);
      await this.refresh();
    } catch (e) {
      this.selectError = isUiError(e) ? t(e.key, ...e.args) : t("common.failed");
    }
  }

  /** Starts the selected instance (or `key`). */
  async start(repair = false, quickPlay: QuickPlay | null = null, key: string | null = null) {
    const instanceId = key ?? this.instanceId;
    const before = this.last;
    try {
      await api.playStart(instanceId, repair, quickPlay);
    } catch (e) {
      // the failure normally arrives as a "failed" event; errors before the start (e.g. a start already running) not
      const told = this.last !== before && (this.last?.state === "failed" || this.last?.state === "cancelled");
      if (!told && isUiError(e)) {
        this.last = {
          instanceId,
          state: "failed",
          stage: "",
          fraction: -1,
          detail: "",
          pid: null,
          exitCode: null,
          crashReport: null,
          outputLog: null,
          error: [e.key, e.args],
          fallback: null,
        };
      }
    }
  }

  cancel() {
    api.playCancel();
  }

  stop() {
    const g = this.runningHere ?? this.running[0];
    if (g) api.playStop(g.pid);
  }
}

export const play = new PlayState();
