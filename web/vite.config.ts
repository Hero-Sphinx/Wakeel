import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// The built app is served by the Kotlin app from its classpath, so it builds straight into it.
export default defineConfig({
  plugins: [react()],
  build: { outDir: "../app/src/main/resources/public", emptyOutDir: true },
  // The app refuses requests whose Origin isn't its own, so the dev proxy presents the app's origin.
  server: {
    port: 5173,
    proxy: {
      "/api": { target: "http://localhost:8090", headers: { origin: "http://localhost:8090" } },
      "/health": "http://localhost:8090",
    },
  },
});
