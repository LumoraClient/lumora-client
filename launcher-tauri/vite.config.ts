import { defineConfig } from "vite";
import { svelte } from "@sveltejs/vite-plugin-svelte";

// Tauri expects a fixed port and must not be shadowed by Vite's own clear-screen.
export default defineConfig({
  plugins: [svelte()],
  clearScreen: false,
  server: {
    port: 1420,
    strictPort: true,
    fs: {
      // The language files and news pictures are shared with the Java launcher (launcher-core resources).
      allow: [".", "../launcher-core/src/main/resources/lumora/lang", "../launcher-core/src/main/resources/lumora/news", "../launcher-app/src/main/resources/lumora"],
    },
    watch: { ignored: ["**/src-tauri/**"] },
  },
  build: {
    target: "es2022",
    sourcemap: false,
  },
});
