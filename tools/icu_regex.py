#!/usr/bin/env python3
"""What ICU makes of a regular expression. Android's java.util.regex is ICU; the JVM the unit tests run on has an engine of its own.

A pattern the JVM takes and ICU refuses throws PatternSyntaxException on every phone and in no JVM test: on 2026-12-23 an unescaped `}`
ended the app at its first near.ai check. AppPatternsOnIcuTest hands this script every pattern of the app.

    echo '[{"pattern": "^a}$"}]' | tools/icu_regex.py        →  {"icu": "74.2", "results": [{"error": "U_REGEX_RULE_SYNTAX near index 3"}]}

In: a JSON list of {"pattern", "flags"}, the flags as java.util.regex.Pattern's numbers. Out: ICU's version and, for each, {} when it
compiles or {"error"}. With "classes": [text, …] beside a pattern, each text is one character class and "members" holds, for each, the
BMP characters it matches as "start-end" ranges in hex, with "unassigned" once for the whole answer: what this ICU's Unicode does not know.

ICU is the C library already on the machine, reached with ctypes: libicui18n on Linux (Ubuntu and GitHub's runners carry it), libicucore
on a Mac. No library, or one that can't be used: exit 3. Standard library only, no network.
"""
import ctypes
import ctypes.util
import glob
import json
import re
import sys

NO_ICU = 3
# java.util.regex.Pattern's flag → ICU's. Android's Pattern hands ICU the same five and refuses CANON_EQ; UNICODE_CASE (64) is always on there.
FLAGS = {1: 1, 2: 2, 4: 4, 8: 8, 16: 16, 32: 32, 64: 0}


class ParseError(ctypes.Structure):
    _fields_ = [("line", ctypes.c_int32), ("offset", ctypes.c_int32), ("before", ctypes.c_uint16 * 16), ("after", ctypes.c_uint16 * 16)]


class Icu:
    def __init__(self):
        self.lib = self.uc = self.suffix = None
        names = sorted({n for d in ("/usr/lib/*-linux-gnu", "/lib/*-linux-gnu", "/usr/lib64", "/usr/lib", "/usr/local/lib", "/opt/homebrew/opt/icu4c*/lib")
                        for n in glob.glob(d + "/libicui18n.so.[0-9]*") + glob.glob(d + "/libicui18n.[0-9]*.dylib")}, key=len)
        found = ctypes.util.find_library("icui18n")
        for name in names + ([found] if found else []) + ["/usr/lib/libicucore.dylib"]:
            try:
                lib = ctypes.CDLL(name)
            except OSError:
                continue
            version = re.search(r"(?:so\.|18n\.)(\d+)", name)
            for suffix in (["_" + version.group(1)] if version else []) + [""]:
                if hasattr(lib, "uregex_open" + suffix):
                    self.lib, self.suffix = lib, suffix
                    return
        raise OSError("no ICU library")

    def call(self, name, result, *args):
        f = getattr(self.lib, name + self.suffix)
        f.restype = result
        return f(*args)

    def version(self):
        v = (ctypes.c_uint8 * 4)()
        self.call("u_getVersion", None, v)
        return f"{v[0]}.{v[1]}"

    def compile(self, pattern, flags):
        """(regex, None) or (None, why)."""
        icu = 0
        for bit, to in FLAGS.items():
            if flags & bit:
                icu |= to
        if flags & ~sum(FLAGS):
            return None, f"flags {flags}: not Android's"
        text = pattern.encode("utf-16-le", "surrogatepass")
        status, where = ctypes.c_int32(0), ParseError()
        regex = self.call("uregex_open", ctypes.c_void_p, text + b"\0\0", ctypes.c_int32(len(text) // 2), ctypes.c_uint32(icu), ctypes.byref(where), ctypes.byref(status))
        if status.value > 0:
            return None, f"{self.call('u_errorName', ctypes.c_char_p, status).decode()} near index {where.offset}"
        return regex, None

    def members(self, char_class, flags):
        """The BMP characters one class matches, as hex ranges."""
        regex, why = self.compile(char_class, flags)
        if regex is None:
            raise ValueError(f"{char_class}: {why}")
        regex = ctypes.c_void_p(regex)
        points = [c for c in range(0x10000) if not 0xD800 <= c < 0xE000]
        text = "".join(map(chr, points)).encode("utf-16-le")
        status = ctypes.c_int32(0)
        self.call("uregex_setText", None, regex, text, ctypes.c_int32(len(points)), ctypes.byref(status))
        ranges = []
        while self.call("uregex_findNext", ctypes.c_int8, regex, ctypes.byref(status)):
            at = points[self.call("uregex_start", ctypes.c_int32, regex, ctypes.c_int32(0), ctypes.byref(status))]
            if ranges and ranges[-1][1] == at - 1:
                ranges[-1][1] = at
            else:
                ranges.append([at, at])
        self.call("uregex_close", None, regex)
        if status.value > 0:
            raise ValueError(f"{char_class}: ICU error {status.value}")
        return [f"{a:x}-{b:x}" for a, b in ranges]


def main():
    try:
        icu = Icu()
    except OSError as e:
        print(f"icu_regex: {e}", file=sys.stderr)
        return NO_ICU
    results, seen = [], {}
    for ask in json.load(sys.stdin):
        flags = ask.get("flags", 0)
        regex, why = icu.compile(ask["pattern"], flags)
        result = {"error": why} if why else {}
        if regex:
            icu.call("uregex_close", None, ctypes.c_void_p(regex))
            classes = ask.get("classes")
            if classes is not None:
                for c in classes:
                    if (c, flags) not in seen:
                        seen[c, flags] = icu.members(c, flags)
                result["members"] = [seen[c, flags] for c in classes]
        results.append(result)
    json.dump({"icu": icu.version(), "unassigned": icu.members(r"\p{Cn}", 0), "results": results}, sys.stdout)
    return 0


if __name__ == "__main__":
    sys.exit(main())
