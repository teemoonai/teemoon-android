import json, re, sys
doc = json.load(open(sys.argv[1]))
TABLE = [(p["prefix"], p["guess"]) for p in doc["prefixes"]]
NAMES = doc["names"]; MINB = doc["minBareLength"]; MINN = doc["minNamedLength"]
def guess(v):
    v = v.strip(" \t\r\n")
    for p, g in TABLE:
        if v.startswith(p): return g
    return None
definite = lambda g: g is not None and not g.startswith("ask:")
ASSIGN = re.compile(r"""(?<![A-Za-z0-9_-])["']?([A-Za-z_][A-Za-z0-9_]*)["']?[ \t]*[:=][ \t]*["']?([A-Za-z0-9_-]+)""")
RUN = re.compile(r"[A-Za-z0-9_-]+")
def looksvar(n): return "_" in n or (len(n) >= 2 and n == n.upper() and any(c.isalpha() for c in n))
def agree(named, g):
    if g is None or g == named: return (named, None)
    if g == "ask:sk" and named == "near.ai": return (named, None)
    if g == "ask:brave" and named in ("brave-answers", "brave-search"): return (named, None)
    return ("mismatch", g)
def rows(line):
    located, claimed = [], []
    hit = lambda a, b: any(a < e and s < b for s, e in claimed)
    for m in ASSIGN.finditer(line):
        if hit(m.start(), m.end()): continue
        name, value = m.group(1), m.group(2)
        meaning = NAMES.get(name.upper())
        if meaning is None and not looksvar(name): continue
        i = m.end(2)
        while i < len(line) and line[i] not in "\"',;}" and not line[i].isspace(): i += 1
        claimed.append((m.start(), i))
        if len(value) < MINN: continue
        g = guess(value)
        if meaning is None:
            if definite(g): located.append((m.start(), (value, name, g, None)))
        elif meaning == "ask:brave":
            if g is None or g == "ask:brave": located.append((m.start(), (value, name, "ask:brave", None)))
            else: located.append((m.start(), (value, name, "mismatch", g)))
        else:
            v, l = agree(meaning, g); located.append((m.start(), (value, name, v, l)))
    for m in RUN.finditer(line):
        if hit(m.start(), m.end()): continue
        t = m.group(0); g = guess(t)
        if len(t) >= MINB and g: located.append((m.start(), (t, None, g, None)))
    if not located:
        t = line.strip(" \t")
        while t and t[-1] in ";,": t = t[:-1]
        t = t.strip("\"'")
        if len(t) >= MINB and re.fullmatch(r"[A-Za-z0-9_-]+", t) and re.search("[A-Za-z]", t) and re.search("[0-9]", t) and guess(t) is None:
            return [(t, None, "unknown", None)]
    return [r for _, r in sorted(located, key=lambda x: x[0])]
SMART = {"\u201c": '"', "\u201d": '"', "\u201e": '"', "\u2018": "'", "\u2019": "'", "\u201a": "'"}
def parse(text):
    for a, b in SMART.items(): text = text.replace(a, b)
    found, seen, ign = [], set(), 0
    for line in re.split(r"\r\n|[\n\r\x0b\x0c\x85  ]", text):
        rs = rows(line)
        if not rs:
            if any(c.isalnum() for c in line): ign += 1
            continue
        for r in rs:
            if r[0] not in seen: seen.add(r[0]); found.append(r)
    return found, ign
ok = True
for g in doc["guesses"]:
    if guess(g["value"]) != g["guess"]: ok = False; print("GUESS", g)
for c in doc["cases"]:
    f, ign = parse(c["input"])
    exp = [(r["key"], r["name"], r["verdict"], r.get("looksLike")) for r in c["found"]]
    if f != exp or ign != c["ignoredLines"]:
        ok = False; print("FAIL", c["note"]); print(" got", f, ign); print(" exp", exp, c["ignoredLines"])
print("ALL OK" if ok else "MISMATCH")
