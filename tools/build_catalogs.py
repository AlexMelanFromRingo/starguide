#!/usr/bin/env python3
"""Собирает каталоги приложения из данных d3-celestial (BSD-3, Olaf Frohn) и наших русских таблиц.

Вход:  tools/cache/*.json (скачиваются автоматически), tools/messier_ru.tsv, tools/dso_extra.tsv
Выход: core/src/main/resources/catalog/{stars,constellations,constellation_lines,dso}.tsv

Запуск: python3 tools/build_catalogs.py
"""
import csv
import json
import math
import os
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(ROOT, "tools", "cache")
OUT = os.path.join(ROOT, "core", "src", "main", "resources", "catalog")
BASE = "https://raw.githubusercontent.com/ofrohn/d3-celestial/master/data/"
FILES = ["stars.6.json", "stars.8.json", "starnames.json", "constellations.json", "constellations.lines.json", "messier.json", "dsos.14.json"]

GREEK = {"α": "alf", "β": "bet"}  # только для справки; в обозначениях оставляем греческие буквы

TYPE_MAP = {
    "s": "GALAXY", "e": "GALAXY", "i": "GALAXY", "g": "GALAXY", "s0": "GALAXY", "sd": "GALAXY", "gx": "GALAXY",
    "gc": "GLOBULAR", "oc": "OPEN_CLUSTER", "pn": "PLANETARY", "snr": "SUPERNOVA_REMNANT",
    "rn": "NEBULA", "en": "NEBULA", "bn": "NEBULA", "sfr": "NEBULA", "dn": "NEBULA", "hii": "NEBULA", "neb": "NEBULA",
    "ds": "DOUBLE_STAR", "as": "ASTERISM", "pos": "STAR_CLOUD", "cl": "OPEN_CLUSTER", "c+n": "OPEN_CLUSTER",
}
TYPES = {"GALAXY", "GLOBULAR", "OPEN_CLUSTER", "NEBULA", "PLANETARY", "SUPERNOVA_REMNANT", "DOUBLE_STAR", "ASTERISM", "MILKY_WAY", "STAR_CLOUD"}
TYPE_RU = {"GALAXY": "галактика", "GLOBULAR": "шаровое скопление", "OPEN_CLUSTER": "рассеянное скопление", "NEBULA": "туманность",
           "PLANETARY": "планетарная туманность", "SUPERNOVA_REMNANT": "остаток сверхновой", "DOUBLE_STAR": "двойная звезда",
           "ASTERISM": "астеризм", "MILKY_WAY": "Млечный Путь", "STAR_CLOUD": "звёздное облако"}
MESSIER_TYPE_OVERRIDE = {"M40": "DOUBLE_STAR", "M73": "ASTERISM", "M24": "STAR_CLOUD"}


def fetch(name):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        print("скачиваю", name, file=sys.stderr)
        urllib.request.urlretrieve(BASE + name, path)
    with open(path, encoding="utf-8") as fh:
        return json.load(fh)


def ra360(ra):
    return ra % 360.0


def fmt(x, nd=4):
    return "" if x is None else f"{x:.{nd}f}"


def unit(ra, dec):
    a, d = math.radians(ra), math.radians(dec)
    return (math.cos(d) * math.cos(a), math.cos(d) * math.sin(a), math.sin(d))


def sep(a, b):
    dot = sum(x * y for x, y in zip(a, b))
    return math.degrees(math.acos(max(-1.0, min(1.0, dot))))


def parse_dim(dim):
    if not dim:
        return None, None
    parts = str(dim).lower().replace("×", "x").split("x")
    try:
        vals = [float(p) for p in parts if p.strip()]
    except ValueError:
        return None, None
    if not vals:
        return None, None
    return (vals[0], vals[1] if len(vals) > 1 else vals[0])


def read_tsv(path):
    if not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as fh:
        rows = [r for r in csv.reader(fh, delimiter="\t") if r and not r[0].startswith("#")]
    return rows[1:] if rows and rows[0][0] == "id" else rows


def clean(s):
    return (s or "").replace("\t", " ").replace("\n", " ").replace(" ", " ").strip()


def build_stars():
    stars = fetch("stars.6.json")["features"]
    names = fetch("starnames.json")
    out = []
    for f in stars:
        hip = int(f["id"])
        ra, dec = f["geometry"]["coordinates"]
        p = f["properties"]
        mag = float(p["mag"])
        try:
            bv = float(p.get("bv")) if p.get("bv") not in (None, "") else None
        except ValueError:
            bv = None
        n = names.get(str(hip), {})
        con = n.get("c", "")
        desig = ""
        if n.get("bayer"):
            desig = f"{n['bayer']} {con}"
        elif n.get("flam"):
            desig = f"{n['flam']} {con}"
        latin = clean(n.get("name"))
        ru = clean(n.get("ru"))
        out.append((hip, ra360(ra), dec, mag, bv, con, clean(desig), latin, ru))
    out.sort(key=lambda r: r[3])
    return out


def build_constellations(stars):
    """Возвращает (созвездия, полилинии, добавленные звёзды). Вершины, которых нет среди звёзд до 6m
    (переменные вроде Миры), добираются из stars.8.json и добавляются в каталог звёзд."""
    cons = fetch("constellations.json")["features"]
    have = {s[0] for s in stars}
    extra_pool = None
    lines = fetch("constellations.lines.json")["features"]
    vec = [(s[0], unit(s[1], s[2]), s[3]) for s in stars]
    # грубая сетка для поиска ближайшей звезды
    grid = {}
    for hip, v, mag in vec:
        key = (int((math.degrees(math.atan2(v[1], v[0])) % 360) // 5), int((math.degrees(math.asin(v[2])) + 90) // 5))
        grid.setdefault(key, []).append((hip, v, mag))

    def nearest(ra, dec):
        u = unit(ra, dec)
        k0 = (int((ra % 360) // 5), int((dec + 90) // 5))
        best = None
        for di in (-1, 0, 1):
            for dj in (-1, 0, 1):
                for hip, v, mag in grid.get(((k0[0] + di) % 72, k0[1] + dj), []):
                    s = sep(u, v)
                    if best is None or s < best[0] - 1e-6 or (abs(s - best[0]) < 1e-6 and mag < best[2]):
                        best = (s, hip, mag)
        return best

    meta = {}
    for f in cons:
        cid = f["id"]
        p = f["properties"]
        ra, dec = f["geometry"]["coordinates"]
        if cid in meta:
            continue  # Serpens: две части — подпись берём у первой
        meta[cid] = (cid, clean(p["name"]), clean(p.get("ru") or p["name"]), ra360(ra), dec)
    polylines = {}
    added = []
    worst = 0.0
    for f in lines:
        cid = f["id"]
        for line in f["geometry"]["coordinates"]:
            hips = []
            for ra, dec in line:
                s, hip, _ = nearest(ra, dec)
                if s > 0.3:
                    if extra_pool is None:
                        extra_pool = fetch("stars.8.json")["features"]
                    u = unit(ra, dec)
                    cand = min(extra_pool, key=lambda f: sep(u, unit(*f["geometry"]["coordinates"])))
                    s = sep(u, unit(*cand["geometry"]["coordinates"]))
                    if s > 0.3:
                        raise SystemExit(f"{cid}: вершина ({ra},{dec}) не найдена (ближайшая {s:.2f}°)")
                    hip = int(cand["id"])
                    if hip not in have:
                        names = fetch("starnames.json").get(str(hip), {})
                        cra, cdec = cand["geometry"]["coordinates"]
                        con = names.get("c", cid)
                        desig = f"{names['bayer']} {con}" if names.get("bayer") else ""
                        bv = cand["properties"].get("bv")
                        added.append((hip, ra360(cra), cdec, min(float(cand["properties"]["mag"]), 6.0), float(bv) if bv not in (None, "") else None,
                                      con, clean(desig), clean(names.get("name")), clean(names.get("ru"))))
                        have.add(hip)
                        print(f"добавлена звезда-вершина HIP {hip} ({clean(names.get('ru')) or desig}) для {cid}", file=sys.stderr)
                worst = max(worst, s)
                if not hips or hips[-1] != hip:
                    hips.append(hip)
            if len(hips) >= 2:
                polylines.setdefault(cid, []).append(hips)
    print(f"созвездий {len(meta)}, линий {sum(len(v) for v in polylines.values())}, худшее совпадение вершины {worst:.3f}°", file=sys.stderr)
    return [meta[k] for k in sorted(meta)], polylines, added


def build_dsos():
    messier = fetch("messier.json")["features"]
    big = {f["id"]: f for f in fetch("dsos.14.json")["features"]}
    ru = {r[0]: r for r in read_tsv(os.path.join(ROOT, "tools", "messier_ru.tsv"))}
    out = []
    for f in messier:
        mid = f["id"]
        p = f["properties"]
        ra, dec = f["geometry"]["coordinates"]
        typ = MESSIER_TYPE_OVERRIDE.get(mid) or TYPE_MAP.get(p["type"], "NEBULA")
        maj, mn = parse_dim(p.get("dim"))
        try:
            mag = float(p["mag"]) if p.get("mag") not in (None, "") else None
        except ValueError:
            mag = None
        alt_ids = []
        if p.get("desig"):
            alt_ids.append(p["desig"].replace(" ", ""))
        r = ru.get(mid)
        name_ru = clean(r[1]) if r and len(r) > 1 and r[1] else f"{mid} — {TYPE_RU[typ]}"
        con = clean(r[2]) if r and len(r) > 2 else ""
        diff = int(r[3]) if r and len(r) > 3 and r[3].strip().isdigit() else 2
        desc = clean(r[4]) if r and len(r) > 4 else ""
        num = int(mid[1:])
        out.append((mid, ";".join(alt_ids), name_ru, typ, ra360(ra), dec, mag, maj, mn, con, diff, num, desc))
    seen = {o[0] for o in out}
    for r in read_tsv(os.path.join(ROOT, "tools", "dso_extra.tsv")):
        r = r + [""] * (12 - len(r))
        oid, src, name_ru, typ, ra, dec, mag, maj, mn, con, diff, desc = [clean(x) for x in r[:12]]
        if oid in seen:
            raise SystemExit(f"повтор id {oid}")
        s = big.get(src) if src else None
        if src and s is None:
            raise SystemExit(f"{oid}: источник {src} не найден в dsos.14.json")
        sp = s["properties"] if s else {}
        if not ra and s:
            ra, dec = s["geometry"]["coordinates"]
        if not mag and sp.get("mag") not in (None, ""):
            mag = sp.get("mag")
        if not maj and sp.get("dim"):
            maj, mn = parse_dim(sp.get("dim"))
        if not typ:
            typ = TYPE_MAP.get(sp.get("type", ""), "NEBULA")
        if typ not in TYPES:
            raise SystemExit(f"{oid}: неизвестный тип {typ}")
        to_f = lambda x: float(x) if x not in (None, "") else None
        alt_ids = [src.replace(" ", "")] if src and src.replace(" ", "") != oid else []
        out.append((oid, ";".join(alt_ids), name_ru, typ, ra360(float(ra)), float(dec), to_f(mag), to_f(maj), to_f(mn) or to_f(maj),
                    con, int(diff or 2), None, desc))
        seen.add(oid)
    return out


def write(name, header, rows):
    os.makedirs(OUT, exist_ok=True)
    with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="") as fh:
        fh.write("\t".join(header) + "\n")
        for r in rows:
            fh.write("\t".join("" if x is None else (fmt(x) if isinstance(x, float) else str(x)) for x in r) + "\n")


def main():
    stars = build_stars()
    cons, polylines, added = build_constellations(stars)
    stars = sorted(stars + added, key=lambda r: r[3])
    write("stars.tsv", ["hip", "ra", "dec", "mag", "bv", "con", "designation", "latin", "ru"], stars)
    write("constellations.tsv", ["abbr", "latin", "ru", "labelRa", "labelDec"], cons)
    write("constellation_lines.tsv", ["abbr", "hips"],
          [(k, ",".join(str(h) for h in line)) for k in sorted(polylines) for line in polylines[k]])
    dsos = build_dsos()
    write("dso.tsv", ["id", "altIds", "ru", "type", "ra", "dec", "mag", "maj", "min", "con", "difficulty", "messier", "description"], dsos)
    print(f"звёзд {len(stars)}, DSO {len(dsos)}", file=sys.stderr)


if __name__ == "__main__":
    main()
