// The pinned glue as a host that is not Android would drive it (one that passes arguments to a call, not named data; iOS runs the
// modules in WasmKit today, and a later iOS engine could use this glue):
// in a bare V8 context with no `android` object and no web API at all, with base64 strings as every byte input. Prints one JSON
// object: the interface it found and each answer.
//   node glue-bare-context.js <glue.js> <snp.wasm> <snp request> <dcap.wasm> <dcap request>
"use strict";
const vm = require("vm");
const fs = require("fs");
const [glue, snpWasm, snpRequest, dcapWasm, dcapRequest] = process.argv.slice(2);
const b64 = (path) => fs.readFileSync(path).toString("base64");
const context = vm.createContext(Object.create(null));
const ready = vm.runInContext(fs.readFileSync(glue, "utf8"), context);
context.input = Object.freeze({ snpWasm: b64(snpWasm), snpRequest: b64(snpRequest), dcapWasm: b64(dcapWasm), dcapRequest: b64(dcapRequest),
  entropy: Buffer.alloc(64, 7).toString("base64") });
vm.runInContext(`(async () => {
  const v = globalThis.__verifier;
  return JSON.stringify({
    globals: Object.getOwnPropertyNames(globalThis).filter((n) => n !== "input"),
    keys: Object.keys(v), frozen: Object.isFrozen(v) && Object.isFrozen(v.faults), faults: v.faults, probe: v.probe(),
    callBeforeLoad: await v.call("snp", input.snpRequest, null, 4194304, 512),
    loadSnp: await v.load("snp", input.snpWasm),
    loadSnpTwice: await v.load("snp", input.snpWasm),
    loadDcap: await v.load("dcap", input.dcapWasm),
    snp: await v.call("snp", input.snpRequest, null, 4194304, 512),
    dcap: await v.call("dcap", input.dcapRequest, input.entropy, 4194304, 512),
    badBase64: await v.call("snp", "not base64!", null, 4194304, 512),
    snpWithEntropy: await v.call("snp", input.snpRequest, input.entropy, 4194304, 512),
    dcapWithoutEntropy: await v.call("dcap", input.dcapRequest, null, 4194304, 512),
    badLimit: await v.call("snp", input.snpRequest, null, -1, 512),
  });
})()`, context).then((out) => process.stdout.write(JSON.stringify({ ready, ...JSON.parse(out) }) + "\n"));
