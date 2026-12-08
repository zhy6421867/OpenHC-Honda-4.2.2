"""OpenHC Civic upload authorization. Run behind an HTTPS gateway."""
import argparse
import base64
import getpass
import hashlib
import hmac
import json
import os
import re
import secrets
import threading
import time
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import quote

BUCKET = "civic-openhc"
REGION = "cn-beijing"
ENDPOINT = f"https://{BUCKET}.oss-{REGION}.aliyuncs.com"
LIMIT = 5 * 1024 * 1024
ALGORITHM = "OSS4-HMAC-SHA256"


def stamp(now):
    return now.strftime("%Y%m%dT%H%M%SZ")


def sign(secret, date, message):
    key = ("aliyun_v4" + secret).encode()
    for value in (date, REGION, "oss", "aliyun_v4_request"):
        key = hmac.digest(key, value.encode(), "sha256")
    return hmac.digest(key, message.encode(), "sha256").hex()


def make_location(now, tag=""):
    receipt = now.strftime("%Y%m%d%H%M%S") + "-" + secrets.token_hex(8) + tag
    return receipt, f"diagnostics/{now:%Y/%m/%d}/{receipt}.zip"


def grant(size, credentials, now=None):
    if type(size) is not int or not 1 <= size <= LIMIT:
        raise ValueError("invalid file size")
    now = now or datetime.now(timezone.utc)
    access_key, secret, token = credentials
    receipt, key = make_location(now)
    fields = {
        "key": key,
        "x-oss-signature-version": ALGORITHM,
        "x-oss-credential": f"{access_key}/{now:%Y%m%d}/{REGION}/oss/aliyun_v4_request",
        "x-oss-date": stamp(now),
        "x-oss-forbid-overwrite": "true",
        "success_action_status": "204",
    }
    if token:
        fields["x-oss-security-token"] = token
    policy = {
        "expiration": (now + timedelta(minutes=5)).strftime("%Y-%m-%dT%H:%M:%S.000Z"),
        "conditions": [{"bucket": BUCKET}, ["content-length-range", 1, LIMIT]]
                      + [{name: value} for name, value in fields.items()],
    }
    fields["policy"] = base64.b64encode(json.dumps(policy, separators=(",", ":")).encode()).decode()
    fields["x-oss-signature"] = sign(secret, now.strftime("%Y%m%d"), fields["policy"])
    return {"endpoint": ENDPOINT, "receipt": receipt, "fields": fields}


def presign(credentials, method, key, expires, content_type=None, now=None):
    now = now or datetime.now(timezone.utc)
    access_key, secret, token = credentials
    date = now.strftime("%Y%m%d")
    scope = f"{date}/{REGION}/oss/aliyun_v4_request"
    parameters = {
        "x-oss-signature-version": ALGORITHM,
        "x-oss-credential": f"{access_key}/{scope}",
        "x-oss-date": stamp(now),
        "x-oss-expires": str(expires),
    }
    if token:
        parameters["x-oss-security-token"] = token
    canonical_query = "&".join(
        f"{quote(name, safe='')}={quote(value, safe='')}" for name, value in sorted(parameters.items())
    )
    canonical_path = quote(f"/{BUCKET}/{key}", safe="/")
    headers = f"content-type:{content_type}\n" if content_type else ""
    canonical_request = "\n".join([method, canonical_path, canonical_query, headers, "", "UNSIGNED-PAYLOAD"])
    request_hash = hashlib.sha256(canonical_request.encode()).hexdigest()
    signature = sign(secret, date, "\n".join([ALGORITHM, stamp(now), scope, request_hash]))
    return f"{ENDPOINT}/{quote(key, safe='/')}?{canonical_query}&x-oss-signature={signature}"


def environment_credentials():
    access_key = os.environ.get("ALIBABA_CLOUD_ACCESS_KEY_ID")
    secret = os.environ.get("ALIBABA_CLOUD_ACCESS_KEY_SECRET")
    token = os.environ.get("ALIBABA_CLOUD_SECURITY_TOKEN", "")
    if not access_key or not secret:
        raise ValueError("Configure OSS credentials in the issuer environment")
    return access_key, secret, token


class Issuer(BaseHTTPRequestHandler):
    window = threading.Lock()
    granted = []
    quota = 12
    daily_quota = 100
    daily_grants = []

    def setup(self):
        super().setup()
        self.connection.settimeout(5)

    def log_message(self, *_):
        # URL paths and authentication material are intentionally excluded.
        pass

    def response(self, status, value):
        payload = json.dumps(value, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_POST(self):
        if self.path != "/grant":
            return self.response(404, {"error": "not found"})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 1 <= length <= 1024:
                return self.response(400, {"error": "invalid request"})
            request = json.loads(self.rfile.read(length))
            code = request["code"]
            size = request["bytes"]
            if not isinstance(code, str) or type(size) is not int or not 1 <= size <= LIMIT:
                raise ValueError
            expected = os.environ.get("OPENHC_UPLOAD_CODE", "")
            public = os.environ.get("OPENHC_UPLOAD_PUBLIC") == "1"
        except (ValueError, KeyError, TypeError, OSError):
            return self.response(400, {"error": "invalid request"})
        if not public and (not expected or not hmac.compare_digest(code.encode(), expected.encode())):
            return self.response(403, {"error": "invalid code"})
        with self.window:
            now = time.monotonic()
            self.granted[:] = [previous for previous in self.granted if now - previous < 60]
            self.daily_grants[:] = [previous for previous in self.daily_grants if now - previous < 86_400]
            allowed = len(self.granted) < self.quota and len(self.daily_grants) < self.daily_quota
            if allowed:
                self.granted.append(now)
                self.daily_grants.append(now)
        if not allowed:
            return self.response(429, {"error": "rate limit"})
        try:
            result = grant(size, environment_credentials())
        except ValueError:
            return self.response(503, {"error": "issuer not configured"})
        return self.response(200, result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["serve", "put"])
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=9000)
    parser.add_argument("--minutes", type=int, choices=range(1, 61), default=15, metavar="1-60")
    args = parser.parse_args()
    if args.mode == "serve":
        if os.environ.get("OPENHC_UPLOAD_PUBLIC") != "1" and len(os.environ.get("OPENHC_UPLOAD_CODE", "")) < 16:
            parser.error("Set OPENHC_UPLOAD_CODE to a secret of at least 16 characters.")
        environment_credentials()
        with ThreadingHTTPServer((args.bind, args.port), Issuer) as server:
            server.serve_forever()
    else:
        try:
            creds = environment_credentials()
        except ValueError:
            creds = (getpass.getpass("OSS AccessKey ID: "), getpass.getpass("OSS AccessKey Secret: "),
                     getpass.getpass("STS token, if applicable: "))
        if not creds[0] or not creds[1]:
            parser.error("OSS credentials are required.")
        _, key = make_location(datetime.now(timezone.utc))
        print(presign(creds, "PUT", key, args.minutes * 60, "application/zip"))
