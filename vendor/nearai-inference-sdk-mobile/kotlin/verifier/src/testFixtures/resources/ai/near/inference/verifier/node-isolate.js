// One "isolate" for NodeEngine: a node process that holds named data and evaluates source, as Jetpack JavaScriptEngine's
// JavaScriptIsolate does, so the pinned glue and modules run here unchanged. Line protocol on stdin and stdout, one JSON object
// per line:
//   in:  {"provide":"<name>","base64":"<bytes>"}       a name is used once, as provideNamedData's
//   in:  {"eval":<id>,"source":"<js>"}                 indirect eval in the global scope; a returned promise is awaited
//   out: {"id":<id>,"result":"<string>"} | {"id":<id>,"error":"<message>"}
// Killing the process is isolate.close(): it stops a runaway guest wherever it is.
"use strict";
const named = new Map();
globalThis.android = Object.freeze({
  consumeNamedDataAsArrayBuffer(name) {
    if (!named.has(name)) return Promise.reject(new Error("no named data " + name));
    const bytes = named.get(name);
    named.delete(name);
    return Promise.resolve(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength));
  },
});
const send = (o) => process.stdout.write(JSON.stringify(o) + "\n");
let pending = "";
process.stdin.setEncoding("utf8");
process.stdin.on("data", (chunk) => {
  pending += chunk;
  let at;
  while ((at = pending.indexOf("\n")) >= 0) {
    const line = pending.slice(0, at);
    pending = pending.slice(at + 1);
    const m = JSON.parse(line);
    if (m.provide !== undefined) {
      if (named.has(m.provide)) { send({ id: -1, error: "named data used twice: " + m.provide }); continue; }
      named.set(m.provide, Buffer.from(m.base64, "base64"));
      continue;
    }
    Promise.resolve().then(() => (0, eval)(m.source)).then(
      (r) => send(typeof r === "string" ? { id: m.eval, result: r } : { id: m.eval, error: "evaluation returned " + typeof r }),
      (e) => send({ id: m.eval, error: String(e && e.stack || e) }));
  }
});
process.stdin.on("end", () => process.exit(0));
