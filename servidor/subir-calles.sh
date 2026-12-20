#!/bin/sh
# Sube al servidor de mapas las calles por provincias (lo que deja brouter/provincias/empaquetar.py).
# Uso, desde la carpeta del proyecto: IBDOE_SERVIDOR=root@<ip> servidor/subir-calles.sh <salida-de-empaquetar>
# Orden: primero los zips nuevos, luego el índice y al final se borran los viejos (la app nunca ve un índice con un zip
# que no está).
set -eu
H=${IBDOE_SERVIDOR:?"falta IBDOE_SERVIDOR=usuario@servidor"}
S=${1:?"falta la carpeta que dejó empaquetar.py"}
[ -f "$S/v1/indice.tsv" ] || { echo "no hay $S/v1/indice.tsv"; exit 1; }
rsync -rt --chmod=D755,F644 --info=stats1 "$S/v1/calles/" "$H:/srv/ibdoe/v1/calles/"
rsync -t --chmod=F644 "$S/v1/indice.tsv" "$H:/srv/ibdoe/v1/indice.tsv"
rsync -rt --delete --chmod=D755,F644 "$S/v1/calles/" "$H:/srv/ibdoe/v1/calles/"
ssh "$H" 'ls /srv/ibdoe/v1/calles | wc -l; du -sh /srv/ibdoe/v1/calles /srv/ibdoe/v1/rutas'
