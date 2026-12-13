"""Serve a personal Android update feed over HTTPS on its LAN address."""

import argparse
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import ssl
from urllib.parse import urlsplit


def serve(feed: Path) -> None:
    url = urlsplit(json.loads((feed / "feed.json").read_text(encoding="utf-8-sig"))["url"])
    route = re.compile(re.escape(url.path) + r"(latest\.json|[1-9][0-9]*\.apk)")

    class Updates(SimpleHTTPRequestHandler):
        timeout = 30

        def log_message(self, *_args):
            pass

        def send_head(self):
            match = route.fullmatch(self.path)
            if match is None or not (feed / match[1]).is_file():
                self.send_error(404)
                return None
            self.path = "/" + match[1]
            self.directory = str(feed)
            return super().send_head()

        def end_headers(self):
            if self.path == "/latest.json":
                self.send_header("Cache-Control", "no-store")
            super().end_headers()

    with ThreadingHTTPServer((url.hostname, url.port or 443), Updates) as server:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(feed / "certificate.pem", feed / "private-key.pem")
        server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
        server.serve_forever()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("feed", type=Path)
    serve(parser.parse_args().feed)
