#!/usr/bin/env python3
"""Regenerate PersianTables.java from the official Cilla demo's persian_tables.js.

Source tables originate from normalize_fa.py (mehdi-hf). Usage:
  curl -sL https://huggingface.co/spaces/mehdi-hf/cilla-mini-demo/resolve/main/web/persian_tables.js -o /tmp/persian_tables.js
  python3 tools/gen_persian_tables.py /tmp/persian_tables.js
"""
import json, re, sys
from pathlib import Path

def get(src, name):
    m = re.search(rf"export const {name} = (.+?);\n", src, re.S)
    if not m: raise SystemExit(f"missing {name}")
    return m.group(1)

def jsval(s):
    s = re.sub(r"([{,]\s*)([0-9]+)\s*:", r'\1"\2":', s)  # numeric keys (FRACTION_UNITS)
    return json.loads(s)

def esc(s):
    return "".join(f"\\u{ord(c):04x}" if ord(c) > 127 else c for c in str(s))

def jstr(s):
    # single-backslash unicode escapes: Java compiler decodes \uXXXX in string literals
    return '"' + esc(s).replace("\\", "\\\\").replace('\\\\u', '\\u').replace('"', '\\"') + '"'

def strarray(name, arr):
    return f"    public static final String[] {name} = {{{', '.join(jstr(x) for x in arr)}}};"

def strmap(name, m):
    items = ", ".join(f"{jstr(k)}, {jstr(v)}" for k, v in m.items())
    return f"    public static final java.util.Map<String,String> {name} = mapOf({items});"

def main():
    src_path = sys.argv[1] if len(sys.argv) > 1 else "/tmp/persian_tables.js"
    src = Path(src_path).read_text(encoding="utf-8")
    PERSIAN_LETTERS = jsval(get(src, "PERSIAN_LETTERS")); KEPT = jsval(get(src, "KEPT_PUNCT"))
    CHAR_MAP = jsval(get(src, "CHAR_MAP")); DIGIT_MAP = jsval(get(src, "DIGIT_MAP")); PUNCT_MAP = jsval(get(src, "PUNCT_MAP"))
    ONES = jsval(get(src, "ONES")); TEENS = jsval(get(src, "TEENS")); TENS = jsval(get(src, "TENS")); HUNDREDS = jsval(get(src, "HUNDREDS"))
    SCALES = jsval(get(src, "SCALES")); FRAC = jsval(get(src, "FRACTION_UNITS")); JOIN = jsval(get(src, "JOIN")); MAXD = jsval(get(src, "MAX_NUMBER_DIGITS"))
    scales_java = ", ".join("{" + (str(v) + "L" if v >= 1000000 else str(v)) + ", " + jstr(n) + "}" for v, n in SCALES)
    out = [
        "package app.sila.tts.persian;",
        "/** Generated from the official Cilla demo persian_tables.js (mehdi-hf/cilla-mini-demo).",
        " *  Regenerate: python3 tools/gen_persian_tables.py  (tables originate from normalize_fa.py). */",
        "final class PersianTables {",
        f"    public static final String PERSIAN_LETTERS = {jstr(PERSIAN_LETTERS)};",
        f"    public static final String KEPT_PUNCT = {jstr(KEPT)};",
        "    private static java.util.Map<String,String> mapOf(String... kv){ java.util.Map<String,String> m=new java.util.LinkedHashMap<>(); for(int i=0;i<kv.length;i+=2) m.put(kv[i],kv[i+1]); return java.util.Collections.unmodifiableMap(m); }",
        strmap("CHAR_MAP", CHAR_MAP), strmap("DIGIT_MAP", DIGIT_MAP), strmap("PUNCT_MAP", PUNCT_MAP),
        strarray("ONES", ONES), strarray("TEENS", TEENS), strarray("TENS", TENS), strarray("HUNDREDS", HUNDREDS),
        f"    public static final Object[][] SCALES = {{{scales_java}}};",
        f"    public static final String[] FRACTION_UNITS = {{null, {', '.join(jstr(FRAC[str(i)]) for i in (1, 2, 3))}}};",
        f"    public static final String JOIN = {jstr(JOIN)};",
        f"    public static final int MAX_NUMBER_DIGITS = {MAXD};",
        "    private PersianTables(){}",
        "}",
    ]
    dest = Path("app/src/main/java/app/sila/tts/persian/PersianTables.java")
    dest.write_text("\n".join(out) + "\n", encoding="utf-8")
    print(f"wrote {dest}")

if __name__ == "__main__":
    main()
