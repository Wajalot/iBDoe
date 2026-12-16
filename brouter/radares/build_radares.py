#!/usr/bin/env python3
"""
Builds res/raw/radares.tsv for iBDoe: the fixed speed cameras and average-speed sections of the DGT (DATEX II, NAP) with the speed
limit of the nearest OpenStreetMap camera (<= 150 m), plus the OSM cameras that are not in the DGT list.
Usage: build_radares.py dgt_radares.xml out.tsv osm1.csv [osm2.csv ...]   (osm*.csv from Pbf2Cameras: lat;lon;maxspeed;direction;name)
Line: kind  lat  lon  lat2  lon2  limit  road  source     kind F fixed, T section (lat2/lon2 = its end); limit 0 = unknown.
Data: DGT (nap.dgt.es) and (c) OpenStreetMap contributors, ODbL.
"""
import math, sys, xml.etree.ElementTree as ET

NS = {'d': 'http://datex2.eu/schema/1_0/1_0'}

def metres(a, b, c, d):
    return math.hypot((a - c) * 111320, (b - d) * 111320 * math.cos(math.radians(a)))

def limit_of(v):
    v = (v or '').strip().lower().replace('km/h', '').strip()
    return int(v) if v.isdigit() and 5 <= int(v) <= 150 else 0

def main(xml, out, osm_files):
    osm = []
    for f in osm_files:
        for line in open(f, encoding='utf-8'):
            p = line.rstrip('\n').split(';')
            if len(p) >= 3:
                osm.append([float(p[0]), float(p[1]), limit_of(p[2]), False])
    rows = []
    root = ET.parse(xml).getroot()
    pub = root.find('.//d:publicationTime', NS)
    for s in root.findall('.//d:predefinedLocationSet', NS):
        name = s.find('d:predefinedLocationSetName/d:value', NS).text
        for loc in s.findall('d:predefinedLocation', NS):
            road = (loc.find('.//d:roadNumber', NS).text or '').strip()
            pts = [(float(pc.find('d:latitude', NS).text), float(pc.find('d:longitude', NS).text)) for pc in loc.iter('{%s}pointCoordinates' % NS['d'])]
            if not pts:
                continue
            if name == 'CinemometrosVelocidadMedia':
                # the linear location has "to" first in the file: keep from -> to
                frm = loc.find('.//d:from/d:pointCoordinates', NS); to = loc.find('.//d:to/d:pointCoordinates', NS)
                if frm is None or to is None:
                    continue
                a = (float(frm.find('d:latitude', NS).text), float(frm.find('d:longitude', NS).text))
                b = (float(to.find('d:latitude', NS).text), float(to.find('d:longitude', NS).text))
                rows.append(['T', a[0], a[1], b[0], b[1], 0, road, 'dgt'])
            else:
                la, lo = pts[0]
                best, bd = None, 1e9
                for o in osm:
                    d = metres(la, lo, o[0], o[1])
                    if d < bd:
                        best, bd = o, d
                lim = 0
                if best is not None and bd <= 150:
                    best[3] = True
                    lim = best[2]
                rows.append(['F', la, lo, 0, 0, lim, road, 'dgt+osm' if lim else 'dgt'])
    extra = 0
    for o in osm:
        if not o[3]:
            rows.append(['F', o[0], o[1], 0, 0, o[2], '', 'osm'])
            extra += 1
    with open(out, 'w', encoding='utf-8') as w:
        w.write('# iBDoe radares: DGT (nap.dgt.es) + (c) OpenStreetMap contributors, ODbL\n')
        if pub is not None and pub.text:
            w.write('# dgt %s\n' % pub.text.strip())  # the app compares it with the list it downloads (Radars.publicationOf)
        for r in rows:
            w.write('%s\t%.6f\t%.6f\t%.6f\t%.6f\t%d\t%s\t%s\n' % tuple(r))
    fixed = sum(1 for r in rows if r[0] == 'F' and r[7] != 'osm')
    print('DGT fixed %d (with OSM limit %d), sections %d, OSM-only %d, total %d' % (
        fixed, sum(1 for r in rows if r[7] == 'dgt+osm'), sum(1 for r in rows if r[0] == 'T'), extra, len(rows)))

if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
