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
import { cleanOutput, formatToolOutput, sortFindings, severitySummary, parsePorts, severityCounts } from "./_out/output.js";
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

// --- NEW: two-line boot noise + ASCII banner strip (real server shape) ---
const banner =
  "$ /usr/local/bin/python /app/insomnia.py alive -t h\n" +
  "[exit=0]\n" +
  "[WARNING] pycompat module not available: No module named 'libs'\n" +
  "[!] Warning: i18n module not available, --language flag ignored\n\n" +
  "████████\n" +
  "          INSOMNIA Cybersecurity Suite\n" +
  "                Platform: Linux\n" +
  "╔═══╗\n" +
  "  Cybersecurity Suite v3.7.0  \n" +
  "╚═══╝\n\n" +
  "  Alive: 1/1  |  Dead: 0  |  Rate: 100%\n";
const cb = cleanOutput(banner);
check("clean: drops i18n warning (2nd boot line)", !cb.includes("i18n module not available"));
check("clean: drops pycompat (1st boot line)", !cb.includes("pycompat"));
check("clean: drops solid-block banner", !cb.includes("████"));
check("clean: drops 'Cybersecurity Suite vX' card", !cb.includes("Cybersecurity Suite v3.7.0"));
check("clean: drops 'Platform: Linux' tagline", !cb.includes("Platform: Linux"));
check("clean: KEEPS alive status line", cb.includes("Alive: 1/1"));

// --- NEW: summary variants ---
const sBar = formatToolOutput(banner).summary;
check("summary: bar-status surfaced", sBar.startsWith("Alive: 1/1"));
check("summary: [+] Total line",
  formatToolOutput("x\n[+] Total: 134 unique URLs\ny").summary === "Total: 134 unique URLs");
check("summary: Section (N)",
  formatToolOutput("x\nSubdomains (6):\n a\n b").summary === "Subdomains (6)");

// --- NEW: findings parse + severity ordering ---
const fj = formatToolOutput(
  '{"findings":[' +
    '{"title":"Info leak","severity":"low","url":"http://h/a"},' +
    '{"title":"RCE","severity":"critical","url":"http://h/b","cve":"CVE-2024-1"},' +
    '{"title":"XSS","severity":"medium","url":"http://h/c"}]}',
);
check("findings: parsed 3", fj.findings.length === 3);
const sorted = sortFindings(fj.findings);
check("findings: sorted critical-first", sorted[0].severity === "critical" && sorted[2].severity === "low");
check("findings: severitySummary ordered",
  severitySummary(fj.findings) === "1 critical, 1 medium, 1 low");
check("findings: summary mentions count", fj.summary.startsWith("3 finding(s)"));

// --- NEW: rich finding fields parsed (confidence/evidence/cve/cwe/module) ---
const rich = formatToolOutput(
  '{"findings":[{"type":"SQLi","url":"http://h/x","severity":"critical",' +
    '"confidence":0.95,"evidence":"SQL syntax; MySQL","cve":"CVE-2024-9","cwe":"89",' +
    '"module":"sqli","description":"error-based","remediation":"parameterize"}]}',
);
check("rich: confidence parsed", rich.findings[0].confidence === 0.95);
check("rich: evidence parsed", rich.findings[0].evidence === "SQL syntax; MySQL");
check("rich: cwe parsed", rich.findings[0].cwe === "89");
check("rich: module parsed", rich.findings[0].module === "sqli");

// --- NEW: severityCounts ordered most-severe-first, zero-levels dropped ---
const sc = severityCounts(fj.findings);
check("severityCounts: critical first", sc[0].sev === "critical" && sc[0].n === 1);
check("severityCounts: drops empty levels", sc.every((x) => x.n > 0));

// --- NEW: parsePorts (nmap-style, PORT/STATE/SERVICE table, and [+] lines) ---
const portText =
  "$ /usr/local/bin/python /app/insomnia.py portscan -t h\n[exit=0]\n" +
  "22/tcp   open   ssh      OpenSSH 8.2\n" +
  "80/tcp   open   http     nginx 1.18\n" +
  "443/tcp  open   https\n" +
  "3306/tcp filtered mysql\n";
const ports = parsePorts(portText);
check("ports: parsed 4 rows", ports.length === 4);
check("ports: 22 open ssh version", ports[0].port === 22 && ports[0].state === "open" && ports[0].service === "ssh" && ports[0].version === "OpenSSH 8.2");
check("ports: sorted ascending", ports[0].port < ports[3].port);
check("ports: filtered state kept", ports.find((p) => p.port === 3306).state === "filtered");
const simpleTable = parsePorts("PORT   STATE  SERVICE\n443    open   https\n8080   open   http-proxy\n");
check("ports: simple PORT/STATE/SERVICE table", simpleTable.length === 2 && simpleTable[0].port === 443);
check("ports: findings output yields no ports", formatToolOutput(fj === undefined ? "" : '{"findings":[{"severity":"high","title":"x"}]}').ports.length === 0);

console.log(`\n==== caido shared self-test ${process.exitCode ? "FAILED" : "PASSED"} (${pass} checks) ====`);
