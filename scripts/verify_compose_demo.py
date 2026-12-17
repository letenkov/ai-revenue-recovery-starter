#!/usr/bin/env python3
"""Exercise only an isolated synthetic project, never the developer's demo volumes."""
import json
import os
from pathlib import Path
import secrets
import ssl
import subprocess
from urllib.request import Request, urlopen


ROOT = Path(__file__).resolve().parents[1]
env = dict(os.environ, COMPOSE_PROJECT_NAME="rr-test53-" + secrets.token_hex(8), RR_DEMO_PORT="0")
compose = ["docker", "compose", "-f", "compose.demo.yaml"]


def run(*args, capture=False):
    return subprocess.run(args, cwd=ROOT, env=env, check=True, text=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def up():
    run(*compose, "up", "-d", "--build", "--wait", "--wait-timeout", "150")
    address = run(*compose, "port", "web", "8080", capture=True).strip()
    if not address.startswith("127.0.0.1:"):
        raise ValueError("Expected loopback-only demo")
    return "https://" + address


def read(url, path, token=None):
    headers = {"Authorization": "Bearer " + token} if token else {}
    with urlopen(Request(url + path, headers=headers), timeout=10,
                 context=ssl._create_unverified_context()) as response:
        return response.read()


def snapshot(url, token):
    def api(name):
        return json.loads(read(url, "/api/v1/" + name + "?period=2026-11", token))

    dashboard = api("dashboard")
    findings = api("findings")["items"]
    if (dashboard["potential"] != "117500.00" or len(findings) != 1
            or findings[0]["contractId"] != "C-A" or not findings[0]["evidenceIds"]):
        raise ValueError("Unexpected demo state")
    return dashboard, findings


def main():
    try:
        url = up()
        if b'/app.js' not in read(url, "/index.html") or not read(url, "/app.js"):
            raise ValueError("Missing web application")
        token = run("./scripts/ui.sh", "compose-token", "ANALYST", capture=True).strip()
        if json.loads(read(url, "/api/v1/findings?period=2026-11", token))["items"]:
            raise ValueError("Expected clean database")
        run("./scripts/ui.sh", "compose-demo")
        if not token.startswith("ANALYST-"):
            raise ValueError("Token lacks the UI role prefix")
        if os.environ.get("RR_TEST_COMPOSE_LOGIN") == "1":
            run("node", "frontend/test/compose-login.mjs")
        expected = snapshot(url, token)
        if snapshot(up(), token) != expected:
            raise ValueError("Running stack changed after repeated up")
        run(*compose, "down")
        for mode in ("compose-demo", "compose-token"):
            stopped = subprocess.run(["./scripts/ui.sh", mode], cwd=ROOT, env=env, text=True, capture_output=True)
            if stopped.returncode != 1 or "docker compose -f compose.demo.yaml up" not in stopped.stderr:
                raise ValueError("Expected startup instructions while stopped")
        if snapshot(up(), token) != expected:
            raise ValueError("State changed after down/up")
        print("PASS: clean Compose startup, UI, authenticated API, C-A, repeat up and down/up")
    finally:
        run(*compose, "down", "-v", "--rmi", "local")


if __name__ == "__main__":
    main()
