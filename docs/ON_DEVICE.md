# Gemma 4 on the phone

teemoon picks the NPU, GPU or CPU for each phone, and proves each one with a test token before using it.

## supported chips

- **NPU:** the chips Google publishes Gemma 4 bundles for.
  - Google Tensor G5 and G6: Pixel 10 and 11 series, except the Pixel 10a.
  - Snapdragon 8 Elite: Galaxy S25, S25+, S25 Ultra, S25 Edge and Z Fold7, OnePlus 13, Xiaomi 15 series and other 8 Elite phones. not the S25 FE or Z Flip7, which use Exynos.
- **GPU or CPU:** every other phone.

## speeds

measured on Samsung Remote Test Lab with LiteRT-LM 0.18 (LiteRT 2.3), the version teemoon 1.1.0 shipped. each number is the median of 3 runs.

| phone | what was measured | result | date |
|---|---|---|---|
| Galaxy S26 Ultra, GPU | Gemma 4 E2B editing code, with speculative decoding | 96.9 tok/s | 2026-10-15 |
| Galaxy S26 Ultra, GPU | the same, for summaries, long retellings and short answers | 56–59 tok/s | 2026-10-15 |
| Galaxy S25 Ultra, NPU | reading a 1,024-token prompt, Google's benchmark method | 8,661 tok/s, first token in 0.14 s | 2026-10-14 |

speculative decoding uses Gemma's own drafter. teemoon turns it on where it measured faster: Snapdragon GPUs.
