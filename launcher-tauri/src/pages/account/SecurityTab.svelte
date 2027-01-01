<script lang="ts">
  // "Konto › Sicherheit" (SecurityTab.java): two-factor authentication and the sessions on this PC. Lumora signs in
  // with Microsoft only, so 2FA is set up in the Microsoft account (the buttons open Microsoft's public pages); the
  // sessions table lists every account signed in here and can switch to or sign out each one.
  import { t, te } from "../../lib/i18n";
  import { invoke } from "@tauri-apps/api/core";
  import { api } from "../../lib/api";
  import { account, type SessionRow } from "../../lib/account";
  import { ago } from "../../lib/instanceUi";
  import DataTable, { type Row } from "../../components/DataTable.svelte";

  let { stamp, onuse, onremove }: { stamp: number; onuse: (uuid: string) => void; onremove: (uuid: string, name: string) => void } = $props();

  let sessions = $state<SessionRow[]>([]);
  let error = $state<string | null>(null);
  let encrypted = $state(true);

  api.appInfo().then((i) => (encrypted = i.encrypted)).catch(() => {});

  $effect(() => {
    void stamp;
    account.sessions().then((s) => (sessions = s)).catch((e) => (error = te(e)));
  });

  function open(which: "ms_two_step" | "ms_activity") {
    invoke("open_known_page", { which }).catch((e) => (error = te(e)));
  }

  const rows = $derived<Row[]>(
    sessions.map((s) => ({
      key: s.uuid,
      cells: [
        { small: s.active ? t("security.active_account") : null, main: s.username },
        { main: t("security.type.launcher") },
        { main: ago(s.last) },
        { main: ago(s.first) },
      ],
      menu: [
        ...(s.active ? [] : [{ icon: "user" as const, text: t("account.use"), action: () => onuse(s.uuid) }]),
        { icon: "trash" as const, text: t("account.sign_out"), action: () => onremove(s.uuid, s.username), danger: true },
      ],
    })),
  );
</script>

<div class="card calm">
  <div class="heading">{t("security.2fa")}</div>
  <p class="text muted">{t("security.2fa.text")}</p>
  <div class="line">
    <div>
      <div class="title">{t("security.authenticator")}</div>
      <div class="hint">{t("security.authenticator.desc")}</div>
    </div>
    <button class="primary" onclick={() => open("ms_two_step")}>{t("security.2fa.setup")}</button>
  </div>

  <div class="line sessions">
    <div>
      <div class="heading">{t("security.sessions")}</div>
      <div class="sub muted">{t("security.sessions.desc")}</div>
    </div>
    <button onclick={() => open("ms_activity")}>{t("security.activity")}</button>
  </div>
  {#if error}<p class="error">{error}</p>{/if}
  <DataTable
    columns={[
      { label: t("social.field.name"), weight: 1.5 },
      { label: t("security.col.type"), weight: 1.1 },
      { label: t("security.col.last_active"), weight: 1 },
      { label: t("security.col.first_used"), weight: 1 },
    ]}
    {rows}
    empty={t("security.sessions.empty")} />
  <p class="storage muted">{encrypted ? t("security.storage") : t("security.storage.open")}</p>
</div>

<style>
  .card.calm {
    margin-top: 16px;
    padding: 26px 28px;
  }

  .text {
    margin: 6px 0 18px;
    font-size: 13.5px;
    max-width: 760px;
  }

  .line {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
  }

  .line.sessions {
    margin: 30px 0 16px;
  }

  .title {
    font-size: 15px;
    font-weight: 700;
  }

  .hint {
    margin-top: 3px;
    font-size: 12.5px;
  }

  .sub {
    margin-top: 6px;
    font-size: 13.5px;
  }

  .storage {
    margin-top: 12px;
    font-size: 12.5px;
  }
</style>
