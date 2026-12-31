#!/usr/bin/env python3
"""Fails when the Blood code names a text or drawable that does not exist."""
import pathlib, re, sys
root = pathlib.Path(__file__).resolve().parent.parent
code = "\n".join(f.read_text("utf-8") for f in (root / "app").glob("*.blood"))
code = re.sub(r'(?ms)^test ".*?^}', "", code)
texts = set(re.findall(r'<(?:string|plurals|string-array) name="([^"]+)"', "".join(f.read_text("utf-8") for f in (root / "../core/i18n/src/main/res/values").glob("*.xml"))))
texts |= {l.split("=", 1)[0] for l in (root / "shell/assets/strings-extra/en").read_text("utf-8").splitlines()}
icons = {f.stem for f in (root / "shell/res").glob("drawable*/*")}
used = set(re.findall(r'\bq\.tf?\("([^"$]+)"', code))
bad = sorted(n for n in used if n.split("#")[0] not in texts)
# Every literal that looks like one of the Material icon names.
bad += sorted(n for n in set(re.findall(r'"([a-z0-9_]+_(?:20|24|48)px(?:_filled)?)"', code)) if n not in icons)
sys.exit("missing: " + ", ".join(bad) if bad else 0)
