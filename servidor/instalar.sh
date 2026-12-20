#!/bin/sh
# Monta el servidor de mapas de iBDoe en un Debian limpio (nginx, la renovación mensual de los mapas de rutas, la portada
# y los parches de seguridad automáticos, sin reinicios).
# Uso, desde la carpeta del proyecto: IBDOE_SERVIDOR=root@<ip> servidor/instalar.sh
# Se puede repetir: deja todo igual que en el repositorio. Las calles se suben aparte con servidor/subir-calles.sh.
set -eu
H=${IBDOE_SERVIDOR:?"falta IBDOE_SERVIDOR=usuario@servidor"}
D=$(dirname "$0")

ssh "$H" 'set -e
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -q
  apt-get upgrade -y -q
  apt-get install -y -q nginx curl rsync ca-certificates unattended-upgrades
  timedatectl set-timezone Europe/Madrid 2>/dev/null || true
  mkdir -p /srv/ibdoe/v1/rutas /srv/ibdoe/v1/calles
  rm -f /etc/nginx/sites-enabled/default'
scp -q "$D/nginx-ibdoe.conf" "$H:/etc/nginx/conf.d/ibdoe.conf"
scp -q "$D/actualizar-rutas.sh" "$H:/usr/local/bin/ibdoe-actualizar-rutas"
scp -q "$D/ibdoe-rutas.service" "$D/ibdoe-rutas.timer" "$H:/etc/systemd/system/"
# La portada mínima, solo en un servidor nuevo: la web de verdad la sube web/publicar.sh (va en la copia privada)
ssh "$H" test -e /srv/ibdoe/index.html || scp -q "$D/index.html" "$H:/srv/ibdoe/index.html"
scp -q "$D/apt-seguridad.conf" "$H:/etc/apt/apt.conf.d/52ibdoe-seguridad"
ssh "$H" 'set -e
  chmod 755 /usr/local/bin/ibdoe-actualizar-rutas
  chmod -R a+rX /srv/ibdoe
  nginx -t
  systemctl enable -q nginx
  systemctl reload-or-restart nginx
  systemctl daemon-reload
  systemctl enable -q --now ibdoe-rutas.timer
  systemctl list-timers ibdoe-rutas.timer --no-pager | head -2'
echo "Listo. Los mapas de rutas la primera vez: ssh $H systemctl start ibdoe-rutas"
