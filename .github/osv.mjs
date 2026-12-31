// Known security problems of the Java libraries in a list made by "gradle dependencies", from https://osv.dev.
// Ends with an error if there is one, and also if the list is empty or the service does not answer.
import { readFileSync } from "node:fs";

const found = new Set();
for (const line of readFileSync(process.argv[2], "utf8").split(/\r?\n/)) {
  // "+--- group:name:1.0 -> 1.1 (*)"; our own projects have no version
  const m = /^[|+\\ -]*--- ([\w.-]+:[\w.-]+)(?::([^\s:]+))?(?: -> ([^\s:]+))?/.exec(line);
  if (m && (m[3] ?? m[2])) found.add(m[1] + "@" + (m[3] ?? m[2]));
}
const libraries = [...found].sort();
if (!libraries.some((l) => l.startsWith("org.postgresql:postgresql@"))) throw new Error("not the libraries of the server: " + libraries);
const queries = libraries.map((l) => ({ version: l.split("@")[1], package: { name: l.split("@")[0], ecosystem: "Maven" } }));
const r = await fetch("https://api.osv.dev/v1/querybatch", { method: "POST", body: JSON.stringify({ queries }) });
if (!r.ok) throw new Error("osv.dev: " + r.status);
const { results } = await r.json();
if (results?.length !== libraries.length) throw new Error("osv.dev: an answer for something else");
let bad = 0;
libraries.forEach((l, i) => {
  const ids = (results[i].vulns ?? []).map((v) => v.id);
  bad += ids.length;
  console.log(l, ids.length ? "PROBLEM " + ids.map((id) => "https://osv.dev/" + id).join(" ") : "ok");
});
process.exit(bad ? 1 : 0);
