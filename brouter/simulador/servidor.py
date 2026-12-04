#!/usr/bin/env python3
"""Servidor local del simulador: sirve la web y reenvía /route a BRouter (puerto 17777).
Uso: python3 servidor.py [--lan] [--puerto 8080]
Por defecto solo escucha en 127.0.0.1. Con --lan escucha en toda la red local (sin contraseña)."""
import argparse, os, urllib.request, urllib.error
from http.server import ThreadingHTTPServer, SimpleHTTPRequestHandler
from urllib.parse import urlsplit

BROUTER = "http://127.0.0.1:17777/brouter"
AQUI = os.path.dirname(os.path.abspath(__file__))


class H(SimpleHTTPRequestHandler):
    def __init__(self, *a, **k):
        super().__init__(*a, directory=AQUI, **k)

    def do_GET(self):
        u = urlsplit(self.path)
        if u.path == "/route":
            try:
                with urllib.request.urlopen(BROUTER + "?" + u.query, timeout=90) as r:
                    cuerpo, codigo = r.read(), 200
            except urllib.error.HTTPError as e:
                cuerpo, codigo = e.read(), e.code
            except Exception as e:  # BRouter apagado, etc.
                cuerpo, codigo = ("BRouter no responde: %s" % e).encode(), 502
            self.send_response(codigo)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(cuerpo)))
            self.end_headers()
            self.wfile.write(cuerpo)
            return
        super().do_GET()

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--lan", action="store_true")
    p.add_argument("--puerto", type=int, default=8080)
    a = p.parse_args()
    host = "0.0.0.0" if a.lan else "127.0.0.1"
    print("Simulador en http://%s:%d  (Ctrl+C para parar)" % ("localhost" if not a.lan else "<IP-de-este-PC>", a.puerto))
    ThreadingHTTPServer((host, a.puerto), H).serve_forever()
