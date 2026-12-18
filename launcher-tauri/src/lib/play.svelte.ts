// State of game starts, kept outside the pages so it survives switching pages.
import { api, type PlayEvent, type RunningGame } from "./api";
import { t } from "./i18n";

class PlayState {
  /** The start in progress or the last result (null = nothing to show). */
  last = $state<PlayEvent | null>(null);
  running = $state<RunningGame[]>([]);

  get busy(): boolean {
    const s = this.last?.state;
    return s === "preparing" || s === "signing_in" || s === "launching";
  }

  /** Text of the last error, as in the Java launcher ("Start fehlgeschlagen" with details). */
  get errorText(): string | null {
    const e = this.last?.error;
    return e ? t(e[0], ...e[1]) : null;
  }

  async init() {
    this.running = await api.playRunning();
    await api.onPlay((e) => {
      this.last = e;
      if (e.state === "running" || e.state === "exited") {
        api.playRunning().then((r) => (this.running = r));
      }
    });
  }
}

export const play = new PlayState();
