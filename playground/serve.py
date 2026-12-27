#!/usr/bin/env python3
"""Serves the built playground locally: python3 playground/serve.py [folder] [port]

CheerpJ loads jars in parts, so the server must answer HTTP Range requests, which Python's
own http.server does not. The site is served under /pli-compiler/, as on GitHub Pages,
because CheerpJ's /app/ is the root of the server.
"""
import http.server
import os
import re
import sys

ROOT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else 'build/playground')
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8000
PREFIX = '/pli-compiler'


class Handler(http.server.SimpleHTTPRequestHandler):
    def translate_path(self, path):
        path = path.split('?', 1)[0].split('#', 1)[0]
        if path == PREFIX:
            path = PREFIX + '/'
        if not path.startswith(PREFIX + '/'):
            return os.path.join(ROOT, 'no such file: outside ' + PREFIX)
        rel = path[len(PREFIX):]
        return super().translate_path(rel)

    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=ROOT, **kwargs)

    def send_head(self):
        path = self.translate_path(self.path)
        rng = self.headers.get('Range')
        m = re.fullmatch(r'bytes=(\d*)-(\d*)', rng or '')
        if not m or not os.path.isfile(path):
            return super().send_head()
        size = os.path.getsize(path)
        if m.group(1):
            start = int(m.group(1))
            end = min(int(m.group(2)), size - 1) if m.group(2) else size - 1
        else:
            start, end = max(0, size - int(m.group(2))), size - 1
        if start > end:
            self.send_error(416)
            return None
        f = open(path, 'rb')
        f.seek(start)
        self.send_response(206)
        self.send_header('Content-Type', self.guess_type(path))
        self.send_header('Content-Range', f'bytes {start}-{end}/{size}')
        self.send_header('Content-Length', str(end - start + 1))
        self.send_header('Accept-Ranges', 'bytes')
        self.end_headers()
        self.remaining = end - start + 1
        return f

    def copyfile(self, source, outputfile):
        remaining = getattr(self, 'remaining', None)
        if remaining is None:
            return super().copyfile(source, outputfile)
        self.remaining = None
        while remaining > 0:
            chunk = source.read(min(65536, remaining))
            if not chunk:
                break
            outputfile.write(chunk)
            remaining -= len(chunk)


if __name__ == '__main__':
    print(f'Serving {ROOT} at http://127.0.0.1:{PORT}{PREFIX}/')
    http.server.ThreadingHTTPServer(('127.0.0.1', PORT), Handler).serve_forever()
