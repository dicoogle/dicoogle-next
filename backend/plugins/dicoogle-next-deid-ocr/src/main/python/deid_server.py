"""Image de-identification server - Image deidentification server specification 1.2.0

Endpoints (all POST, body = PNG image, optional repeatable `phi` parameter):
  /deidentify  image with text removed (same resolution and bit depth) or 204
  /overlay     transparent alpha mask, opaque and black where PHI is present, or 204
  /mask        8-bit binary mask (0 = hide, 255 = keep), or 204
  /regions     JSON list of rectangles {"type": "rect", "x", "y", "width", "height"}; [] if none
Extra, outside the specification:
  GET /health  {"status": "ok", ...}: used by the Dicoogle plugin to check whether the server started

Usage:
    python deid_server.py --host 127.0.0.1 --port 3080
    curl -X POST "http://127.0.0.1:3080/deidentify?phi=Matthew" --data-binary @image.png -o clean.png

Uses only the standard library for HTTP; requires NumPy, Pillow, PyTesseract (and optionally
SciPy) and the Tesseract executable.
"""
import argparse
import json
import logging
import os
import shutil
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import deid_core  # noqa: E402
import pngio  # noqa: E402

SPEC_VERSION = "1.2.0"
LOG = logging.getLogger("deid-server")


class DeidHandler(BaseHTTPRequestHandler):
    server_version = "DicoogleDeidOcr/" + SPEC_VERSION
    protocol_version = "HTTP/1.1"

    # ------------------------------------------------------------------ utilities
    def log_message(self, fmt, *args):  # logging instead of raw stderr
        LOG.info("%s - %s", self.address_string(), fmt % args)

    def _send(self, status, body=b"", content_type=None, extra=None):
        self.send_response(status)
        if content_type:
            self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def _json(self, status, obj, extra=None):
        self._send(status, json.dumps(obj).encode(), "application/json", extra)

    def _error(self, status, message):
        self._json(status, {"error": message})

    def _read_body(self):
        length = self.headers.get("Content-Length")
        if length is None:
            return None, (411, "missing Content-Length")
        try:
            n = int(length)
        except ValueError:
            return None, (400, "invalid Content-Length")
        if n <= 0:
            return None, (400, "empty body: send the image encoded as PNG")
        if n > self.server.max_bytes:
            # reading and discarding does not scale for huge bodies: close the connection
            self.close_connection = True
            return None, (413, f"image exceeds the {self.server.max_bytes}-byte limit")
        return self.rfile.read(n), None

    # ----------------------------------------------------------------- routes
    def do_GET(self):
        path = urlsplit(self.path).path.rstrip("/")
        if path == "/health":
            self._json(200, {"status": "ok", "spec": SPEC_VERSION, "tesseract": shutil.which("tesseract") is not None,
                             "endpoints": ["/deidentify", "/overlay", "/mask", "/regions"]})
        else:
            self._error(404, "not found")

    def do_POST(self):
        parts = urlsplit(self.path)
        path = parts.path.rstrip("/")
        if path not in ("/deidentify", "/overlay", "/mask", "/regions"):
            self._error(404, "not found")
            return
        body, err = self._read_body()
        if err:
            self._error(*err)
            return
        phi = [t for t in parse_qs(parts.query, keep_blank_values=False).get("phi", []) if t.strip()]
        try:
            arr = pngio.read_png(body)
        except pngio.PngError as e:
            self._error(400, str(e))
            return
        t0 = time.monotonic()
        try:
            with self.server.ocr_slots:
                det = deid_core.detect(arr, self.server.settings, phi)
        except Exception as e:  # noqa: BLE001
            LOG.exception("OCR failed")
            self._error(500, f"OCR failed: {e}")
            return
        regions = det.regions
        headers = {"X-Deid-Regions": str(len(regions)), "X-Deid-Millis": str(int((time.monotonic() - t0) * 1000))}
        LOG.info("%s %sx%s %s: %d region(s), %d discarded by size", path, arr.shape[1], arr.shape[0],
                 arr.dtype, len(regions), len(det.dropped))

        if path == "/regions":
            self._json(200, deid_core.regions_json(regions), headers)
            return
        if not regions:
            self._send(204, extra=headers)
            return
        if path == "/deidentify":
            out = deid_core.fill_regions(arr, regions, self.server.settings.ring)
        elif path == "/overlay":
            out = deid_core.overlay(arr, regions)
        else:
            out = deid_core.binary_mask(arr.shape, regions)
        self._send(200, pngio.write_png(out), "image/png", headers)


class DeidServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, addr, settings, max_bytes, workers):
        super().__init__(addr, DeidHandler)
        self.settings = settings
        self.max_bytes = max_bytes
        self.ocr_slots = threading.BoundedSemaphore(max(1, workers))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--host", default=os.environ.get("DEID_HOST", "127.0.0.1"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("DEID_PORT", "3080")))
    ap.add_argument("--conf", type=float, default=float(os.environ.get("DEID_CONF", "50")),
                    help="minimum OCR confidence (0 to 100)")
    ap.add_argument("--phi-conf", type=float, default=float(os.environ.get("DEID_PHI_CONF", "20")),
                    help="minimum confidence for words resembling a PHI term")
    ap.add_argument("--workers", type=int, default=int(os.environ.get("DEID_WORKERS", str(max(1, (os.cpu_count() or 2) // 2)))),
                    help="maximum number of images processed by OCR concurrently")
    ap.add_argument("--max-mb", type=float, default=float(os.environ.get("DEID_MAX_MB", "64")),
                    help="maximum request body size in MB")
    ap.add_argument("--log-level", default=os.environ.get("DEID_LOG_LEVEL", "INFO"))
    args = ap.parse_args(argv)

    logging.basicConfig(level=args.log_level.upper(), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    if shutil.which("tesseract") is None:
        LOG.error("missing Tesseract executable (Debian/Ubuntu: sudo apt install tesseract-ocr)")
        return 2
    try:
        import pytesseract  # noqa: F401
    except ImportError:
        LOG.error("missing PyTesseract package: run setup_venv.sh or pip install -r requirements.txt")
        return 2

    settings = deid_core.Settings(conf_min=args.conf, phi_conf_min=args.phi_conf)
    server = DeidServer((args.host, args.port), settings, int(args.max_mb * 1024 * 1024), args.workers)
    LOG.info("de-identification server (spec %s) at http://%s:%d", SPEC_VERSION, *server.server_address[:2])
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
