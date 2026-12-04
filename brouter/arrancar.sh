#!/usr/bin/env bash
# Arranca BRouter (si no está) y el simulador. Uso: ./arrancar.sh [--lan]
cd "$(dirname "$0")" || exit 1
B=prog/brouter-1.7.10
if ! curl -s -o /dev/null "http://localhost:17777/brouter?lonlats=-3.6,37.17|-3.59,37.18&profile=car-fast&format=gpx"; then
  echo "Arrancando BRouter..."
  nohup /usr/lib/jvm/java-21-openjdk-amd64/bin/java -Xmx256M -DmaxRunningTime=60 -cp $B/brouter-1.7.10-all.jar \
    btools.server.RouteServer "$PWD/segments4" "$PWD/$B/profiles2" "$PWD/custom" 17777 2 localhost > server.log 2>&1 &
  sleep 3
fi
exec python3 -I simulador/servidor.py "$@"
