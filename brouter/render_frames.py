#!/usr/bin/env python3
"""Genera imágenes de mapa (480x480, norte arriba) a lo largo de una ruta GPX de BRouter.

Uso: python3 -I render_frames.py RUTA.gpx SALIDA_DIR [--desde 0] [--hasta 600] [--paso 25] [--zoom 17]

- Teselas de tile.openstreetmap.org (uso personal y ligero), cacheadas en brouter/tiles-cache/.
- Dibuja la ruta en naranja; la posición NO se dibuja (la pinta la propia pantalla en el punto 240,240).
- Escribe frames/NN.jpg (calidad 85; el móvil las recomprime a <= 40.960 bytes) y frames.txt con
  "metros rumbo_grados" por línea.
"""
import argparse
import io
import math
import os
import re
import sys
import time
import urllib.request

from PIL import Image, ImageDraw

AQUI = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(AQUI, "tiles-cache")
UA = "AK550-personal-nav-test/0.1"  # cliente genérico, sin datos personales
SIZE = 480


def leer_gpx(path):
    s = open(path, encoding="utf-8").read()
    pts = []
    for m in re.finditer(r"<trkpt ([^>]*)>", s):
        a = dict(re.findall(r'(\w+)="([^"]+)"', m.group(1)))
        pts.append((float(a["lat"]), float(a["lon"])))
    if not pts:
        sys.exit("el GPX no tiene trkpt")
    return pts


def metros(a, b):
    # misma aproximación que ReplayRoute (Granada): 88.300 m por grado de longitud, 111.200 por grado de latitud
    return math.hypot((b[1] - a[1]) * 88300, (b[0] - a[0]) * 111200)


def acumulado(pts):
    cum = [0.0]
    for i in range(1, len(pts)):
        cum.append(cum[-1] + metros(pts[i - 1], pts[i]))
    return cum


def punto_en(pts, cum, s):
    s = max(0.0, min(s, cum[-1]))
    for i in range(1, len(pts)):
        if cum[i] >= s:
            f = 0 if cum[i] == cum[i - 1] else (s - cum[i - 1]) / (cum[i] - cum[i - 1])
            a, b = pts[i - 1], pts[i]
            pos = (a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f)
            rumbo = math.degrees(math.atan2((b[1] - a[1]) * 88300, (b[0] - a[0]) * 111200)) % 360
            return pos, rumbo
    return pts[-1], 0.0


def a_pixel(lat, lon, z):
    n = 256 * (2 ** z)
    x = (lon + 180.0) / 360.0 * n
    r = math.radians(lat)
    y = (1.0 - math.log(math.tan(r) + 1.0 / math.cos(r)) / math.pi) / 2.0 * n
    return x, y


def tesela(z, x, y):
    os.makedirs(CACHE, exist_ok=True)
    f = os.path.join(CACHE, "%d_%d_%d.png" % (z, x, y))
    if not os.path.exists(f):
        req = urllib.request.Request("https://tile.openstreetmap.org/%d/%d/%d.png" % (z, x, y),
                                     headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=30) as r:
            data = r.read()
        open(f, "wb").write(data)
        time.sleep(0.3)  # sin prisas con el servidor público
    return Image.open(f).convert("RGB")


def render(pts, centro, z):
    cx, cy = a_pixel(centro[0], centro[1], z)
    x0, y0 = cx - SIZE / 2, cy - SIZE / 2
    img = Image.new("RGB", (SIZE, SIZE), (240, 240, 240))
    for tx in range(int(x0 // 256), int((x0 + SIZE) // 256) + 1):
        for ty in range(int(y0 // 256), int((y0 + SIZE) // 256) + 1):
            img.paste(tesela(z, tx, ty), (int(tx * 256 - x0), int(ty * 256 - y0)))
    d = ImageDraw.Draw(img)
    linea = [(a_pixel(p[0], p[1], z)[0] - x0, a_pixel(p[0], p[1], z)[1] - y0) for p in pts]
    d.line(linea, fill=(60, 40, 20), width=13, joint="curve")
    d.line(linea, fill=(255, 140, 0), width=9, joint="curve")
    d.text((165, 452), "(c) OpenStreetMap contributors", fill=(60, 60, 60))
    return img


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("gpx")
    ap.add_argument("salida")
    ap.add_argument("--desde", type=float, default=0)
    ap.add_argument("--hasta", type=float, default=600)
    ap.add_argument("--paso", type=float, default=25)
    ap.add_argument("--zoom", type=int, default=17)
    a = ap.parse_args()
    pts = leer_gpx(a.gpx)
    cum = acumulado(pts)
    os.makedirs(a.salida, exist_ok=True)
    lineas = []
    s, n = a.desde, 0
    while s <= min(a.hasta, cum[-1]):
        pos, rumbo = punto_en(pts, cum, s)
        img = render(pts, pos, a.zoom)
        img.save(os.path.join(a.salida, "nav_frame_%02d.jpg" % n), quality=85)
        lineas.append("%d %d" % (round(s), round(rumbo)))
        n += 1
        s += a.paso
    open(os.path.join(a.salida, "frames.txt"), "w").write("\n".join(lineas) + "\n")
    print("frames:", n, "ruta total m:", round(cum[-1]))


if __name__ == "__main__":
    main()
