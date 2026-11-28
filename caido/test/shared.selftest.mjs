/**
 * Offline parity self-test for the Caido plugin's pure shared modules
 * (output + catalog) — mirrors integrations/burp/test/McpClientSelfTest.java so
 * the two plugins clean output and gate tools identically.
 *
 * Run:  node test/shared.selftest.mjs
 * (It imports the .ts sources via a tiny on-the-fly transpile with tsc output,
 *  or, when run through the npm script, the compiled JS. To keep it dependency
 *  free we re-implement nothing: we import the TS through tsx-less node by first
 *  having the build step emit JS. If run directly, point it at the src .ts via
 *  a loader. Simplest: this file is executed after `tsc` emits to test/_out.)
 */
import assert from "node:assert";
import { cleanOutput } from "./_out/output.js";
import { CATEGORIES, categoriesFor, allCuratedTools, shapeFor } from "./_out/catalog.js";

let pass = 0;
function check(name, cond) {
  if (cond) { pass++; console.log("[ok]   " + name); }
  else { console.log("[FAIL] " + name); process.exitCode = 1; }
}

// --- output cleaning parity with OutputFormatter.clean() ---
const noisy =
  "$ /usr/local/bin/python /app/insomnia.py portscan -t shop.test\n" +
  "[exit=0]\n" +
  "[WARNING] pycompat module not available: No module named 'libs'\n\n" +
  "PORT   STATE  SERVICE\n443    open   https\n" +
  "__SCAN_ID__:abc123\n";
const cleaned = cleanOutput(noisy);
check("clean: drops the $ cmd echo", !cleaned.includes("insomnia.py portscan"));
check("clean: drops [exit=] line", !cleaned.includes("[exit="));
check("clean: drops pycompat boot warning", !cleaned.includes("pycompat module not available"));
check("clean: drops __SCAN_ID__ marker", !cleaned.includes("__SCAN_ID__"));
check("clean: KEEPS real scanner output", cleaned.includes("443") && cleaned.includes("https"));

// --- catalog gating parity with serverHasTool()/categoriesFor() ---
check("catalog has categories", CATEGORIES.length > 0);
check("empty available -> full catalog", categoriesFor(null).length === CATEGORIES.length);
check("empty set -> full catalog", categoriesFor(new Set()).length === CATEGORIES.length);

// Simulate a cloud server WITHOUT insomnia_dns / insomnia_subdomain.
const cloud = new Set(allCuratedTools().filter((t) => t !== "insomnia_dns" && t !== "insomnia_subdomain"));
const gated = categoriesFor(cloud);
const gatedTools = gated.flatMap((c) => c.entries.map((e) => e.tool));
check("gate: hides insomnia_dns when server lacks it", !gatedTools.includes("insomnia_dns"));
check("gate: hides insomnia_subdomain when server lacks it", !gatedTools.includes("insomnia_subdomain"));
check("gate: keeps insomnia_portscan (present)", gatedTools.includes("insomnia_portscan"));
check("gate: no empty categories", gated.every((c) => c.entries.length > 0));

// Simulate a server exposing ONLY web tools -> recon/replay categories drop out.
const webOnly = new Set(["insomnia_sqli", "insomnia_webexploit", "insomnia_jwt"]);
const webCats = categoriesFor(webOnly);
check("gate: category with no available tools is removed",
  webCats.every((c) => c.entries.every((e) => webOnly.has(e.tool))));

// --- target shapes parity ---
check("portscan shape HOST", shapeFor("insomnia_portscan") === "HOST");
check("sqli shape URL", shapeFor("insomnia_sqli") === "URL");
check("scan shape ORIGIN", shapeFor("insomnia_scan") === "ORIGIN");

console.log(`\n==== caido shared self-test ${process.exitCode ? "FAILED" : "PASSED"} (${pass} checks) ====`);
