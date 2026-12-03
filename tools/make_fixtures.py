#!/usr/bin/env python3
"""Эталонные положения и моменты для тестов core (независимая проверка через Skyfield).

Запуск:  python3 -m venv tools/.venv && tools/.venv/bin/pip install -r tools/requirements.txt
         tools/.venv/bin/python tools/make_fixtures.py
Пишет JSON в core/src/test/resources/fixtures/.
"""
import json
import os
from datetime import datetime, timedelta, timezone

from skyfield import almanac
from skyfield.api import Loader, Star, wgs84

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "core", "src", "test", "resources", "fixtures")
load = Loader(os.path.join(ROOT, "tools", "cache"))
ts = load.timescale()
eph = load("de421.bsp")
earth = eph["earth"]

PLACES = {
    "kyiv": (50.45, 30.52, 180.0),
    "murmansk": (68.97, 33.08, 50.0),
    "sydney": (-33.87, 151.21, 40.0),
    "quito": (-0.18, -78.47, 2850.0),
    "reykjavik": (64.15, -21.94, 30.0),
    "losangeles": (34.05, -118.24, 90.0),
}
MOMENTS = [
    "2026-12-14T20:00:00Z", "2026-12-15T02:30:00Z", "2027-01-20T18:00:00Z", "2027-03-28T23:00:00Z",
    "2027-06-21T22:00:00Z", "2027-08-12T23:30:00Z", "2027-10-05T04:00:00Z", "2026-12-03T12:00:00Z",
]
BODIES = {
    "SUN": "sun", "MOON": "moon", "MERCURY": "mercury", "VENUS": "venus", "MARS": "mars",
    "JUPITER": "jupiter barycenter", "SATURN": "saturn barycenter", "URANUS": "uranus barycenter",
    "NEPTUNE": "neptune barycenter",
}
# HIP, RA J2000 (град), Dec J2000 (град) — те же значения, что в каталоге приложения (d3-celestial)
STARS = {}


def load_stars():
    path = os.path.join(ROOT, "tools", "cache", "stars.6.json")
    if not os.path.exists(path):
        import urllib.request
        os.makedirs(os.path.dirname(path), exist_ok=True)
        urllib.request.urlretrieve("https://raw.githubusercontent.com/ofrohn/d3-celestial/master/data/stars.6.json", path)
    data = json.load(open(path))
    want = {32349: "Сириус", 91262: "Вега", 11767: "Полярная", 30438: "Канопус", 24436: "Ригель",
            27989: "Бетельгейзе", 21421: "Альдебаран", 80763: "Антарес", 65474: "Спика", 69673: "Арктур",
            24608: "Капелла", 37279: "Процион", 97649: "Альтаир", 102098: "Денеб", 113368: "Фомальгаут",
            49669: "Регул", 71683: "Альфа Центавра", 7588: "Ахернар", 60718: "Акрукс", 3179: "Шедар"}
    for f in data["features"]:
        hip = f["id"]
        if hip in want:
            ra, dec = f["geometry"]["coordinates"]
            STARS[hip] = (ra % 360.0, dec, want[hip])
    assert len(STARS) == len(want), f"нашлось {len(STARS)} звёзд"


def iso(t):
    return t.utc_datetime().strftime("%Y-%m-%dT%H:%M:%SZ")


def positions():
    rows = []
    for pname, (lat, lon, h) in PLACES.items():
        topo = earth + wgs84.latlon(lat, lon, elevation_m=h)
        for m in MOMENTS:
            t = ts.from_datetime(datetime.fromisoformat(m.replace("Z", "+00:00")))
            obs = topo.at(t)
            def altaz(target):
                app = obs.observe(target).apparent()
                alt, az, _ = app.altaz(temperature_C=10.0, pressure_mbar=1010.0)
                alt0, az0, _ = app.altaz()
                return alt.degrees, az.degrees, alt0.degrees
            for key, name in BODIES.items():
                a, z, a0 = altaz(eph[name])
                rows.append({"place": pname, "time": m, "kind": "body", "id": key, "alt": a, "az": z, "altGeom": a0})
            for hip, (ra, dec, _) in STARS.items():
                a, z, a0 = altaz(Star(ra_hours=ra / 15.0, dec_degrees=dec))
                rows.append({"place": pname, "time": m, "kind": "star", "id": hip, "ra": ra, "dec": dec, "alt": a, "az": z, "altGeom": a0})
    return {"places": {k: {"lat": v[0], "lon": v[1], "h": v[2]} for k, v in PLACES.items()}, "rows": rows}


def twilight():
    out = []
    for pname in ("kyiv", "sydney", "losangeles", "quito"):
        lat, lon, h = PLACES[pname]
        topo = wgs84.latlon(lat, lon, elevation_m=h)
        t0 = ts.utc(2026, 12, 1)
        t1 = ts.utc(2027, 1, 15)
        f = almanac.dark_twilight_day(eph, topo)
        times, events = almanac.find_discrete(t0, t1, f)
        prev = None
        for t, e in zip(times, events):
            if prev is not None:
                # переход между уровнями: 0 ночь, 1 астр., 2 навиг., 3 гражд., 4 день
                if prev == 1 and e == 0:
                    out.append({"place": pname, "event": "astroDusk", "time": iso(t)})
                if prev == 0 and e == 1:
                    out.append({"place": pname, "event": "astroDawn", "time": iso(t)})
                if prev == 2 and e == 1:
                    out.append({"place": pname, "event": "nauticalDusk", "time": iso(t)})
                if prev == 1 and e == 2:
                    out.append({"place": pname, "event": "nauticalDawn", "time": iso(t)})
            prev = e
        st, ev = almanac.find_discrete(t0, t1, almanac.sunrise_sunset(eph, topo))
        for t, e in zip(st, ev):
            out.append({"place": pname, "event": "sunrise" if e else "sunset", "time": iso(t)})
    return out


def moon_phases():
    t0 = ts.utc(2026, 11, 25)
    t1 = ts.utc(2027, 2, 5)
    times, phases = almanac.find_discrete(t0, t1, almanac.moon_phases(eph))
    return [{"quarter": int(p), "time": iso(t)} for t, p in zip(times, phases)]


def main():
    os.makedirs(OUT, exist_ok=True)
    load_stars()
    for name, data in (("sky_positions.json", positions()), ("twilight.json", twilight()), ("moon_phases.json", moon_phases())):
        with open(os.path.join(OUT, name), "w") as fh:
            json.dump(data, fh, ensure_ascii=False, indent=0)
        print("written", name)


if __name__ == "__main__":
    main()
