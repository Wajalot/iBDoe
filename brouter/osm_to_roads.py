#!/usr/bin/env python3
"""Convierte un JSON de Overpass (way[highway] ... out geom;) al formato compacto RDS1 que lee la app (NavMap.Roads).

Uso: python3 -I osm_to_roads.py brouter/osm/granada-roads.json app/.../res/raw/roads_granada.bin
Formato: "RDS2", u32 nº de vías; por vía: u8 clase (0 principal, 1 secundaria/terciaria, 2 residencial, 3 servicio/peatonal),
u16 nº de puntos, i32 lat*1e6, i32 lon*1e6 del primero y (i16 dlat, i16 dlon) del resto, u8 longitud del nombre + nombre UTF-8 (0 = sin nombre).
(RDS1 = lo mismo sin nombres.) Datos © OpenStreetMap contributors (ODbL).
Consulta usada: way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|pedestrian|*_link)$"](bbox);out geom;
"""
import json, struct, sys

CLS = {"motorway": 0, "trunk": 0, "primary": 0, "motorway_link": 0, "trunk_link": 0, "primary_link": 0,
       "secondary": 1, "tertiary": 1, "secondary_link": 1, "tertiary_link": 1,
       "residential": 2, "unclassified": 2, "living_street": 2, "service": 3, "pedestrian": 3}

def main(src, dst):
    ways = [e for e in json.load(open(src))["elements"] if e["type"] == "way" and "geometry" in e]
    body, n = bytearray(), 0
    for w in ways:
        c = CLS.get(w["tags"].get("highway"))
        g = w["geometry"]
        if c is None or len(g) < 2:
            continue
        la = [round(p["lat"] * 1e6) for p in g]
        lo = [round(p["lon"] * 1e6) for p in g]
        body += struct.pack("<BH", c, len(g)) + struct.pack("<ii", la[0], lo[0])
        for i in range(1, len(g)):
            body += struct.pack("<hh", la[i] - la[i - 1], lo[i] - lo[i - 1])
        name = w["tags"].get("name", "").encode("utf-8")[:60].decode("utf-8", "ignore").encode("utf-8")
        body += struct.pack("<B", len(name)) + name
        n += 1
    open(dst, "wb").write(b"RDS2" + struct.pack("<I", n) + body)
    print("vías", n, "bytes", len(body) + 8)

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
