"""HTTP server for ScreenScribe's local services."""

from http.server import ThreadingHTTPServer
from socketserver import TCPServer


class LoopbackHTTPServer(ThreadingHTTPServer):
    def server_bind(self):
        TCPServer.server_bind(self)
        # An HTTPServer normally resolves its own address to a hostname before
        # listening, which can stall on macOS. We only bind to numeric loopback.
        self.server_name, self.server_port = self.server_address[:2]
