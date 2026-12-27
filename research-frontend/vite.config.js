import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";

export default defineConfig({
  plugins: [vue()],
  server: {
    host: "127.0.0.1",
    port: 24681,
    strictPort: true,
    proxy: { "/api": { target: "http://127.0.0.1:8091", changeOrigin: true } },
  },
  preview: { host: "127.0.0.1", port: 24681, strictPort: true },
  build: { chunkSizeWarningLimit: 1000 },
});
