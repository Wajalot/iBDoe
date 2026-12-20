#!/usr/bin/env python3
"""Calles por provincias para el servidor de mapas de iBDoe.

Uso: python3 -I empaquetar.py provincias.tsv carpeta-losetas fecha-osm salida
  provincias.tsv  lo que escribe Pbf2Provinces (las losetas de cada provincia)
  carpeta-losetas lo que escribe Pbf2Roads con el extracto de España (r_ti_tj.rds)
  fecha-osm       la del extracto de Geofabrik, AAAA-MM-DD
  salida          queda v1/indice.tsv y v1/calles/<provincia>-<AAMMDD>.zip, listo para servidor/subir-calles.sh

Cada zip lleva las losetas de su provincia (con una de margen alrededor: las de la frontera van en las dos).
El índice (TSV, una provincia por línea) dice su nombre y comunidad, su zip (bytes, sha256, losetas), los mapas de rutas
de BRouter que necesita, su caja y sus losetas en tramos por filas «ti:tj0-tj1;» (para saber en qué provincia está el móvil
y qué losetas son de quién al borrar una).
Datos © OpenStreetMap contributors, ODbL.
"""
import hashlib
import math
import os
import sys
import zipfile

TILE = 0.05
RUTAS = {"W20_N25", "W15_N25", "W10_N35", "W10_N40", "W5_N35", "W5_N40", "E0_N35", "E0_N40"}


def tiles_of(runs):
    for run in filter(None, runs.split(";")):
        ti, span = run.split(":")
        cut = span.index("-", 1)  # the first column may be negative: "-81--79"
        a, b = span[:cut], span[cut + 1:]
        for tj in range(int(a), int(b) + 1):
            yield int(ti), tj


def squares(s, w, n, e):
    """The BRouter maps (5 x 5 degrees) under the province itself (its boundary, not the tile of margin around it: a route
    that leaves the province asks for the map it needs, but a province does not bring a whole map for a strip of 5 km),
    as NoodoeService.segmentsFor."""
    out = []
    lat5 = int(math.floor(s / 5) * 5)
    while lat5 <= n:
        lon5 = int(math.floor(w / 5) * 5)
        while lon5 <= e:
            out.append(("W%d" % -lon5 if lon5 < 0 else "E%d" % lon5) + ("_S%d" % -lat5 if lat5 < 0 else "_N%d" % lat5))
            lon5 += 5
        lat5 += 5
    return sorted(out)


def main(tsv, tiles_dir, osm_date, out):
    stamp = osm_date[2:4] + osm_date[5:7] + osm_date[8:10]
    os.makedirs(os.path.join(out, "v1", "calles"), exist_ok=True)
    provinces = []
    all_tiles = set()
    total = 0
    with open(tsv, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            pid, name, community, iso, rel, bbox, count, runs = line.rstrip("\n").split("\t")
            tiles = list(tiles_of(runs))
            present = [t for t in tiles if os.path.exists(os.path.join(tiles_dir, "r_%d_%d.rds" % t))]
            zname = "%s-%s.zip" % (pid, stamp)
            zpath = os.path.join(out, "v1", "calles", zname)
            with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
                for t in sorted(present):
                    fn = "r_%d_%d.rds" % t
                    # fixed date: the same tiles give the same zip, byte for byte
                    info = zipfile.ZipInfo(fn, date_time=(2000, 1, 1, 0, 0, 0))
                    info.compress_type = zipfile.ZIP_DEFLATED
                    with open(os.path.join(tiles_dir, fn), "rb") as tf:
                        z.writestr(info, tf.read())
            with open(zpath, "rb") as zf:
                data = zf.read()
            s, w, n, e = (float(x) for x in bbox.split(","))
            maps = squares(s, w, n, e)
            unknown = [m for m in maps if m not in RUTAS]
            if unknown:
                sys.exit("%s necesita mapas de rutas que el servidor no tiene: %s" % (pid, unknown))
            provinces.append("\t".join([
                pid, name, community, "calles/" + zname, str(len(data)), hashlib.sha256(data).hexdigest(),
                str(len(present)), ",".join(maps), "%.4f,%.4f,%.4f,%.4f" % (s, w, n, e), runs]))
            total += len(data)
            all_tiles.update(present)
            print("%-24s %4d losetas %8.1f MB  rutas %s" % (pid, len(present), len(data) / 1e6, " ".join(maps)))
    with open(os.path.join(out, "v1", "indice.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("# ibdoe calles\tformato 1\tcalles %s\tloseta %s\t© OpenStreetMap contributors, ODbL 1.0\n" % (osm_date, TILE))
        f.write("# id\tnombre\tcomunidad\tfichero\tbytes\tsha256\tlosetas\trutas\ts,w,n,e\ttramos\n")
        for line in provinces:
            f.write(line + "\n")
    print("%d provincias, %d losetas distintas, %.0f MB en zips" % (len(provinces), len(all_tiles), total / 1e6))


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    main(*sys.argv[1:])
