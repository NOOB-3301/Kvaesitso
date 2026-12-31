#!/usr/bin/env python3
"""Packs the old app's translations into one small file per language: name, NUL, text, NUL.
Plurals become `name#one`, `name#other` and so on; string arrays `name#0`, `name#1`."""
import pathlib, re, sys
import xml.etree.ElementTree as ET

src, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
extra = pathlib.Path(sys.argv[3])


def plain(e):
    s = "".join(e.itertext()).strip()
    if len(s) > 1 and s[0] == s[-1] == '"':
        s = s[1:-1]
    else:
        s = re.sub(r"\s+", " ", s)
    s = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m[1], 16)), s)
    return re.sub(r"\\(.)", lambda m: {"n": "\n", "t": "\t"}.get(m[1], m[1]), s)


out.mkdir(parents=True, exist_ok=True)
for d in sorted(src.glob("values*")):
    rows = {}
    for f in sorted(d.glob("*.xml")):
        for e in ET.parse(f).getroot():
            name = e.get("name")
            if e.tag == "string":
                rows[name] = plain(e)
            elif e.tag == "plurals":
                rows.update({f"{name}#{i.get('quantity')}": plain(i) for i in e})
            elif e.tag == "string-array":
                rows.update({f"{name}#{n}": plain(i) for n, i in enumerate(e)})
    lang = d.name[7:].replace("-r", "-") or "en"
    if (extra / lang).exists():
        rows.update(l.split("=", 1) for l in (extra / lang).read_text("utf-8").splitlines() if "=" in l)
    if rows:
        (out / lang).write_text("".join(f"{k}\0{v}\0" for k, v in rows.items()), "utf-8")
