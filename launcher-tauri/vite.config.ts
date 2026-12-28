import { defineConfig } from "vite";
import { svelte } from "@sveltejs/vite-plugin-svelte";

// Tauri expects a fixed port and must not be shadowed by Vite's own clear-screen.
export default defineConfig({
  plugins: [svelte()],
  clearScreen: false,
  server: {
    port: 1420,
    strictPort: true,
    watch: { ignored: ["**/src-tauri/**"] },
    // the emoji list and pictures come from the client
    fs: { allow: [".", "../lumora-core/src/main/resources/assets/lumora"] },
  },
  build: {
    target: "es2022",
    sourcemap: false,
  },
});
