<script lang="ts">
  // "Konto › Verlauf" (HistoryTab.java): the local connection history - sign-ins, renewals, sign-outs and game starts
  // per account, and the servers the game connected to (join, copy, remove). Recording can be switched off; nothing
  // leaves this PC.
  import { t, te, language } from "../../lib/i18n";
  import { account, dateTime, type HistoryView } from "../../lib/account";
  import { ago } from "../../lib/instanceUi";
  import DataTable, { type Row } from "../../components/DataTable.svelte";
  import MessageDialog from "../../components/MessageDialog.svelte";
  import ToggleSwitch from "../../components/ToggleSwitch.svelte";

  /** Rows shown per table (the file keeps more). */
  const SHOWN = 60;

  let { stamp, onjoin }: { stamp: number; onjoin: (address: string) => void } = $props();

  let view = $state<HistoryView | null>(null);
  let error = $state<string | null>(null);
  let ask = $state<{ text: string; yes: () => void } | null>(null);

  async function run(p: Promise<HistoryView>) {
    try {
      view = await p;
      error = null;
    } catch (e) {
      error = te(e);
    }
  }

  $effect(() => {
    void stamp;
    run(account.history());
  });

  const events = $derived<Row[]>(
    (view?.events ?? []).slice(0, SHOWN).map((e, i) => {
      const detail = e.kind === "GAME_START" ? `Minecraft ${e.detail}` : e.detail;
      return {
        key: `${e.time}-${i}`,
        cells: [
          { main: t(`history.kind.${e.kind.toLowerCase()}`) },
          { main: e.username },
          { main: detail.trim() ? detail : "–", muted: true },
          { small: ago(e.time), main: dateTime(e.time, language) },
        ],
      };
    }),
  );

  const servers = $derived<Row[]>(
    (view?.servers ?? []).slice(0, SHOWN).map((s) => ({
      key: s.address,
      cells: [
        { main: s.address },
        { main: s.username || "–" },
        { main: s.version || "–", muted: true },
        { main: ago(s.last) },
        { main: ago(s.first), muted: true },
        { main: String(s.visits) },
      ],
      menu: [
        { icon: "play" as const, text: t("library.server.join"), action: () => onjoin(s.address) },
        { icon: "copy" as const, text: t("history.copy_address"), action: () => navigator.clipboard.writeText(s.address).catch(() => {}) },
        { icon: "trash" as const, text: t("history.remove"), action: () => run(account.historyRemoveServer(s.address)), danger: true },
      ],
    })),
  );

  const emptyText = (key: string) => (view && !view.enabled ? t("history.off") : t(key));
</script>

<div class="card calm">
  <div class="line">
    <div>
      <div class="title">{t("history.keep")}</div>
      <div class="hint">{t("history.keep.desc")}</div>
    </div>
    <ToggleSwitch checked={view?.enabled ?? true} title={t("history.keep")} onchange={(on) => run(account.historyEnabled(on))} />
  </div>
  {#if error}<p class="error">{error}</p>{/if}

  <div class="line head">
    <div>
      <div class="heading">{t("history.signins")}</div>
      <div class="sub muted">{t("history.signins.desc")}</div>
    </div>
    <button onclick={() => (ask = { text: t("history.signins.clear"), yes: () => run(account.historyClear("events")) })}>{t("history.clear")}</button>
  </div>
  <DataTable
    columns={[
      { label: t("history.col.event"), weight: 1.1 },
      { label: t("nav.account"), weight: 1.1 },
      { label: t("history.col.details"), weight: 1 },
      { label: t("history.col.time"), weight: 1.2 },
    ]}
    rows={events}
    empty={emptyText("history.signins.empty")} />
  <div class="more muted">{(view?.events.length ?? 0) > SHOWN ? t("history.more_entries", view!.events.length - SHOWN) : " "}</div>

  <div class="line head second">
    <div>
      <div class="heading">{t("history.col.server")}</div>
      <div class="sub muted">{t("history.servers.desc")}</div>
    </div>
    <button onclick={() => (ask = { text: t("history.servers.clear"), yes: () => run(account.historyClear("servers")) })}>{t("history.clear")}</button>
  </div>
  <DataTable
    columns={[
      { label: t("history.col.server"), weight: 1.6 },
      { label: t("nav.account"), weight: 1 },
      { label: t("common.version"), weight: 0.8 },
      { label: t("history.col.last"), weight: 0.9 },
      { label: t("history.col.first"), weight: 0.9 },
      { label: t("history.col.visits"), weight: 0.6 },
    ]}
    rows={servers}
    empty={emptyText("history.servers.empty")} />
  <div class="more muted">{(view?.servers.length ?? 0) > SHOWN ? t("history.more_servers", view!.servers.length - SHOWN) : " "}</div>
</div>

{#if ask}
  {@const q = ask}
  <MessageDialog
    title={t("account.tab.history")}
    text={q.text}
    kind="warning"
    options={[t("common.yes"), t("common.no")]}
    onchoose={(i) => {
      ask = null;
      if (i === 0) q.yes();
    }} />
{/if}

<style>
  .card.calm {
    margin-top: 16px;
    padding: 26px 28px;
  }

  .line {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
  }

  .line.head {
    margin: 28px 0 14px;
  }

  .line.head.second {
    margin-top: 20px;
  }

  .title {
    font-size: 15px;
    font-weight: 700;
  }

  .hint {
    margin-top: 3px;
    font-size: 12.5px;
    color: var(--muted);
  }

  .sub {
    margin-top: 6px;
    font-size: 13.5px;
  }

  .more {
    padding: 6px 2px 0;
    font-size: 12.5px;
    white-space: pre;
  }
</style>
