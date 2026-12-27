"""Writes teemoon/Providers/KeyProviderTable.swift from conformance/keyproviders.json. --check fails when it differs."""
import json, pathlib, sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCE = ROOT / "conformance/keyproviders.json"
TARGET = ROOT / "teemoon/Providers/KeyProviderTable.swift"
BODY = {"any": ".any", "alnum": ".alnum", "alnum+digit": ".alnumWithDigit"}
WHY = {"admin": ".admin", "no_chat_api": ".noChatAPI", "not_ai": ".notAI", "account": ".account",
       "needs_workspace_address": ".needsWorkspaceAddress", "organization": ".organization"}

SERVICE = {"near.ai": ".nearAI", "openrouter": ".openRouter", "grok": ".grok", "fireworks": ".fireworks",
           "nvidia": ".nvidia"}


def q(s):
    assert '"' not in s and "\\" not in s, s
    return f'"{s}"'


def prefix(p):
    return f'.init({q(p["prefix"])}, {BODY[p["body"]]})'


def swift(doc):
    out = ["//", "//  KeyProviderTable.swift", "//  teemoon", "//",
           "//  Written by tools/keypaste/providers.py from conformance/keyproviders.json (a source per entry). Never edit by hand.",
           "//", "", "enum KeyProviderTable {", "",
           "    /// In a key that starts sk- and nothing more certain: OpenAI's.",
           f'    static let openAIMarker = {q(doc["openAIMarker"])}', "", "    static let servers: [KeyServer] = ["]
    for p in doc["providers"]:
        addresses = ", ".join(f'.init(region: {q(a["region"]) if a["region"] else "nil"}, base: {q(a["base"])})' for a in p["addresses"])
        out.append(f'        KeyServer(label: {q(p["label"])}, names: [{", ".join(map(q, p["names"]))}],')
        out.append(f'                  spoken: [{", ".join(map(q, p["spoken"]))}],')
        if p["prefixes"]:
            out.append(f'                  prefixes: [{", ".join(map(prefix, p["prefixes"]))}],')
        more = (", messages: true" if p["wire"] == "anthropic" else "") + (", onlyItsPrefixes: true" if p.get("onlyItsPrefixes") else "")
        out.append(f'                  addresses: [{addresses}]{more}),')
    out += ["    ]", "", "    static let neverChat: [NeverChatKey] = ["]
    for n in doc["never_a_chat_key"]:
        out.append(f'        NeverChatKey(prefix: {prefix(n)}, label: {q(n["label"])}, why: {WHY[n["why"]]}),')
    out += ["    ]", "", "    /// How people write the presets' names, lower case. For a hint only (KeyHint).",
            "    static let presetSpoken: [(service: KeyService, spoken: [String])] = ["]
    out += [f'        ({SERVICE[p["service"]]}, [{", ".join(map(q, p["spoken"]))}]),' for p in doc["presetSpoken"]]
    out += ["    ]", "", "    /// On a line with one of these, openai's name says what the server speaks, not whose key it is.",
            f'    static let compatibleWords = [{", ".join(map(q, doc["compatibleWords"]))}]']
    return "\n".join(out + ["}", ""])


text = swift(json.loads(SOURCE.read_text()))
if "--check" in sys.argv:
    sys.exit(0 if TARGET.read_text() == text else f"{TARGET.name} is not what {SOURCE.name} says: run {sys.argv[0]}")
TARGET.write_text(text)
