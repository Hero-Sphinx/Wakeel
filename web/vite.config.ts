import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

declare const process: { env: Record<string, string | undefined> };

// The built app is served by the Kotlin app from its classpath, so it builds straight into it.
// On Vercel (which sets VERCEL=1) it builds into dist/ and Vercel serves it instead.
export default defineConfig({
  plugins: [react()],
  build: { outDir: process.env.VERCEL ? "dist" : "../app/src/main/resources/public", emptyOutDir: true },
  // The app refuses requests whose Origin isn't its own, so the dev proxy presents the app's origin.
  server: {
    port: 5173,
    proxy: {
      "/api": { target: "http://localhost:8090", headers: { origin: "http://localhost:8090" } },
      "/health": "http://localhost:8090",
    },
  },
});
