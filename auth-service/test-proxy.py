#!/usr/bin/env python3
"""Loopback test of the shipping Node entry point and Nginx sample. No GitHub requests."""
import base64
import hashlib
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import tempfile
import time
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parent
HOST = "auth.notes.example.org"


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def stop(process):
    if process.poll() is None:
        process.terminate()
    try:
        return process.communicate(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        return process.communicate()


def run(root):
    if not __debug__:
        raise RuntimeError("Run without Python optimization")
    backend = free_port()
    edge = free_port()
    while backend == edge:
        edge = free_port()
    secret = secrets.token_urlsafe(32)
    client = secrets.token_urlsafe(16)
    env = dict(PATH=os.environ["PATH"], PORT=str(backend), LISTEN_HOST="127.0.0.1",
               GITHUB_CLIENT_SECRET=secret, GITHUB_CLIENT_ID=client, NOTES_AUTH_ORIGIN="https://" + HOST)
    conf = (ROOT / "nginx.conf.example").read_text()
    assert conf.count("listen 443 ssl;") == 1 and conf.count("listen ") == 1
    conf = conf.replace("listen 443 ssl;", f"listen 127.0.0.1:{edge} ssl;")
    conf = conf.replace(f"/etc/letsencrypt/live/{HOST}/", "").replace("127.0.0.1:8787", f"127.0.0.1:{backend}")
    (root / "logs").mkdir()
    (root / "nginx.conf").write_text(
        "daemon off; master_process off; pid nginx.pid; error_log logs/errors notice;\n"
        "events { worker_connections 64; }\nhttp {\n"
        "access_log logs/access; client_body_temp_path body; proxy_temp_path proxy;\n"
        "fastcgi_temp_path fastcgi; uwsgi_temp_path uwsgi; scgi_temp_path scgi;\n" + conf + "\n}\n")
    subprocess.run(["openssl", "req", "-newkey", "rsa:2048", "-x509", "-nodes", "-days", "1",
                    "-subj", "/CN=Loopback", "-addext", "subjectAltName=IP:127.0.0.1",
                    "-keyout", "privkey.pem", "-out", "fullchain.pem"], cwd=root,
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
    args = ["nginx", "-p", str(root) + "/", "-c", str(root / "nginx.conf"), "-e", "stderr"]
    subprocess.run(args + ["-t"], cwd=root, check=True, timeout=10)
    trust = ssl.create_default_context(cafile=str(root / "fullchain.pem"))

    def request(path, data=None, host=HOST):
        c = http.client.HTTPSConnection("127.0.0.1", edge, context=trust, timeout=4)
        try:
            c.request("GET" if data is None else "POST", path,
                      json.dumps(data).encode() if data is not None else None,
                      headers={"Host": host, "Content-Type": "application/json"})
            r = c.getresponse()
            return r.status, r.headers, r.read()
        finally:
            c.close()

    node = subprocess.Popen(["node", "server.mjs"], env=env, cwd=ROOT,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    proxy = None
    streams = []
    values = [secret, client]
    try:
        proxy = subprocess.Popen(args, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        for _ in range(100):
            try:
                if request("/health")[0] == 200:
                    break
            except OSError:
                pass
            time.sleep(.04)
        else:
            raise AssertionError("Local proxy did not become ready")
        code, headers, body = request("/.well-known/assetlinks.json")
        assert code == 200 and headers["Content-Type"] == "application/json"
        assert json.loads(body)[0]["target"]["package_name"] == "com.weepwood.yuquecapture"
        assert headers["Strict-Transport-Security"] and headers["Cache-Control"] == "no-store"
        assert request("/other")[0] == 404 and request("/health", host="example.invalid")[0] == 421
        assert request("/v1/start", {"padding": "a"*8193})[0] == 413
        print("PASS local TLS, signing descriptor, host, route and body limits")
        verifier = secrets.token_urlsafe(32)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        status, _, body = request("/v1/start", {"challenge": challenge})
        launch = json.loads(body)
        assert status == 200
        status, h, _ = request("/oauth/begin?open=" + launch["open"])
        url = urlsplit(h["Location"])
        assert status == 302 and url.scheme == "https" and url.netloc == "github.com"
        assert url.path == "/login/oauth/authorize" and h["Referrer-Policy"] == "no-referrer"
        query = parse_qs(url.query)
        assert query["redirect_uri"] == ["https://" + HOST + "/oauth/callback"]
        assert query["code_challenge"] == [challenge] and query["client_id"] == [client]
        cookie = h["Set-Cookie"]
        assert all(attr in cookie for attr in ("Secure", "HttpOnly", "SameSite=Lax"))
        values.extend([verifier, challenge, launch["open"], launch["session"], query["state"][0],
                       cookie.split(";")[0].split("=")[1], secrets.token_urlsafe(28)])
        # Never follow the GitHub redirect. Even a known state must fail without the bound cookie.
        denied = request("/oauth/callback?code=" + values[-1] + "&state=" + query["state"][0])
        assert denied[0] == 400 and values[-1].encode() not in denied[2]
        assert request("/v1/exchange", {"session": launch["session"], "verifier": verifier})[0] == 400
        assert request("/v1/refresh", {})[0] == 400
        print("PASS PKCE redirect, browser cookie, denied callback and invalid grants")
    finally:
        if proxy:
            streams.extend(stop(proxy))
        streams.extend(stop(node))
    logs = b"\n".join(streams + [p.read_bytes() for p in (root / "logs").glob("*") if p.is_file()])
    assert all(item.encode() not in logs for item in values)
    assert not (root / "logs/access").read_bytes()
    print("PASS no login data in local process output or proxy logs")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="notes-proxy-") as directory:
        run(Path(directory))
