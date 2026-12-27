import json, pathlib, re, sys
PROVIDERS = json.loads((pathlib.Path(__file__).resolve().parents[2] / "conformance/keyproviders.json").read_text())
OR  = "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"
OR2 = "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"
XAI = "xai-TESTxTESTxTESTxTEST0123456789abcdefABCDEF0123456789abcdefABCDEF0123456789"
NV  = "nvapi-TEST_test-TEST_test-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJ"
FW  = "fw_TESTtestTESTtest0123456789ab"
BSA = "BSATESTtestTESTtest0123456789a"
BSA2= "BSAANOTHERtest0123456789abcdef"
NEAR= "sk-0123456789abcdef0123456789abcdef"
OPENAI = "sk-proj-EXAMPLEexampleEXAMPLEexample0123456789"
GH  = "ghp_EXAMPLEexampleEXAMPLEexample012345"
ANT = "sk-ant-api03-TESTtestTEST_test-0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_testAA"
ANT2= "sk-ant-api03-ffffeeeeddddccccbbbbaaaa9999888877776666555544443333222211110000ffffeeeeddddccccbbbbaaaa99998888AA"
PROJ= "sk-proj-TESTtestTESTtest0123456789abcdefABCDEF"
def f(key, verdict, name=None, looksLike=None, **more):
    d = {"key": key, "name": name, "verdict": verdict}
    if looksLike: d["looksLike"] = looksLike
    return {**d, **more}
def server(key, provider, name=None): return f(key, "server", name, provider=provider)
def region(key, provider, name=None, picked=None): return f(key, "ask:region", name, provider=provider, **({"region": picked} if picked else {}))
def pasted(key, _text_name, base, name, wire="openai"):
    # The row and the saved label are the host, never a name from the text (a paste could call a stranger's server "openai prod").
    return f(key, "pasted", name, provider=base.split("://", 1)[1].split("/", 1)[0], base=base, wire=wire)
def bad(key, why, name, **more): return f(key, "bad_address", name, why=why, **more)
def never(provider, why, name=None): return f("", "never", name, provider=provider, why=why)
def one(note, text, *found, ignored=0): return {"note": note, "input": text, "found": list(found), "ignoredLines": ignored}
OAI  = "sk-TESTtestTEST0123456789T3BlbkFJTESTtestTEST0123456789"
SVC  = "sk-svcacct-TESTtestTEST_test-0123456789abcdef"
AIZA = "AIzaTESTtestTEST_test-0123456789abcdefgh"
AQ   = "AQ.Ab8TESTtestTEST0123456789_abcdefghijklmnop-TEST"
GSK  = "gsk_TESTtestTEST0123456789abcdefghijklmnopqrstuvwxyzTEST"
TGP  = "tgp_v1_TESTtest_TEST-0123456789abcdefghijklmnop"
PPLX = "pplx-TESTtestTEST0123456789abcdefghijklmnopqrstuv"
HF   = "hf_TESTtestTESTabcdefghijklmnopqrstuv"
B10  = "b10_TESTtestTEST0123456789abcdef"
ZAI  = "0123456789abcdef0123456789abcdef.TESTtest01234567"
HEX  = "7e57abcdef0123456789abcdef012345"
JWT  = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJURVNUMDEyMzQ1Njc4OSJ9.TESTtest0123456789abcdefTESTtest"
PREFIXED = [("anthropic", ANT), ("openai", PROJ), ("openai", SVC), ("openai", OAI), ("google gemini", AIZA), ("google gemini", AQ), ("groq", GSK),
            ("together ai", TGP), ("perplexity", PPLX), ("hugging face", HF), ("baseten", B10)]
NEVER = [("openai admin", "admin", "sk-admin-TESTtestTEST0123456789T3BlbkFJTESTtest"), ("anthropic admin", "admin", "sk-ant-admin01-TESTtestTEST_0123456789-abcdef"),
         ("replicate", "no_chat_api", "r8_TESTtestTEST0123456789abcdefghijklmnop"), ("github", "not_ai", GH),
         ("github", "not_ai", "github_pat_TESTtest0123456789_TESTtestTEST0123456789abcdef"),
         ("digitalocean account", "account", "dop_v1_7e570123456789abcdef7e570123456789abcdef7e570123456789abcdef"),
         ("databricks", "needs_workspace_address", "dapi7e570123456789abcdef0123456789ab"),
         ("together organization", "organization", "tgo_v1_TESTtest_TEST-0123456789abcdefghijklmnop")]
def plain(i): return f"TESTtest{i:02d}abcdef0123456789"   # no provider's prefix
cases = [
 {"note": "env dump from a mac terminal, with decoys: the AWS ones never come through, github is named without its key",
  "input": "TERM_PROGRAM=Apple_Terminal\nSHELL=/bin/zsh\nHOME=/Users/someone\nPATH=/opt/homebrew/bin:/usr/bin:/bin\n"
           "AWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE\nAWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY\n"
           f"GITHUB_TOKEN={GH}\nOPENAI_API_KEY={OPENAI}\nOPENROUTER_API_KEY={OR}\nXAI_API_KEY={XAI}\nLANG=en_US.UTF-8\n",
  "found": [never("github", "not_ai", "GITHUB_TOKEN"), server(OPENAI, "openai", "OPENAI_API_KEY"),
            f(OR, "openrouter", "OPENROUTER_API_KEY"), f(XAI, "grok", "XAI_API_KEY")], "ignoredLines": 7},
 {"note": ".env with a comment, export, double and single quotes and a trailing semicolon",
  "input": f"# teemoon keys\nexport FIREWORKS_API_KEY=\"{FW}\"\nexport NVIDIA_API_KEY='{NV}';\nBRAVE_SEARCH_API_KEY=\"{BSA}\"\nDEBUG=true\n",
  "found": [f(FW, "fireworks", "FIREWORKS_API_KEY"), f(NV, "nvidia", "NVIDIA_API_KEY"), f(BSA, "brave-search", "BRAVE_SEARCH_API_KEY")],
  "ignoredLines": 2},
 {"note": "a JSON object; braces alone are not lines with content; a nested github token is named without its key",
  "input": "{\n  \"OPENROUTER_API_KEY\": \"" + OR + "\",\n  \"NEAR_AI_API_KEY\": \"" + NEAR + "\",\n  \"other\": {\"GITHUB_TOKEN\": \"" + GH + "\"}\n}\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY"), f(NEAR, "near.ai", "NEAR_AI_API_KEY"), never("github", "not_ai", "GITHUB_TOKEN")], "ignoredLines": 0},
 {"note": "yaml, lower-case names match the table case-insensitively",
  "input": f"providers:\n  openrouter_api_key: {OR}\n  grok_api_key: \"{XAI}\"\n  temperature: 0.7\n",
  "found": [f(OR, "openrouter", "openrouter_api_key"), f(XAI, "grok", "grok_api_key")], "ignoredLines": 2},
 {"note": "keys mid-sentence; prose before a colon is not a variable name, so 'near key: sk-…' still asks",
  "input": f"here's my openrouter key {OR} and the xai one is {XAI}. thanks!\nnear key: {NEAR}\nuse {BSA} for search",
  "found": [f(OR, "openrouter"), f(XAI, "grok"), f(NEAR, "ask:sk"), f(BSA, "ask:brave")], "ignoredLines": 0},
 {"note": "several per line, assignments and bare keys; a repeat on a later line is not a new row",
  "input": f"OPENROUTER_API_KEY={OR} XAI_API_KEY={XAI} FIREWORKS_API_KEY={FW}\n{NV} {FW}\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY"), f(XAI, "grok", "XAI_API_KEY"), f(FW, "fireworks", "FIREWORKS_API_KEY"), f(NV, "nvidia")],
  "ignoredLines": 0},
 {"note": "the same key three times is one row, the first one seen",
  "input": f"OPENROUTER_API_KEY={OR}\n{OR}\nexport OPENROUTER_API_KEY=\"{OR}\"\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY")], "ignoredLines": 0},
 {"note": "two different keys for one provider are two rows; an unknown variable name with a definite prefix goes by the prefix",
  "input": f"OPENROUTER_API_KEY={OR}\nOPENROUTER_API_KEY_OLD={OR2}\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY"), f(OR2, "openrouter", "OPENROUTER_API_KEY_OLD")], "ignoredLines": 0},
 {"note": "the name says one provider and the prefix another: a mismatch row, never checked",
  "input": f"FIREWORKS_API_KEY={XAI}\nNEAR_AI_API_KEY={OR}\nOPENROUTER_API_KEY={NEAR}\n",
  "found": [f(XAI, "mismatch", "FIREWORKS_API_KEY", "grok"), f(OR, "mismatch", "NEAR_AI_API_KEY", "openrouter"),
            f(NEAR, "mismatch", "OPENROUTER_API_KEY", "ask:sk")], "ignoredLines": 0},
 {"note": "CRLF line ends (a Windows .env): the carriage return is never part of a key",
  "input": f"OPENROUTER_API_KEY={OR}\r\nPATH=/usr/bin\r\nNVIDIA_API_KEY={NV}\r\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY"), f(NV, "nvidia", "NVIDIA_API_KEY")], "ignoredLines": 1},
 {"note": "bare lines: BSA and bare sk- ask, a long key-shaped line with no prefix is not recognised, BRAVE_API_KEY asks which brave key",
  "input": f"{BSA}\n{NEAR}\nabcdef0123456789abcdef0123456789\nBRAVE_API_KEY={BSA2}\n",
  "found": [f(BSA, "ask:brave"), f(NEAR, "ask:sk"), f("abcdef0123456789abcdef0123456789", "unknown"), f(BSA2, "ask:brave", "BRAVE_API_KEY")],
  "ignoredLines": 0},
 {"note": "a known name with no recognised prefix goes by the name (older fireworks keys have no fw_); a value under 8 characters is not a key",
  "input": "FIREWORKS_API_KEY=abcd1234efgh5678ijkl\nNVIDIA_API_KEY=short\n",
  "found": [f("abcd1234efgh5678ijkl", "fireworks", "FIREWORKS_API_KEY")], "ignoredLines": 1},
 {"note": "an unknown variable with an ambiguous prefix belongs to something else and is dropped",
  "input": f"MY_TOKEN={BSA}\nOTHER_KEY={NEAR}\n",
  "found": [], "ignoredLines": 2},
 {"note": "smart quotes (typed into a box with smart punctuation on) read as straight quotes",
  "input": f"export OPENROUTER_API_KEY=\u201c{OR}\u201d\nXAI_API_KEY: \u2018{XAI}\u2019\n",
  "found": [f(OR, "openrouter", "OPENROUTER_API_KEY"), f(XAI, "grok", "XAI_API_KEY")], "ignoredLines": 0},
 {"note": "anthropic: its own env names and sk-ant- bare; the same key again mid-sentence is no new row; a bare sk-proj- is openai's and sk-or-v1- is still openrouter",
  "input": f"ANTHROPIC_API_KEY={ANT}\nexport CLAUDE_API_KEY=\"{ANT2}\"\nmy claude key is {ANT} thanks\n{PROJ}\n{OR}\n",
  "found": [server(ANT, "anthropic", "ANTHROPIC_API_KEY"), server(ANT2, "anthropic", "CLAUDE_API_KEY"), server(PROJ, "openai"), f(OR, "openrouter")],
  "ignoredLines": 0},
 {"note": "anthropic: an unknown variable with sk-ant- goes by the prefix; a near.ai name on an sk-ant- key, or an anthropic name on a bare sk- key, is a mismatch",
  "input": f"MY_LLM_KEY={ANT}\nNEAR_AI_API_KEY={ANT2}\nANTHROPIC_KEY={NEAR}\n",
  "found": [server(ANT, "anthropic", "MY_LLM_KEY"), f(ANT2, "mismatch", "NEAR_AI_API_KEY", "anthropic"),
            f(NEAR, "mismatch", "ANTHROPIC_KEY", "ask:sk")], "ignoredLines": 0},
 # ---- providers beside the presets (conformance/keyproviders.json)
 *[one(f"{p} alone, by its prefix", k + "\n", server(k, p)) for p, k in PREFIXED],
 *[one(f"{p['label']}: every name, with a key whose start says nothing", "".join(f"{n}={plain(i)}\n" for i, n in enumerate(p["names"])),
       *[(region if len(p["addresses"]) > 1 else server)(plain(i), p["label"], n) for i, n in enumerate(p["names"])])
   for p in PROVIDERS["providers"]],
 *[one(f"{w}: named, its key not kept, alone, under a name", f"{k}\nSOME_TOKEN={k}\n", never(w, why)) for w, why, k in NEVER],
 one("a key that can't chat stays that under a provider's name, and beside an address",
     f"OPENAI_API_KEY={NEVER[0][2]}\nOPENAI_BASE_URL=https://proxy.example.com/v1\n", never("openai admin", "admin", "OPENAI_API_KEY"), ignored=1),
 one("a real .env: twenty providers among decoys",
     "# llm keys\nAPP_VERSION=1.24.3\nNODE_VERSION=22.11.0\nHOST=api.internal.example.com\nDATABASE_URL=postgres://user:TESTpass0123456789@db.example.com:5432/app\n"
     "REDIS_URL=redis://cache.example.com:6379/0\nAWS_ACCESS_KEY_ID=AKIAIOSFODNN7EXAMPLE\nAWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY\n"
     f"GIT_COMMIT=7e570123456789abcdef0123456789abcdef0123\nIMAGE_DIGEST=sha256:7e570123456789abcdef0123456789abcdef0123456789abcdef0123456789ab\nSESSION_JWT={JWT}\n"
     f"MODEL_FILE=hf_model_weights_v2.safetensors\nSTRIPE_SECRET_KEY=sk_test_TESTtest0123456789abcdef\nGITHUB_TOKEN={GH}\n"
     f"OPENAI_API_KEY={PROJ}\nANTHROPIC_API_KEY={ANT}\nGEMINI_API_KEY={AIZA}\nMISTRAL_API_KEY={plain(1)}\nGROQ_API_KEY={GSK}\nCEREBRAS_API_KEY=csk-{plain(2)}\n"
     f"TOGETHER_API_KEY={TGP}\nDEEPSEEK_API_KEY=sk-7e570123456789abcdef0123456789ab\nPERPLEXITY_API_KEY={PPLX}\nVENICE_API_KEY={plain(3)}\nHF_TOKEN={HF}\n"
     f"BASETEN_API_KEY={B10}\nNOVITA_API_KEY=sk_{plain(4)}\nNEBIUS_API_KEY={plain(5)}\nOPENROUTER_API_KEY={OR}\nXAI_API_KEY={XAI}\nFIREWORKS_API_KEY={FW}\n"
     f"NVIDIA_API_KEY={NV}\nMOONSHOT_API_KEY=sk-{plain(6)}\nZAI_API_KEY={ZAI}\n",
     never("github", "not_ai", "GITHUB_TOKEN"), server(PROJ, "openai", "OPENAI_API_KEY"), server(ANT, "anthropic", "ANTHROPIC_API_KEY"),
     server(AIZA, "google gemini", "GEMINI_API_KEY"), server(plain(1), "mistral", "MISTRAL_API_KEY"), server(GSK, "groq", "GROQ_API_KEY"),
     server("csk-" + plain(2), "cerebras", "CEREBRAS_API_KEY"), server(TGP, "together ai", "TOGETHER_API_KEY"),
     server("sk-7e570123456789abcdef0123456789ab", "deepseek", "DEEPSEEK_API_KEY"), server(PPLX, "perplexity", "PERPLEXITY_API_KEY"),
     server(plain(3), "venice", "VENICE_API_KEY"), server(HF, "hugging face", "HF_TOKEN"), server(B10, "baseten", "BASETEN_API_KEY"),
     server("sk_" + plain(4), "novita", "NOVITA_API_KEY"), server(plain(5), "nebius", "NEBIUS_API_KEY"), f(OR, "openrouter", "OPENROUTER_API_KEY"),
     f(XAI, "grok", "XAI_API_KEY"), f(FW, "fireworks", "FIREWORKS_API_KEY"), f(NV, "nvidia", "NVIDIA_API_KEY"),
     region("sk-" + plain(6), "moonshot (kimi)", "MOONSHOT_API_KEY"), region(ZAI, "z.ai (glm)", "ZAI_API_KEY"), ignored=13),
 one("sk- alone stays a question", NEAR, f(NEAR, "ask:sk")),
 one("an sk- key holding openai's marker is openai's, also mid-sentence; under near.ai's name it is a mismatch",
     f"try {OAI} please\nNEAR_AI_API_KEY={PROJ}\n", server(OAI, "openai"), f(PROJ, "mismatch", "NEAR_AI_API_KEY", "openai")),
 one("groq is not grok: each name with the other's key is a mismatch", f"GROQ_API_KEY={XAI}\nGROK_API_KEY={GSK}\n",
     f(XAI, "mismatch", "GROQ_API_KEY", "grok"), f(GSK, "mismatch", "GROK_API_KEY", "groq")),
 one("name and prefix disagree between two table providers", f"MISTRAL_API_KEY={HF}\nOPENAI_API_KEY={OR}\n",
     f(HF, "mismatch", "MISTRAL_API_KEY", "hugging face"), f(OR, "mismatch", "OPENAI_API_KEY", "openrouter")),
 one("a plain sk- says nothing against a table provider's name", f"DEEPSEEK_API_KEY={NEAR}\n", server(NEAR, "deepseek", "DEEPSEEK_API_KEY")),
 one("the same key twice, under two providers' names: one row, the first; it is never sent to the second",
     f"MISTRAL_API_KEY={HEX}\nVENICE_API_KEY={HEX}\n", server(HEX, "mistral", "MISTRAL_API_KEY")),
 one("an unknown FOO_API_KEY with a key-shaped value is unknown; FOO_TOKEN, FOO_KEY and a placeholder are dropped",
     f"QIANFAN_API_KEY={HEX}\nQIANFAN_TOKEN={plain(1)}\nQIANFAN_KEY={plain(2)}\nOTHER_API_KEY=your-api-key-goes-here\nTHIRD_API_KEY=ab/{HEX}\n",
     f(HEX, "unknown", "QIANFAN_API_KEY"), ignored=4),
 # ---- an address in the paste
 one("a proxy: the pasted address wins over openai's, and is the label", f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL=https://proxy.example.com/v1\n",
     pasted(PROJ, "proxy.example.com", "https://proxy.example.com/v1", "OPENAI_API_KEY")),
 one("a proxy for a preset's name, address first, with a port", f"OPENROUTER_BASE_URL=https://proxy.example.com:8443/or\nOPENROUTER_API_KEY={NEAR}\n",
     pasted(NEAR, "proxy.example.com:8443", "https://proxy.example.com:8443/or", "OPENROUTER_API_KEY")),
 one("openai's own address, whole, bare or with a slash, is openai", f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL=https://api.openai.com/v1/\n",
     server(PROJ, "openai", "OPENAI_API_KEY")),
 one("a bare own address is the table's", f"OPENAI_API_KEY={PROJ}\nOPENAI_API_BASE=https://api.openai.com\n", server(PROJ, "openai", "OPENAI_API_KEY")),
 one("deepseek's /v1 spelling is the table's address", f"DEEPSEEK_API_KEY={HEX}\nDEEPSEEK_BASE_URL=https://api.deepseek.com/v1\n", server(HEX, "deepseek", "DEEPSEEK_API_KEY")),
 one("a preset's own address is the preset", f"NEAR_AI_API_KEY={NEAR}\nNEAR_AI_BASE_URL=https://cloud-api.near.ai/v1\n", f(NEAR, "near.ai", "NEAR_AI_API_KEY")),
 one("an openai name used for openrouter: key and address agree", f"OPENAI_API_KEY={OR}\nOPENAI_BASE_URL=https://openrouter.ai/api/v1\n", f(OR, "openrouter", "OPENAI_API_KEY")),
 one("an openai name, a key that says nothing and another provider's address: that address, waiting for the tap",
     f"OPENAI_API_KEY={HEX}\nOPENAI_BASE_URL=https://api.mistral.ai/v1\n", pasted(HEX, "mistral", "https://api.mistral.ai/v1", "OPENAI_API_KEY")),
 one("a key only one provider uses beside another provider's address is a mismatch", f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL=https://api.mistral.ai/v1\n",
     f(PROJ, "mismatch", "OPENAI_API_KEY", "openai")),
 one("name, key and address all disagree: a mismatch", f"MISTRAL_API_KEY={OR}\nMISTRAL_BASE_URL=https://proxy.example.com/v1\n",
     f(OR, "mismatch", "MISTRAL_API_KEY", "openrouter")),
 one("two pairs in one paste, .env, either order", f"ACME_API_KEY={HEX}\nACME_BASE_URL=https://llm.acme.example/v1\nMY_LAB_ENDPOINT=https://lab.example.com\nMY_LAB_API_KEY={plain(7)}\n",
     pasted(HEX, "acme", "https://llm.acme.example/v1", "ACME_API_KEY"), pasted(plain(7), "my lab", "https://lab.example.com/v1", "MY_LAB_API_KEY")),
 one("yaml pairs, address first, quoted and with a comment", f"llm:\n  acme_api_base: \"https://llm.acme.example/v1/chat/completions\"  # ours\n  acme_api_key: {HEX}\n",
     pasted(HEX, "acme", "https://llm.acme.example/v1", "acme_api_key"), ignored=1),
 one("JSON pairs on their own lines, and all on one", '{\n "ACME_API_KEY": "' + HEX + '",\n "ACME_API_URL": "https://llm.acme.example/v1"\n}\n{"LAB_BASE_URL":"https://lab.example.com/api","LAB_API_KEY":"' + plain(8) + '"}',
     pasted(HEX, "acme", "https://llm.acme.example/v1", "ACME_API_KEY"), pasted(plain(8), "lab", "https://lab.example.com/api", "LAB_API_KEY")),
 one("an address with no key of its stem pairs with nothing", f"ACME_BASE_URL=https://llm.acme.example/v1\nMISTRAL_API_KEY={HEX}\n", server(HEX, "mistral", "MISTRAL_API_KEY"), ignored=1),
 one("http to a public host is refused and never falls back to the provider", f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL=http://proxy.example.com/v1\nACME_API_KEY={HEX}\nACME_BASE_URL=http://acme.example\n",
     bad(PROJ, "not_https", "OPENAI_API_KEY", host="proxy.example.com"), bad(HEX, "not_https", "ACME_API_KEY", host="acme.example")),
 one("http is fine on a private network", f"OLLAMA_API_KEY={HEX}\nOLLAMA_BASE_URL=http://192.168.1.20:11434\nLAB_API_KEY=sk-1234TEST\nLAB_ENDPOINT=http://box.local:8000/v1\n",
     pasted(HEX, "192.168.1.20:11434", "http://192.168.1.20:11434/v1", "OLLAMA_API_KEY"), pasted("sk-1234TEST", "lab", "http://box.local:8000/v1", "LAB_API_KEY")),
 one("a private-looking public host is not private", f"LAB_API_KEY={HEX}\nLAB_BASE_URL=http://10.0.0.1.example.com/v1\n", bad(HEX, "not_https", "LAB_API_KEY", host="10.0.0.1.example.com")),
 *[one(f"an address that hides its host or isn't one is unreadable: {u}", f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL={u}\n", bad(PROJ, "unreadable", "OPENAI_API_KEY"))
   for u in ["https://api.openai.com@proxy.example.com/v1", "https://api.openai.com\\@proxy.example.com", "https://proxy.example.com/v1?to=x", "https://\u0430pi.openai.com/v1", "https://proxy.example.com/a/../v1", "proxy.example.com/v1", "${PROXY_URL}"]],
 one("an unknown name beside something that is no address: as if it weren't there", f"CATALOG_API_KEY={HEX}\nCATALOG_ENDPOINT=/v2/items\n", f(HEX, "unknown", "CATALOG_API_KEY"), ignored=1),
 one("two different addresses for one name: none is chosen", f"ACME_API_KEY={HEX}\nACME_BASE_URL=https://a.example.com/v1\nACME_ENDPOINT=https://b.example.com/v1\n", bad(HEX, "several", "ACME_API_KEY")),
 one("a commented-out or empty address is not in use", f"OPENAI_API_KEY={PROJ}\n# OPENAI_BASE_URL=http://localhost:11434/v1\nOPENAI_API_BASE=\n", server(PROJ, "openai", "OPENAI_API_KEY"), ignored=2),
 one("anthropic's name keeps the Messages wire on a proxy; so does an address ending in /anthropic",
     f"ANTHROPIC_API_KEY={ANT}\nANTHROPIC_BASE_URL=https://proxy.example.com\nACME_API_KEY={HEX}\nACME_BASE_URL=https://llm.acme.example/anthropic\n",
     pasted(ANT, "proxy.example.com", "https://proxy.example.com/v1", "ANTHROPIC_API_KEY", "anthropic"),
     pasted(HEX, "acme", "https://llm.acme.example/anthropic/v1", "ACME_API_KEY", "anthropic")),
 one("a region pasted as an address is that region, waiting for the tap; another path on the provider's host keeps its label",
     f"MOONSHOT_API_KEY={HEX}\nMOONSHOT_BASE_URL=https://api.moonshot.cn/v1\nZAI_API_KEY={ZAI}\nZAI_BASE_URL=https://api.z.ai/api/coding/paas/v4\n",
     pasted(HEX, "moonshot (kimi)", "https://api.moonshot.cn/v1", "MOONSHOT_API_KEY"), pasted(ZAI, "z.ai (glm)", "https://api.z.ai/api/coding/paas/v4", "ZAI_API_KEY")),
 one("a web-search key takes no address but brave's own", f"BRAVE_SEARCH_API_KEY={BSA}\nBRAVE_SEARCH_ENDPOINT=https://api.search.brave.com/res/v1/web/search\n", f(BSA, "brave-search", "BRAVE_SEARCH_API_KEY"), ignored=1),
 one("a web-search key beside another address is not sent to brave", f"BRAVE_SEARCH_API_KEY={BSA}\nBRAVE_SEARCH_ENDPOINT=https://proxy.example.com\n", bad(BSA, "unreadable", "BRAVE_SEARCH_API_KEY")),
 # ---- dots
 one("dotted keys are whole: google's AQ. bare, in a sentence and named; xxxxxxxx.yyyy under its name and alone",
     f"use {AQ}. thanks\nGEMINI_API_KEY=\"AQ.Cd9TESTtestTEST0123456789_abcdefghijklmnop\"\nBASETEN_API_KEY=TESTte01.TESTtestTEST0123456789abcdef0123\nZAI_API_KEY={ZAI}\n7e57abcdef.0123456789abcdefTEST\n",
     server(AQ, "google gemini"), server("AQ.Cd9TESTtestTEST0123456789_abcdefghijklmnop", "google gemini", "GEMINI_API_KEY"),
     server("TESTte01.TESTtestTEST0123456789abcdef0123", "baseten", "BASETEN_API_KEY"), region(ZAI, "z.ai (glm)", "ZAI_API_KEY"), f("7e57abcdef.0123456789abcdefTEST", "unknown")),
 one("hosts, versions, file names, JWTs and prose with dots are not keys, bare or under a name",
     f"api.sk-static-assets-cdn.example.com\nhttps://sk-proj-static-assets-cdn.example.com/x\n10.15.7.20251222.build01\nbackup20251222.production.tar.gz\nfw_driver_update_package_v2.bin\n{JWT}\n"
     f"MISTRAL_API_KEY={JWT}\nVENICE_API_KEY=api.venice01.example.com\nhf_hub_enable_hf_transfer dapiVersionSomethingLong pplx-research-notes-2025\nsee section.fourteen for the internationalization.guidelines01\n", ignored=10),
 # ---- text that isn't English or ASCII
 one("full-width colon, equals and spaces read as the ASCII ones", f"DEEPSEEK_API_KEY\uff1a{NEAR}\nMISTRAL_API_KEY\uff1d{plain(1)}\nexport\u3000VENICE_API_KEY\u3000\uff1a\u3000{plain(2)}\n",
     server(NEAR, "deepseek", "DEEPSEEK_API_KEY"), server(plain(1), "mistral", "MISTRAL_API_KEY"), server(plain(2), "venice", "VENICE_API_KEY")),
 *[one(f"a key before {m} neither loses nor gains a character, named, bare and dotted", f"MISTRAL_API_KEY={plain(1)}{m}v2\nsk-{plain(2)}{m}next2\n{GSK}{m}\nZAI_API_KEY\uff1a{ZAI}{m}\n",
       server(plain(1), "mistral", "MISTRAL_API_KEY"), f("sk-" + plain(2), "ask:sk"), server(GSK, "groq"), region(ZAI, "z.ai (glm)", "ZAI_API_KEY"))
   for m in "\u3002\uff0c\uff1b\u3001\uff09\u300d\u201d\u2019"],
 one("full-width quotes and brackets around a key are not part of it",
     f"\u300c{OR}\u300d\n\uff08{NV}\uff09\nMISTRAL_API_KEY\uff1a\u201c{plain(1)}\u201d\nVENICE_API_KEY\uff1d\u2018{plain(2)}\u2019\nPOE_API_KEY\uff1a\u300c{plain(3)}\u300d\n\u201c{plain(4)}\u201d\uff1b\n",
     f(OR, "openrouter"), f(NV, "nvidia"), server(plain(1), "mistral", "MISTRAL_API_KEY"), server(plain(2), "venice", "VENICE_API_KEY"), server(plain(3), "poe", "POE_API_KEY"), f(plain(4), "unknown")),
 one("several on one line with full-width marks between", f"OPENROUTER_API_KEY\uff1d{OR}\uff0cXAI_API_KEY\uff1d{XAI}\u3002{NV}\u3001{FW}\n",
     f(OR, "openrouter", "OPENROUTER_API_KEY"), f(XAI, "grok", "XAI_API_KEY"), f(NV, "nvidia"), f(FW, "fireworks")),
 one("zero-width characters and direction marks around a key are ignored: after =, before a quote, at both ends, alone on a line",
     f"\ufeffMISTRAL_API_KEY=\u200b{plain(1)}\u200b\nVENICE_API_KEY\u2060=\"\u200d{plain(2)}\u200c\"\n\u200e{OR}\u200f\n\u200b{plain(3)}\u200b\n\u2068{GSK}\u2069\n\u200b\n",
     server(plain(1), "mistral", "MISTRAL_API_KEY"), server(plain(2), "venice", "VENICE_API_KEY"), f(OR, "openrouter"), f(plain(3), "unknown"), server(GSK, "groq")),
 one("non-breaking spaces around a key are spaces", f"MISTRAL_API_KEY\u00a0=\u00a0{plain(1)}\u00a0\nkey\u00a0{OR}\u202fmerci\n{XAI}\u00a0{NV}\n\u00a0{plain(3)}\u00a0\n",
     server(plain(1), "mistral", "MISTRAL_API_KEY"), f(OR, "openrouter"), f(XAI, "grok"), f(NV, "nvidia"), f(plain(3), "unknown")),
 *[one(f"U+{ord(z):04X} inside a key: not a key, not repaired, not cut", f"MISTRAL_API_KEY={plain(1)}{z}{plain(2)}\n{OR[:40]}{z}{OR[40:]}\nsk-{plain(3)}{z}{plain(4)}\n{plain(5)}{z}{plain(6)}\nZAI_API_KEY={ZAI[:32]}{z}{ZAI[32:]}\n", ignored=5)
   for z in "\u200b\u200c\u200d\u200e\u200f\u2060\ufeff\u00ad\u202e"],
 *[one(f"U+{ord(z):04X} inside a key: not a key", f"MISTRAL_API_KEY={plain(1)}{z}{plain(2)}\n{OR[:40]}{z}{OR[40:]}\nsk-{plain(3)}{z}{plain(4)}\n{plain(5)}{z}{plain(6)}\n", ignored=4) for z in "\u00a0\u202f"],
 *[one(f"a look-alike or full-width letter in or at the end of a key: not a key ({z})", f"MISTRAL_API_KEY={plain(1)}{z}{plain(2)}\n{OR[:40]}{z}{OR[40:]}\nsk-{plain(3)}{z}\n{plain(5)}{z}{plain(6)}\n", ignored=4)
   for z in "\u0430\u039a\u00e9\uff21\uff11"],
 *[one(f"letters of another script right beside a key: {a}", f"{a}{OR}{b}\n{a}sk-{plain(1)}{b}\n{a}MISTRAL_API_KEY={plain(2)}{b}\n{b}{GSK}\n",
       f(OR, "openrouter"), f("sk-" + plain(1), "ask:sk"), server(plain(2), "mistral", "MISTRAL_API_KEY"), server(GSK, "groq"))
   for a, b in [("\u5bc6\u94a5", "\u8bf7\u4fdd\u5b58"), ("\u30ad\u30fc\u306f", "\u3067\u3059"), ("\ud0a4\ub294", "\uc785\ub2c8\ub2e4"), ("\u043a\u043b\u044e\u0447:", "\u0432\u043e\u0442"), ("\u043a\u043b\u044e\u0447", "\u0432\u043e\u0442"), ("\u0627\u0644\u0645\u0641\u062a\u0627\u062d", "\u0634\u0643\u0631\u0627")]],
 one("right-to-left lines, with and without marks", f"\u0627\u0644\u0645\u0641\u062a\u0627\u062d: {OR}\n\u200f\u05de\u05e4\u05ea\u05d7: \u200e{GSK}\u200e\u060c \u05ea\u05d5\u05d3\u05d4\n\u202bMISTRAL_API_KEY={plain(1)}\u202c\n\u0634\u0643\u0631\u0627\n",
     f(OR, "openrouter"), server(GSK, "groq"), server(plain(1), "mistral", "MISTRAL_API_KEY"), ignored=1),
 *[one(f"an address with a letter that only looks right, or hidden, or not ASCII, is refused and the key goes nowhere: {ascii(u)}",
       f"OPENAI_API_KEY={PROJ}\nOPENAI_BASE_URL={u}\n", bad(PROJ, "unreadable", "OPENAI_API_KEY"))
   for u in ["https://api.\u043epenai.com/v1", "https://api.openai.c\u03bfm/v1", "https://openrouter.ai\u200b.example.com/v1", "https://\uff41pi.openai.com/v1", "https://to\u212aen.example.com/v1", "https://api.deep\u017feek.com/v1",
             "https://api.openai\u3002com/v1", "https://api.openai\uff0ecom/v1", "https://api.openai\u3001com/v1", "https://api.openai\u00a0.com/v1", "https://api.o\u200bpenai.com/v1", "https://api.openai.com/\u202e1v", "https://\u4f8b\u3048.example/v1",
             "https://api.openai.com\u5bc6\u94a5", "https\uff1a//api.openai.com/v1", "https://xn--pi-6kc.openai.com/v1", "https://api.xn--penai-fyd.com/v1"]],
 one("an address before a full-width mark or in full-width quotes is whole", f"ACME_API_KEY\uff1a{HEX}\nACME_BASE_URL\uff1ahttps://llm.acme.example/v1\u3002\nLAB_BASE_URL\uff1d\u201chttps://lab.example.com\u201d\uff0cLAB_API_KEY\uff1d{plain(1)}\nMY_LAB_ENDPOINT=https://my.example.com\uff0c\u5bc6\u94a5\u5728\u4e0b\u9762\nMY_LAB_API_KEY={plain(2)}\n",
     pasted(HEX, "acme", "https://llm.acme.example/v1", "ACME_API_KEY"), pasted(plain(1), "lab", "https://lab.example.com/v1", "LAB_API_KEY"), pasted(plain(2), "my lab", "https://my.example.com/v1", "MY_LAB_API_KEY")),
 # ---- a provider's name in plain words: a hint, never a verdict
 *[one(f"{p['label']}: each of its plain names is a hint on " + ("a key that starts like nothing; its own keys never start with a bare sk-, so none there" if p.get("onlyItsPrefixes") else "an sk- key and on one that starts like nothing"),
       "".join(f"{w} key: sk-{plain(i)}\n{w} \u5bc6\u94a5\uff1a{plain(50 + i)}\n" for i, w in enumerate(p["spoken"])),
       *[f(k, v, **({} if v == "ask:sk" and p.get("onlyItsPrefixes") else {"hint": p["label"]}), **({"region": "china"} if len(p["addresses"]) > 1 and not w.isascii() else {}))
         for i, w in enumerate(p["spoken"]) for k, v in (("sk-" + plain(i), "ask:sk"), (plain(50 + i), "unknown"))])
   for p in PROVIDERS["providers"]],
 *[one(f"{p['service']}: its plain names are a hint on a key that starts like nothing" + ("" if p["service"] == "near.ai" else "; its own keys never start with a bare sk-, so none there"),
       "".join(f"{w} key: sk-{plain(i)}\n{w}: {plain(50 + i)}\n" for i, w in enumerate(p["spoken"])),
       *[r for i, w in enumerate(p["spoken"]) for r in (f("sk-" + plain(i), "ask:sk", **({"hint": "near.ai"} if p["service"] == "near.ai" else {})), f(plain(50 + i), "unknown", hint=p["service"]))])
   for p in PROVIDERS["presetSpoken"]],
 one("a name in any case, glued to other scripts; the line above counts too, and is not an ignored line",
     f"\u6211\u7684DeepSeek\u5bc6\u94a5\uff1a{NEAR}\n\nKimi\uff08\u6708\u4e4b\u6697\u9762\uff09\nsk-{plain(1)}\n\n\u667a\u8c31\uff1a\n{ZAI}\n",
     f(NEAR, "ask:sk", hint="deepseek"), f("sk-" + plain(1), "ask:sk", hint="moonshot (kimi)", region="china"), f(ZAI, "unknown", hint="z.ai (glm)", region="china")),
 one("a line further up says nothing", f"deepseek\n\n{NEAR}\n", f(NEAR, "ask:sk"), ignored=1),
 one("a line above that has its own key names only that one; a variable's name is no plain name", f"deepseek key: sk-{plain(1)}\n{NEAR}\nMISTRAL_API_KEY={plain(2)}\nsk-{plain(3)}\nDEEPSEEK_BASE_URL=\nsk-{plain(4)}\n",
     f("sk-" + plain(1), "ask:sk", hint="deepseek"), f(NEAR, "ask:sk"), server(plain(2), "mistral", "MISTRAL_API_KEY"), f("sk-" + plain(3), "ask:sk"), f("sk-" + plain(4), "ask:sk"), ignored=1),
 one("the key's own line wins over the one above", f"deepseek\nkimi key: {NEAR}\n", f(NEAR, "ask:sk", hint="moonshot (kimi)"), ignored=1),
 one("two providers named: no hint, on one line, above, or one of them a preset; two on its own line don't fall back to the line above",
     f"deepseek or kimi key: {NEAR}\ndeepseek / qwen\nsk-{plain(1)}\nopenrouter deepseek key: sk-{plain(2)}\nmistral\ndeepseek kimi sk-{plain(3)}\n",
     f(NEAR, "ask:sk"), f("sk-" + plain(1), "ask:sk"), f("sk-" + plain(2), "ask:sk"), f("sk-" + plain(3), "ask:sk"), ignored=2),
 one("a prefix only another provider uses wins: no hint, no question", f"deepseek key: {OR}\nkimi \u5bc6\u94a5\uff1a{PROJ}\nqwen: {GSK}\nglm {BSA}\n",
     f(OR, "openrouter"), server(PROJ, "openai"), server(GSK, "groq"), f(BSA, "ask:brave")),
 one("everyday words are no provider's name; nor is a name inside a longer word or in the key itself",
     f"put it near the top: sk-{plain(1)}\nwe work together, key: sk-{plain(2)}\npoe and meta said sk-{plain(3)}\nark step fireworks venice sk-{plain(4)}\nmydeepseeks qwen3 kimi_x sk-{plain(5)}\nsk-kimi-{plain(6)}\n",
     *[f("sk-" + plain(i), "ask:sk") for i in range(1, 6)], f("sk-kimi-" + plain(6), "ask:sk")),
 one("'openai compatible' is no openai key; the other name on that line still counts", f"openai compatible key: {NEAR}\nDeepSeek\uff08\u517c\u5bb9 OpenAI\uff09\u5bc6\u94a5\uff1ask-{plain(1)}\n", f(NEAR, "ask:sk"), f("sk-" + plain(1), "ask:sk", hint="deepseek")),
 one("KEY and API_KEY alone, or a provider's name in capitals, before the colon are plain words once a provider is named",
     f"DeepSeek API KEY\uff1a{NEAR}\nKIMI: sk-{plain(1)}\n\u667a\u8c31\nAPI_KEY={ZAI}\n", f(NEAR, "ask:sk", hint="deepseek"), f("sk-" + plain(1), "ask:sk", hint="moonshot (kimi)"), f(ZAI, "unknown", hint="z.ai (glm)", region="china")),
 one("a key that is a uuid, as ark's are, after the provider's name", "\u8c46\u5305 key\uff1a7e570123-4567-89ab-cdef-0123456789ab\n", f("7e570123-4567-89ab-cdef-0123456789ab", "unknown", hint="bytedance ark (doubao)", region="china")),
 one("an unknown variable's key is still another service's, whoever is named above it; a named one needs no hint",
     f"# deepseek\nMY_LLM_KEY={NEAR}\n# deepseek\nMISTRAL_API_KEY=sk-{plain(1)}\n# deepseek\nQIANFAN_API_KEY={HEX}\n", server("sk-" + plain(1), "mistral", "MISTRAL_API_KEY"), f(HEX, "unknown", "QIANFAN_API_KEY"), ignored=4),
 one("on a line that names a provider, a hash, a model id, a link or a second long word is not a key",
     f"deepseek commit 7e570123456789abcdef0123456789abcdef0123\ndeepseek: deepseek-v4-flash-20251222-instruct\nkimi https://platform.example.com/files/{HEX}\nqwen sha256:{HEX}{HEX}\nglm key: {HEX} {plain(1)}\n", ignored=5),
 # ---- regions
 one("the provider's Chinese name on the key's line or the one above preselects china, and only that", f"# \u901a\u4e49\u5343\u95ee\nDASHSCOPE_API_KEY={HEX}\nMOONSHOT_API_KEY={plain(1)} # \u6708\u4e4b\u6697\u9762\n# minimax\nMINIMAX_API_KEY={plain(2)}\n# \u8c46\u5305\nSTEPFUN_API_KEY={plain(3)}\n",
     region(HEX, "alibaba (qwen)", "DASHSCOPE_API_KEY", "china"), region(plain(1), "moonshot (kimi)", "MOONSHOT_API_KEY", "china"), region(plain(2), "minimax", "MINIMAX_API_KEY"), region(plain(3), "stepfun", "STEPFUN_API_KEY"), ignored=2),
 one("the provider's own china address anywhere in the paste preselects china; another provider's doesn't", f"curl https://api.moonshot.cn/v1/models\nMOONSHOT_API_KEY={HEX}\nZAI_API_KEY={ZAI}\n",
     region(HEX, "moonshot (kimi)", "MOONSHOT_API_KEY", "china"), region(ZAI, "z.ai (glm)", "ZAI_API_KEY"), ignored=1),
 one("both of its addresses, or a longer host: nothing is preselected", f"api.moonshot.cn or api.moonshot.ai\nMOONSHOT_API_KEY={HEX}\nhttps://api.minimax.cn.example.com\nMINIMAX_API_KEY={plain(1)}\n",
     region(HEX, "moonshot (kimi)", "MOONSHOT_API_KEY"), region(plain(1), "minimax", "MINIMAX_API_KEY"), ignored=2),
 {"note": "empty paste", "input": "", "found": [], "ignoredLines": 0},
]
def bar(n): return f"bar {n}"
drawings = [
 {"note": "full-width marks and Chinese are bars as wide as the text, the key sits where it was", "input": f"\u6211\u7684\u5bc6\u94a5\uff1a{GSK}\u3002\u8c22\u8c22", "lines": [[bar(5), GSK, bar(3)]]},
 {"note": "what has no width takes none", "input": f"\u200bMISTRAL_API_KEY=\u200b{plain(1)}\u200b\u3000ok", "lines": [[bar(16), plain(1), "space", bar(2)]]},
 {"note": "a key with a hidden character inside is a bar", "input": f"{OR[:40]}\u200b{OR[40:]}\n\u00a0{OR}", "lines": [[bar(len(OR))], [OR]]},
 {"note": "right to left: the marks take no room", "input": f"\u200f\u05de\u05e4\u05ea\u05d7: \u200e{GSK}\u200e", "lines": [[bar(5), "space", GSK]]},
]
names = {
 "NEAR_AI_API_KEY": "near.ai", "NEARAI_API_KEY": "near.ai", "NEAR_API_KEY": "near.ai", "NEAR_AI_KEY": "near.ai",
 "OPENROUTER_API_KEY": "openrouter", "OPENROUTER_KEY": "openrouter",
 "XAI_API_KEY": "grok", "XAI_KEY": "grok", "GROK_API_KEY": "grok", "GROK_KEY": "grok",
 "FIREWORKS_API_KEY": "fireworks", "FIREWORKS_KEY": "fireworks", "FIREWORKS_AI_API_KEY": "fireworks",
 "NVIDIA_API_KEY": "nvidia", "NVIDIA_KEY": "nvidia", "NVIDIA_NIM_API_KEY": "nvidia",
 "BRAVE_SEARCH_API_KEY": "brave-search", "BRAVE_SEARCH_KEY": "brave-search",
 "BRAVE_ANSWERS_API_KEY": "brave-answers", "BRAVE_ANSWERS_KEY": "brave-answers",
 "BRAVE_API_KEY": "ask:brave", "BRAVE_KEY": "ask:brave",
}
prefixes = [
 {"prefix": "sk-or-v1-", "guess": "openrouter"}, {"prefix": "xai-", "guess": "grok"},
 {"prefix": "nvapi-", "guess": "nvidia"}, {"prefix": "fw_", "guess": "fireworks"},
 {"prefix": "BSA", "guess": "ask:brave"}, {"prefix": "sk-", "guess": "ask:sk"},
]
guesses = [
 {"value": OR, "guess": "openrouter"}, {"value": "  " + XAI + "\n", "guess": "grok"}, {"value": NV, "guess": "nvidia"},
 {"value": FW, "guess": "fireworks"}, {"value": BSA, "guess": "ask:brave"}, {"value": ANT, "guess": "anthropic"},
 {"value": "sk-ant-", "guess": "anthropic"}, {"value": NEAR, "guess": "ask:sk"}, {"value": "sk-or-", "guess": "ask:sk"},
 {"value": PROJ, "guess": "openai"}, {"value": "sk-an", "guess": "ask:sk"}, {"value": "bsa" + "TESTtest0123456789", "guess": None},
 {"value": GH, "guess": "never:github"}, *[{"value": k, "guess": p} for p, k in PREFIXED], *[{"value": k, "guess": "never:" + w} for w, _, k in NEVER],
 {"value": "hf_hub_enable_hf_transfer", "guess": None}, {"value": "", "guess": None},
]
doc = {
 "fixtureClass": "keypaste", "kitVersion": "0.5.0", "sourceOfTruth": "teemoon-ios",
 "spec": "docs/design/65-onboarding-ios/BRIEF-keys.md, 'Flexible key paste' (the maintainer's call, 2026-12-15); KeyPaste.swift / KeyPrefix.swift; Anthropic keys (sk-ant-, ANTHROPIC_API_KEY) recognised: the maintainer's call, 2026-12-20; most providers' keys and pasted addresses: the maintainer's call, 2026-12-22",
 "rule": ("Smart quotes (U+201C U+201D U+201E U+2018 U+2019 U+201A) are first read as \" and '. Lines split on any line end (CRLF is one). A key is a run of [A-Za-z0-9_-], or a dotted key (below). An assignment is NAME, optional quotes, "
          "spaces, ':' or '=', spaces, an optional quote, then the value run; NAME is [A-Za-z_][A-Za-z0-9_]* not preceded by [A-Za-z0-9_-]. "
          "It counts only when NAME (upper-cased) is in 'names', or looks like a variable (has '_' or is all upper case, 2+ chars); "
          "any other 'word:' is prose. An assignment value under minNamedLength characters is no key. Known NAME: its prefix guess agrees -> the named service "
          "(bare sk- agrees with near.ai, BSA with either brave), no guess -> the named service, any other guess -> mismatch (looksLike = the guess). "
          "BRAVE_API_KEY asks which brave key. Unknown variable NAME: a definite prefix (not ask:*) -> that service, else the value "
          "is dropped (or unknown, below). The whole word after '=' (to whitespace or one of \"',;}) is never scanned again. Outside assignments, every key run of "
          "minBareLength+ characters with a prefix guess is a row (name null). A line that is nothing but one key run (quotes and trailing ;, removed) "
          "of minBareLength+ characters, with a letter and a digit and no guess, is 'unknown'. The same key again is not a new row; the first wins. "
          "ignoredLines counts lines with a letter or digit on which no key was found. Prefixes are tried in order, case-sensitive, "
          "on the value with whitespace and line ends trimmed. "
          "PROVIDERS BESIDE THE PRESETS are keyproviders.json's: its never_a_chat_key, then its prefixes, are tried before 'prefixes'; its names after 'names'. "
          "Verdict 'server' = one address; 'ask:region' = two, the user picks. Under such a name a bare sk- is no disagreement; the value must reach the end of its word. "
          "'never' = a key that can't chat, wherever it stands; its key is not returned (\"\") and it is drawn as a bar. "
          "Unknown FOO_API_KEY whose value is minBareLength+ with a letter and a digit and reaches the end of its word: 'unknown'. "
          "DOTTED KEY: 'dottedKey', minBareLength+, with a digit. An assigned value takes in its dots; one with a dot that is no dotted key is no key. Outside assignments a dotted key with a definite "
          "guess is a row; any other dotted word in lower case with no run of 16+ letters and digits holding a digit is a host or file name and is not scanned; the rest is scanned run by run. "
          "ADDRESS: NAME ending in one of 'addressSuffixes' (case-insensitive; the rest is its stem), then : or =, then a word to whitespace or one of \"',;}. Not when commented out (before it: a line starting # or //, or a # after a space), not when empty. "
          "It pairs with a key whose name, less one of 'keySuffixes', has that stem, if the name is known or ends _API_KEY. It must match 'addressShape' whole, ignoring case, with a port under 65536, no '..' in the host and no dots-only path part, else 'unreadable'; "
          "http only to a private host (Provider.isPrivateHost), else 'not_https'; two different ones for a stem: 'several'. Those three are 'bad_address': never sent, not even to the named provider "
          "(an unknown name with no definite prefix ignores an unreadable one). A definite prefix is a mismatch when the address is another known provider's host, or when name and prefix disagree and the address is not the prefix's provider's. "
          "An address that is a provider's own (https, same host, same path or none, or /v1 where the table has none) and that provider is the name's or the prefix's: that provider's verdict, unless it has two regions. "
          "Any other: 'pasted', base = the address less trailing /, /chat/completions or the /messages of /v1/messages, with /v1 added to a bare host; the Messages wire for anthropic's names and keys (keyproviders.json), /v1/messages and paths ending /anthropic (or /anthropic/v1), always ending /v1. "
          "A provider's own address keeps the table's spelling. Its label (and 'provider') is the host with its port, never a name from the text. "
          "A web-search or BRAVE_API_KEY key ignores brave's own host and is 'bad_address' (unreadable) with any other. A line whose address was used is not ignored. "
          "TEXT THAT ISN'T ASCII, before all of this, per line: characters of no width (U+00AD 034F 061C 180E 200B-200F 202A-202E 2060-206F FE00-FE0F FEFF) are taken out, but between two characters of [A-Za-z0-9_-./@%] one mark stays. "
          "Then, one unit for one unit: \u300c\u300d\u300e\u300f and full-width or half-width quotes are quotes, \uff1a\uff1d\uff1b\uff5d are : = ; }, \uff0c\u3001 are a comma, any other Unicode space is a space. \u3002 and \uff08\uff09 stay and end a word, as does anything else not ASCII except the mark and a look-alike letter "
          "(Latin, Greek, Cyrillic, Armenian, full-width, a combining accent). A word is BROKEN, so no key, and nothing on its line is 'unknown', when beside it stands the mark; or one look-alike letter, or several with a key character behind them; or a non-breaking space (U+00A0 2007 202F) and then a word with a digit or a capital after a small letter that has no prefix guess and no : or = after it. "
          "An address is read as typed: a full-width mark or space ends it only when a quote, or when what follows is not ASCII, or a space, or nothing, or when a path has begun; otherwise it stays in and the address is unreadable. Any character that is not ASCII, or a host label starting xn--, is unreadable: a case-insensitive match alone takes U+212A and U+017F for k and s. "
          "HINT ('hint', with 'ask:sk' and 'unknown' and only when name is null): the one provider whose 'spoken' or 'presetSpoken' names stand on the key's line; when that line names none, on the line just above, unless that line has a key of its own, broken or not. Runs of 20+ [A-Za-z0-9_-] are not read for names. "
          "A Latin name is a whole word, any case, neighbours not [a-z0-9_]; one in another script stands anywhere. On a line with a compatibleWord openai's name doesn't count. Two providers: none. On an sk- key only near.ai and keyproviders.json's providers can be hinted; the presets' own keys start otherwise. The line used is not ignored. It is the preselected first answer, never a verdict: nothing is sent, checked or saved before the user confirms. "
          "With a hint, KEY, API_KEY, APIKEY or the provider's own name before the : or = is prose, when the value has no guess or a bare sk-. "
          "With a hint and no other key on the line, its one word of minBareLength+ with a letter and a digit, no guess, and a run of 16+ letters and digits holding a digit (or a uuid), that no assignment claimed and (with a dot) is a dotted key, is 'unknown', if what stands before it, less anything not a letter or digit, ends in key, api_key, apikey, the provider's name or a letter that is not ASCII. "
          "REGION ('region': 'china', with 'ask:region' or a hint with two addresses): the provider's china address stands in the paste as a whole host, or a spoken name of its that is not ASCII stands on the key's line or the one above (as for a hint), and its other address is nowhere in the paste. Only a preselection: the question still comes, after the hint's. "
          "'drawings': each line drawn, 'bar n' = other text n UTF-16 units wide, 'space', or the key; what has no width takes none."),
 "dottedKey": "^(?!eyJ)(?:AQ|[A-Za-z0-9]{8,})\\.(?!eyJ)(?=[A-Za-z0-9_-]*[A-Za-z0-9]{16})[A-Za-z0-9_-]+$",
 "addressShape": "^(https?)://([a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(:[0-9]{1,5})?((?:/[a-z0-9._~-]+)*)/*$",
 "addressSuffixes": ["_API_BASE_URL", "_BASE_URL", "_API_BASE", "_API_ENDPOINT", "_ENDPOINT", "_API_URL"],
 "keySuffixes": ["_API_KEY", "_KEY", "_API_TOKEN", "_TOKEN"],
 "minBareLength": 20, "minNamedLength": 8,
 "prefixes": prefixes, "names": names, "guesses": guesses, "drawings": drawings, "cases": cases,
}
out = json.dumps(doc, indent=1, ensure_ascii=False, sort_keys=False) + "\n"
# What can't be seen, or looks like something else, is written as its number.
out = re.sub("[\u00a0\u00ad\u200b-\u200f\u202a-\u202f\u2060-\u206f\u3000\ufeff\u0430\u043e\u039a\u03bf\u212a\u017f]", lambda m: f"\\u{ord(m[0]):04x}", out)
open(sys.argv[1], "w").write(out)
