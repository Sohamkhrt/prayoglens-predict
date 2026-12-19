import react from "@vitejs/plugin-react";
import type { Plugin } from "vite";
import { defineConfig } from "vitest/config";

/** Production builds carry a strict CSP: no third-party origins, no network beyond this site. */
const CSP =
  "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; " +
  "connect-src 'self'; media-src 'self' blob:; object-src 'none'; base-uri 'self'; form-action 'none'";

function contentSecurityPolicy(): Plugin {
  return {
    name: "prayog-csp",
    apply: "build",
    transformIndexHtml: (html) =>
      html.replace("<meta charset=\"UTF-8\" />", `<meta charset="UTF-8" />\n    <meta http-equiv="Content-Security-Policy" content="${CSP}" />`),
  };
}

// Static, offline build: relative asset paths so the same dist/ works on GitHub Pages, Cloudflare
// Pages, Vercel or straight from disk. Fixtures and docs are imported from the repo at build time.
export default defineConfig({
  base: "./",
  plugins: [react(), contentSecurityPolicy()],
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
