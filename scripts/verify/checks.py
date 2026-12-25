"""HTTP checks against the stack started by run.sh. Standard library only.

Tokens and passwords are generated per run and never printed.
"""
import base64
import hmac
import json
import secrets
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = "http://127.0.0.1:18080"
COMPOSE = [
    "docker", "compose", "-p", "appsec-verify", "--env-file", ".env.verify",
    "-f", "docker-compose.yml", "-f", "scripts/verify/compose.verify.yml",
]
AUDIT = "/api/v1/audit-events/recent"
PROMETHEUS = "http://127.0.0.1:19090"
failures = 0


def compose(*args):
    done = subprocess.run([*COMPOSE, *args], cwd=ROOT, capture_output=True,
                          text=True, encoding="utf-8", errors="replace")
    if done.returncode:
        raise RuntimeError(f"docker compose {args[0]} failed: {done.stderr.strip()}")
    return done.stdout


def call(method, path, token=None, body=None, timeout=15, base=BASE):
    """Return (status, headers, parsed JSON or raw text)."""
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode() if body is not None else None
    request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=timeout)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read().decode("utf-8", "replace")
        try:
            parsed = json.loads(raw)
        except ValueError:
            parsed = raw
        return response.status, response.headers, parsed


def new_user(prefix):
    user = {"username": f"{prefix}_{secrets.token_hex(4)}", "password": secrets.token_urlsafe(16)}
    status, _, session = call("POST", "/api/v1/auth/register", body=user)
    if status != 201:
        raise RuntimeError(f"register returned {status}")
    return user, session


def reset_counters():
    """Clear rate-limit counters. Only touches the Redis of this Compose project."""
    compose("exec", "-T", "redis", "redis-cli", "FLUSHALL")


def expect(name, actual, wanted):
    global failures
    ok = actual == wanted
    failures += not ok
    print(f"{'PASS' if ok else 'FAIL'}  {name}: {actual}" + ("" if ok else f", expected {wanted}"))


def b64(value):
    return base64.urlsafe_b64encode(json.dumps(value).encode()).rstrip(b"=").decode()


def me(token=None):
    return call("GET", "/api/v1/users/me", token)[0]


def check_register_and_login():
    user, session = new_user("alice")
    expect("register gives role USER", session["role"], "USER")
    expect("duplicate username", call("POST", "/api/v1/auth/register", body=user)[0], 409)
    short = {"username": "short_pw", "password": "123"}
    expect("short password", call("POST", "/api/v1/auth/register", body=short)[0], 400)
    status, _, session = call("POST", "/api/v1/auth/login", body=user)
    expect("login", status, 200)
    wrong = {**user, "password": "not-the-password"}
    expect("login with wrong password", call("POST", "/api/v1/auth/login", body=wrong)[0], 401)
    expect("profile with valid JWT", me(session["token"]), 200)
    return session["token"]


def check_invalid_jwt(token):
    header, payload, signature = token.split(".")
    claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    forged = b64({**claims, "role": "ADMIN"})
    expect("no JWT", me(), 401)
    expect("malformed JWT", me("not.a.jwt"), 401)
    expect("JWT with edited claims", me(f"{header}.{forged}.{signature}"), 401)
    expect("JWT with alg=none", me(f"{b64({'alg': 'none'})}.{payload}."), 401)


def check_roles(token):
    admin, session = new_user("admin")
    expect("admin area without JWT", call("GET", "/api/v1/admin")[0], 401)
    expect("admin area as USER", call("GET", "/api/v1/admin", token)[0], 403)
    expect("user list as USER", call("GET", "/api/v1/admin/users", token)[0], 403)
    expect("audit events as USER", call("GET", AUDIT, token)[0], 403)
    expect("actuator metrics as USER", call("GET", "/actuator/metrics", token)[0], 403)
    # There is no seeded admin. The username is generated above, so it is safe to inline.
    compose("exec", "-T", "postgres", "psql", "-U", "appsec", "-d", "appsec", "-c",
            f"UPDATE users SET role = 'ADMIN' WHERE username = '{admin['username']}'")
    expect("admin area as ADMIN", call("GET", "/api/v1/admin", session["token"])[0], 200)
    expect("user list as ADMIN", call("GET", "/api/v1/admin/users", session["token"])[0], 200)
    expect("audit events as ADMIN", call("GET", AUDIT, session["token"])[0], 200)


def refresh(session):
    return call("POST", "/api/v1/auth/refresh", body={"refreshToken": session["refreshToken"]})[0]


def check_logout():
    reset_counters()
    _, session = new_user("carol")
    expect("logout", call("POST", "/api/v1/auth/logout", session["token"])[0], 204)
    expect("access token after logout", me(session["token"]), 401)
    expect("refresh token after logout", refresh(session), 401)


def check_password_change():
    user, session = new_user("dave")
    new = secrets.token_urlsafe(16)
    body = {"currentPassword": user["password"], "newPassword": new, "confirmPassword": new}
    expect("password change", call("PATCH", "/api/v1/users/me/password", session["token"], body)[0], 204)
    expect("refresh token after password change", refresh(session), 401)


def totp(secret, offset=0):
    """RFC 6238 code, written here so that the API is not checked against its own code."""
    key = base64.b32decode(secret + "=" * (-len(secret) % 8))
    step = int(time.time()) // 30 + offset
    digest = hmac.new(key, struct.pack(">Q", step), "sha1").digest()
    start = digest[-1] & 15
    return f"{(struct.unpack('>I', digest[start:start + 4])[0] & 0x7fffffff) % 1000000:06d}"


def check_two_factor():
    reset_counters()
    user, session = new_user("erin")
    path = "/api/v1/users/me/2fa/"
    status, _, setup = call("POST", path + "setup", session["token"], {"password": user["password"]})
    expect("2FA setup", status, 200)
    body = {"code": totp(setup["secret"])}
    expect("2FA confirm", call("POST", path + "confirm", session["token"], body)[0], 200)
    _, _, first = call("POST", "/api/v1/auth/login", body=user)
    expect("password alone gives no tokens", sorted(first), ["twoFactorToken"])
    expect("two-factor token as JWT", me(first["twoFactorToken"]), 401)
    # The current code was spent by the setup, so the next one is used.
    body = {"twoFactorToken": first["twoFactorToken"], "code": totp(setup["secret"], 1)}
    status, _, session = call("POST", "/api/v1/auth/2fa/verify", body=body)
    expect("login with second factor", status, 200)
    expect("profile after second factor", me(session.get("token")), 200)
    expect("same code again", call("POST", "/api/v1/auth/2fa/verify", body=body)[0], 401)


def check_sessions():
    reset_counters()
    user, first = new_user("frank")
    _, _, second = call("POST", "/api/v1/auth/login", body=user)
    path = "/api/v1/users/me/sessions"
    status, _, sessions = call("GET", path, first["token"])
    expect("session list", (status, len(sessions)), (200, 2))
    # Most recent first, so this is the second login.
    other = f"{path}/{sessions[0]['id']}"
    _, stranger = new_user("grace")
    expect("close the session of another user", call("DELETE", other, stranger["token"])[0], 404)
    expect("close own session", call("DELETE", other, first["token"])[0], 204)
    expect("refresh token of the closed session", refresh(second), 401)
    expect("refresh token of the other session", refresh(first), 200)


def check_metrics():
    expect("scrape without credentials", call("GET", "/actuator/prometheus")[0], 401)
    # Prometheus scrapes every 15 s, and its first attempt can happen before the API has started.
    # "down" is only a failure if it lasts for more than two scrapes.
    health = None
    for _ in range(40):
        targets = call("GET", "/api/v1/targets", base=PROMETHEUS)[2]["data"]["activeTargets"]
        health = targets[0]["health"] if targets else None
        if health == "up":
            break
        time.sleep(1)
    expect("Prometheus target", health, "up")


def check_rate_limit():
    reset_counters()
    pings = [call("GET", "/api/v1/ping") for _ in range(31)]
    expect("first 30 pings", {status for status, _, _ in pings[:30]}, {200})
    expect("ping 31", pings[30][0], 429)
    expect("429 has Retry-After", pings[30][1]["Retry-After"] is not None, True)
    guess = {"username": "nobody_here", "password": "wrong-password"}
    logins = [call("POST", "/api/v1/auth/login", body=guess)[0] for _ in range(6)]
    expect("six login attempts", logins, [401] * 5 + [429])


def check_redis_outage():
    compose("stop", "redis")
    try:
        start = time.monotonic()
        expect("ping while Redis is down", call("GET", "/api/v1/ping")[0], 200)
        expect("answered in under 5 s", time.monotonic() - start < 5, True)
    finally:
        compose("start", "redis")


def main():
    reset_counters()
    token = check_register_and_login()
    check_invalid_jwt(token)
    check_roles(token)
    check_logout()
    check_password_change()
    check_two_factor()
    check_sessions()
    check_metrics()
    check_rate_limit()
    check_redis_outage()
    print(f"\n{failures} failed" if failures else "\nAll checks passed")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
