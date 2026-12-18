<script lang="ts">
  import { onMount } from "svelte";
  import { t, th, te } from "../lib/i18n";
  import { api, type AccountList, type DevicePrompt } from "../lib/api";

  let { onclose }: { onclose: (list?: AccountList) => void } = $props();

  let mode = $state<"browser" | "device">("browser");
  let prompt = $state<DevicePrompt | null>(null);
  let error = $state<string | null>(null);
  // Only the newest attempt may finish the dialog; an older one ends with "cancelled" when it is replaced.
  let attempt = 0;

  async function run(kind: "browser" | "device") {
    const mine = ++attempt;
    mode = kind;
    error = null;
    prompt = null;
    try {
      const list = await (kind === "browser" ? api.loginBrowser() : api.loginDevice());
      if (mine === attempt) onclose(list);
    } catch (e) {
      if (mine === attempt) error = te(e, "account.sign_in.failed");
    }
  }

  async function cancel() {
    attempt++;
    await api.loginCancel();
    onclose();
  }

  async function copyAndOpen() {
    if (!prompt) return;
    try {
      await navigator.clipboard.writeText(prompt.userCode);
    } catch {
      // The code stays visible and selectable.
    }
    await api.loginOpenVerification();
  }

  onMount(() => {
    const off = api.onDevicePrompt((p) => (prompt = p));
    run("browser");
    return () => {
      off.then((f) => f());
    };
  });
</script>

<div class="backdrop" role="presentation">
  <div class="dialog card" role="dialog" aria-modal="true">
    {#if mode === "browser"}
      <h2>{t("login.browser.title")}</h2>
      <p class="text">{@html th("login.browser.text")}</p>
    {:else}
      <h2>{t("login.code")}</h2>
      {#if prompt}
        <p class="text">{@html th("login.device.text", prompt.verificationUri)}</p>
        <div class="code">{prompt.userCode}</div>
        <p class="muted small">{t("login.device.waiting", Math.round(prompt.expiresIn / 60))}</p>
      {:else}
        <p class="muted">{t("common.loading")}</p>
      {/if}
    {/if}

    {#if error}<p class="error">{error}</p>{/if}

    <div class="buttons">
      {#if error}
        <button class="primary" onclick={() => run(mode)}>{t("common.retry")}</button>
      {:else if mode === "browser"}
        <button onclick={() => api.loginReopenBrowser()}>{t("login.browser.again")}</button>
        <button title={t("login.code.tip")} onclick={() => run("device")}>{t("login.code")}</button>
      {:else if prompt}
        <button class="primary" onclick={copyAndOpen}>{t("login.device.open")}</button>
      {/if}
      <div class="grow"></div>
      <button onclick={cancel}>{t("common.cancel")}</button>
    </div>
  </div>
</div>

<style>
  .backdrop {
    position: fixed;
    inset: 0;
    background: rgba(3, 6, 12, 0.72);
    display: flex;
    align-items: center;
    justify-content: center;
    z-index: 10;
  }

  .dialog {
    width: 520px;
    max-width: calc(100% - 40px);
    padding: 26px;
    box-shadow: 0 20px 60px rgba(0, 0, 0, 0.5);
  }

  h2 {
    font-size: 18px;
    margin-bottom: 12px;
  }

  .text {
    line-height: 1.55;
  }

  .code {
    font-family: var(--display);
    font-size: 30px;
    letter-spacing: 4px;
    text-align: center;
    padding: 14px;
    margin: 8px 0;
    border-radius: 10px;
    background: var(--surface-2);
    border: 1px solid var(--border);
    color: var(--accent-text);
    user-select: text;
  }

  .small {
    font-size: 12px;
  }

  .buttons {
    display: flex;
    gap: 8px;
    margin-top: 20px;
  }

  .grow {
    flex: 1;
  }
</style>
