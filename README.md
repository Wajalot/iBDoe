# iBDoe

App Android de navegación para la pantalla redonda **Noodoe** de la **Kymco AK550** (2017, firmware 5.16), con el
**firmware original** de la pantalla. Parte de un fork de [OpenNoodoe](https://github.com/SerialSniffyHeck3r/OpenNoodoe) (MIT).
Proyecto personal e independiente: no tiene relación con Kymco ni con Noodoe.

*English: an Android navigation app for the round Noodoe display of the Kymco AK550 (stock firmware 5.16), forked from
OpenNoodoe. Routes are computed offline on the phone with BRouter; turn-by-turn info and map pictures go to the display
with the stock protocol over Bluetooth SPP.*

## Agradecimientos

iBDoe no existiría sin el trabajo de **[@SerialSniffyHeck3r](https://github.com/SerialSniffyHeck3r)** (Veritas Studio):
su [OpenNoodoe](https://github.com/SerialSniffyHeck3r/OpenNoodoe), la app libre con la que empezó todo esto, y su
investigación y documentación del protocolo de la pantalla, que publicó para que otros pudiéramos seguir. También es el
autor de [NewDoe](https://github.com/SerialSniffyHeck3r/noodoe_cfw), un firmware alternativo para la Noodoe.
¡Muchas gracias, y buenas rutas!

*Huge thanks to [@SerialSniffyHeck3r](https://github.com/SerialSniffyHeck3r) for OpenNoodoe, for opening up the Noodoe
protocol and for sharing all that research. This app is built on top of your work. Ride safe!*

## Qué hace

- Rutas calculadas en el móvil, sin conexión, con [BRouter](https://github.com/abrensch/brouter) (perfil de coche
  afinado para moto, con o sin autopistas). Destino por coordenadas, enlace de Google Maps, búsqueda o «Compartir».
- Rutas GPX diseñadas en otra app: se siguen tal cual, sin recalcular por su cuenta; si te sales, avisa y pregunta.
- En la pantalla de la moto: giros, distancias, mapas con rumbo arriba, resumen y calles (páginas 1-4), con el
  protocolo de serie (aviso 0x08 y transferencia de ficheros). Avisos por voz en el móvil.
- Radares fijos y de tramo, incidencias de tráfico de la DGT en directo y calles cortadas (marcadas a mano o las del
  Ayuntamiento de Granada).
- Mapa en el móvil (también a pantalla completa) y navegación solo con el móvil.

**Límite conocido:** con el firmware de serie, en marcha la pantalla solo deja la página 1 (vuelve sola a ella unos 2 s
después de arrancar) y no hay comando para cambiar de página.

**Seguridad:** todo lo que se manda a la pantalla pasa por una lista blanca (`ProductCommandPolicy`, con tests). La app
nunca envía actualizaciones de firmware, borrados de fábrica ni escrituras de datos de fábrica.

## Compilar

```bash
cd app/opennoodoe-fork/android      # con local.properties: sdk.dir=<ruta del SDK de Android>
JAVA_HOME=<JDK 21> gradle assembleNormalDebug testNormalDebugUnitTest   # Gradle 8.x; JDK 25 no sirve para Gradle 8
```

La variante `pruebas` (`assemblePruebasDebug`) es una app aparte, «iBDoe Pruebas», para probar la pantalla con la moto
parada y grabarla con la cámara; se instala junto a iBDoe.

No vienen en el repositorio y hay que ponerlos aparte:
- `app/opennoodoe-fork/android/app/libs/brouter-1.7.10-ro.jar`, de BRouter 1.7.10;
- los mapas de rutas `.rd5` de BRouter (se copian al móvil, en `files/brouter/segments4/`) y, si se quieren calles de
  fondo, las losetas que genera `brouter/pbf2roads/Pbf2Roads.java` a partir de un extracto de OpenStreetMap;
- algunos recursos de las pruebas antiguas (rutas de prueba y fotogramas de mapa), que llevan recorridos personales.

## Licencias y datos

- Código: **MIT** (`LICENSE`). La parte de OpenNoodoe conserva su aviso MIT (`app/opennoodoe-fork/LICENSE` y `NOTICE`).
- BRouter (MIT): los perfiles `bro_moto*.brf` y `bro_lookups.dat` derivan de los suyos.
- `res/raw/radares.tsv`: radares de la **DGT** (punto de acceso nacional, nap.dgt.es) y cámaras de
  **© OpenStreetMap contributors**, bajo licencia [ODbL](https://opendatacommons.org/licenses/odbl/); la base de datos
  derivada se ofrece bajo la misma licencia.
- Calles de fondo y nombres: **© OpenStreetMap contributors**, ODbL.
- Incidencias de tráfico (DGT, DATEX II) y cortes del Ayuntamiento de Granada: se descargan en el móvil al usarla; no
  se guardan en el repositorio.
- Kymco y Noodoe son marcas de sus dueños. No se incluye código, firmware ni recursos de Kymco/Noodoe.
