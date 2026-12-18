import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

// Static, offline build: relative asset paths so the same dist/ works on GitHub Pages, Cloudflare
// Pages, Vercel or straight from disk. Fixtures and docs are imported from the repo at build time.
export default defineConfig({
  base: "./",
  plugins: [react()],
  server: { fs: { allow: [".."] } },
  build: {
    target: "es2022",
    sourcemap: false,
    assetsInlineLimit: 0,
  },
  test: {
    include: ["tests/**/*.test.ts"],
    environment: "node",
  },
});
