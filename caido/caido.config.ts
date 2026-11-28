import { defineConfig } from "@caido-community/dev";

/**
 * Caido plugin build config. `pnpm build` (or `npm run build`) compiles the
 * frontend + backend and packages them into dist/plugin_package.zip, which you
 * install from Caido → Plugins → Install Package.
 *
 * The frontend declares `backend: { id }` so it can call the backend's
 * registered functions via `sdk.backend.*` (all MCP HTTP happens in the backend).
 */
export default defineConfig({
  id: "insomnia-mcp",
  name: "Insomnia (MCP)",
  description:
    "Send captured requests to the Insomnia / Dominator MCP offensive toolkit " +
    "(port scan, alive, enum, quick/full scan, 1day, sqli, webexploit, and more) and run " +
    "any live MCP tool from a dedicated page.",
  version: "1.0.0",
  author: {
    name: "CQR Cybersecurity LLC",
    email: "red@cqr.company",
    url: "https://insom.ai",
  },
  plugins: [
    {
      kind: "backend",
      id: "insomnia-mcp-backend",
      root: "src/backend",
    },
    {
      kind: "frontend",
      id: "insomnia-mcp-frontend",
      root: "src/frontend",
      backend: { id: "insomnia-mcp-backend" },
    },
  ],
});
