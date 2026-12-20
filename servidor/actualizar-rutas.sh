#!/bin/sh
# Renueva los mapas de rutas de BRouter de España desde brouter.de (los rehacen cada día; aquí, una vez al mes).
# Un mapa nuevo solo se pone si es de la versión que lee la app y no ha encogido a menos de la mitad: si brouter.de
# cambia de formato, la app sigue con los de antes. Al final escribe rutas.tsv (nombre, bytes, sha256, fecha).
# Lo lanza ibdoe-rutas.timer; a mano: /usr/local/bin/ibdoe-actualizar-rutas
set -u
DIR=/srv/ibdoe/v1/rutas
BASE=https://brouter.de/brouter/segments4
VERSION=11      # «---lookupversion» de bro_lookups.dat (BRouter 1.7.10 dentro de la app)
LISTA="W20_N25 W15_N25 W10_N35 W10_N40 W5_N35 W5_N40 E0_N35 E0_N40"   # España, Canarias incluidas
UA="ibdoe-mapas/1 (renovacion mensual)"

mkdir -p "$DIR" && cd "$DIR" || exit 1
fallos=0
for n in $LISTA; do
    f=$n.rd5
    tmp=.$f.nuevo
    rm -f "$tmp"
    if [ -f "$f" ]; then
        code=$(curl -sS -A "$UA" -R --fail --retry 3 -z "$f" -o "$tmp" -w '%{http_code}' "$BASE/$f")
    else
        code=$(curl -sS -A "$UA" -R --fail --retry 3 -o "$tmp" -w '%{http_code}' "$BASE/$f")
    fi
    if [ $? -ne 0 ]; then echo "$f: fallo al descargar"; rm -f "$tmp"; fallos=$((fallos + 1)); continue; fi
    if [ "$code" = 304 ] || [ ! -s "$tmp" ]; then echo "$f: sin cambios"; rm -f "$tmp"; continue; fi
    v=$(head -c 2 "$tmp" | od -An -tu2 --endian=big | tr -d ' ')
    if [ "$v" != "$VERSION" ]; then
        echo "$f: es de la versión $v y la app lee la $VERSION: se queda el de antes"; rm -f "$tmp"; fallos=$((fallos + 1)); continue
    fi
    nuevo=$(stat -c %s "$tmp"); viejo=$(stat -c %s "$f" 2>/dev/null || echo 0)
    if [ "$nuevo" -le $((viejo / 2)) ]; then
        echo "$f: $nuevo bytes frente a $viejo: raro, se queda el de antes"; rm -f "$tmp"; fallos=$((fallos + 1)); continue
    fi
    mv "$tmp" "$f" && echo "$f: nuevo, $nuevo bytes"
done

# rutas.tsv, escrito aparte y renombrado (la app nunca lo ve a medias): una línea por mapa, nombre, bytes, sha256, fecha
{
    printf '# ibdoe rutas\tversion %s\tcomprobado %s\n' "$VERSION" "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    for n in $LISTA; do
        f=$n.rd5
        [ -f "$f" ] || continue
        printf '%s\t%s\t%s\t%s\n' "$n" "$(stat -c %s "$f")" "$(sha256sum "$f" | cut -d' ' -f1)" "$(date -u -r "$f" +%Y-%m-%d)"
    done
} > .rutas.tsv.nuevo && mv .rutas.tsv.nuevo rutas.tsv
rm -f rutas.json
chmod 644 ./*.rd5 rutas.tsv 2>/dev/null
echo "rutas.tsv escrito; fallos: $fallos"
[ "$fallos" -eq 0 ]
