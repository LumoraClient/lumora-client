<script lang="ts">
  // "Live-Log": what every start, every running game and the launcher itself do right now.
  import { t } from "../lib/i18n";
  import LiveLog from "../components/LiveLog.svelte";
</script>

<div class="page">
  <div>
    <div class="page-title">{t("livelog.title")}</div>
    <div class="page-subtitle">{t("logs.subtitle")}</div>
  </div>
  <LiveLog />
</div>

<style>
  .page {
    display: flex;
    flex-direction: column;
    gap: 14px;
    height: 100%;
  }
</style>
