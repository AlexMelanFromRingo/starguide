#!/usr/bin/env python3
# Использование: python3 tools/add_strings.py app/src/main/res [strings_feature.xml] < strings.tsv
"""Добавляет/обновляет строки в values/ (en), values-ru/, values-uk/ strings.xml.
Вход: TSV из stdin: key<TAB>en<TAB>ru<TAB>uk; для plurals ключ вида name#one|few|many|other и значения через ' || '."""
import sys, os, re, html
from xml.sax.saxutils import escape
RES = sys.argv[1]
FILE = sys.argv[2] if len(sys.argv) > 2 else "strings.xml"
langs = {"en": "values", "ru": "values-ru", "uk": "values-uk"}
def esc(s):
    s = escape(s)
    s = s.replace("'", "\\'").replace('"', '\\"')
    if s.startswith('@') or s.startswith('?'): s = '\\' + s
    return s
rows = [l.rstrip("\n").split("\t") for l in sys.stdin if l.strip() and not l.startswith("#")]
for i, (lang, d) in enumerate(langs.items()):
    path = os.path.join(RES, d, FILE)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    body = open(path, encoding="utf-8").read() if os.path.exists(path) else '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>\n'
    for r in rows:
        key, vals = r[0], r[1:]
        if len(vals) != 3: raise SystemExit(f"bad row {r}")
        v = vals[i]
        if "#" in key:
            name, qs = key.split("#"); qs = qs.split("|"); parts = v.split(" || ")
            if len(parts) != len(qs): raise SystemExit(f"plural mismatch {key} {lang}")
            items = "".join(f'\n        <item quantity="{q}">{esc(p)}</item>' for q, p in zip(qs, parts))
            elem = f'    <plurals name="{name}">{items}\n    </plurals>'
            pat = re.compile(rf'    <plurals name="{re.escape(name)}">.*?</plurals>', re.S)
        else:
            name = key
            elem = f'    <string name="{name}">{esc(v)}</string>'
            pat = re.compile(rf'    <string name="{re.escape(name)}"[^>]*>.*?</string>', re.S)
        if pat.search(body): body = pat.sub(lambda m: elem, body)
        else: body = body.replace("</resources>", elem + "\n</resources>")
    open(path, "w", encoding="utf-8").write(body)
print("ok", len(rows))
