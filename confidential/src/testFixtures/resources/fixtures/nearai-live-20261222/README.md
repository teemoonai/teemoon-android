# near.ai's attestation answers of 2026-12-22

Public attestation data, asked without a key on 2026-12-22 between 06:08 and 06:12 UTC (the audit round of that day), for
`LiveFleet20261222Test` and the app's `UnattributedServicesRollupTest`. Read through `Live20261222.kt`.

- `answers.json.gz`: the gateway's `/v1/attestation/report?model=…&signing_algo=ed25519` answer for sixteen models, and five answers
  of the direct hosts (`signing_algo=ed25519`): DeepSeek-V4.1-Flash-1214 twice (two guests), 1214-abliterated, GLM 5.3 Flash,
  DeepSeek-V4.1-Flash-1017. Each carries the host, the query with its nonce, the time, and the sha256 of the answer as served.
- `recipes.json.gz`: for each of the 85 recipe revisions those answers' action logs name, what a fetch from
  `nearai/cvm-compose-files` at the pinned commit found that day: the file's sha256 and its service names.
- `recipe-e1a3d558.yaml.gz`, `recipe-e6cdbfaa.yaml.gz`: the two running revisions of
  `prod/deepseek-v4.1-flash-1017-vllm-pd4.yaml`, whole (their sha256 starts with the name).

Trimmed, so an answer here is not byte for byte the one served:

- removed, because nothing in the app reads them: `ohttp_key_config`, `ohttp_attestation`, `info.app_cert`,
  `compose_manager_attestation.event_log`, and `all_attestations` (on a direct answer it repeated the answer);
- removed too: the top-level `event_log`. The app reads it since 1.3.1, so these answers carry one copy of the boot log, `info.tcb_info`'s; the two copies
  are held by `BootLogListsTest`;
- `nvidia_payload` is cut to its `arch`: NVIDIA's service is not replayed;
- a value of 1.5 kB or more that occurs in several answers (a measured compose, a boot log, an action log) is stored once under
  `shared` and put back by the loader.

Everything a check hashes or verifies is as served: the quotes, the AMD reports, the measured composes, the boot logs, the action logs.

Not recorded, so no test here settles it: Intel's collateral for these quotes on that day, NVIDIA's answer, the direct hosts' node leg
(`signing_algo=ecdsa`) and TLS probe, any direct answer of Kimi K3.1 Pro, Qwen, or DeepSeek-V4.1-Flash-1017-abliterated, and GitHub's
build attestations.
