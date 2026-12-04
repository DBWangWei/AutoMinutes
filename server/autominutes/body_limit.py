"""Bound JSON request bodies before a framework parser can allocate/echo them."""
import re

from starlette.responses import JSONResponse


class BodyLimitMiddleware:
    def __init__(self, app, max_bytes=16 * 1024 * 1024):
        self.app = app
        self.max_bytes = max_bytes

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        # The binary upload route performs a smaller, manifest-specific streaming
        # limit. Do not buffer audio here or trust its declared Content-Length.
        if scope["method"] == "PUT" and re.fullmatch(r"/v1/(?:entries|spaces/captures)/[^/]+/parts/-?\d+", scope["path"]):
            return await self.app(scope, receive, send)
        headers = dict(scope.get("headers", []))
        try:
            declared = int(headers.get(b"content-length", b"0"))
            if declared < 0:
                raise ValueError()
        except ValueError:
            return await JSONResponse({"detail": "Invalid Content-Length"}, status_code=400)(scope, receive, send)
        if declared > self.max_bytes:
            return await self.too_large(scope, receive, send)

        body = bytearray()
        received = 0
        while True:
            message = await receive()
            if message["type"] == "http.disconnect":
                return
            received += len(message.get("body", b""))
            if received > self.max_bytes:
                return await self.too_large(scope, receive, send)
            body.extend(message.get("body", b""))
            if not message.get("more_body", False):
                break

        # Parsing sees only bounded data, whether sent with Content-Length,
        # chunked encoding, or no size header. One bounded buffer also avoids
        # unbounded message-list overhead from tiny or empty incoming chunks.
        payload = bytes(body)
        del body
        replayed = False
        async def replay():
            nonlocal replayed
            if not replayed:
                replayed = True
                return {"type": "http.request", "body": payload, "more_body": False}
            return await receive()
        return await self.app(scope, replay, send)

    async def too_large(self, scope, receive, send):
        return await JSONResponse({"detail": "Request body exceeds 16 MiB"}, status_code=413)(scope, receive, send)
