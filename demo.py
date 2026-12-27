"""Shows a broken payment schedule being repaired while the scheduler keeps running.

    python3 demo.py          # needs Docker with Compose; the first build takes a while
    python3 demo.py --stop   # stops the demo and deletes its data

All payments are synthetic. The services' clocks are moved to 4 January 2027, a few minutes before many payments are
due. The demo has its own Compose project and data, but uses ports 5432, 8080, 8081 and 9094.
"""
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent
COMPOSE = ["docker", "compose", "-p", "rebase-demo", "-f", str(ROOT / "docker-compose.yml")]
START = datetime(2027, 1, 4, 15, 52, tzinfo=timezone.utc)
SCHEDULER, MIGRATOR = "http://127.0.0.1:8080", "http://127.0.0.1:8081"


def run(*command, env=None):
    done = subprocess.run(command, cwd=ROOT, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if done.returncode:
        sys.exit(f"{done.stdout}\nThis failed: {' '.join(command)}")


def call(base, path, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(base + path, data, headers), timeout=30) as answer:
            return json.load(answer)
    except urllib.error.HTTPError as e:
        sys.exit(f"{path} answered {e.code}: {e.read().decode(errors='replace')}")


def wait(what, get, done, seconds=180):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        value = get()
        if done(value):
            return value
        time.sleep(1)
    sys.exit(f"Gave up after {seconds} s waiting for {what}. Last answer: {value}")


def show(title, migration):
    print(f"\n{title}: {migration['status']}")
    for state, n in sorted(migration["counts"].items()):
        if n:
            print(f"  {state:<13}{n:>6}")


def main():
    # Made fresh each time and never written to disk. Both exist only for this demo's containers.
    env = os.environ | {"REBASE_DB_PASSWORD": secrets.token_hex(32), "REBASE_JWT_SECRET": secrets.token_hex(32),
                        "SPRING_PROFILES_ACTIVE": "dev"}
    down = [*COMPOSE, "down", "-v", "--remove-orphans"]
    if "--stop" in sys.argv:
        run(*down, env=env)
        return

    print("Building. The first time downloads Java and every library.", flush=True)
    for service in ("scheduler", "migrator"):  # one at a time, to spare small machines
        run(*COMPOSE, "build", "-q", service, env=env)
    run("docker", "build", "-q", "--build-arg", "MODULE=seed", "-t", "rebase-demo-seed", ".")

    print("Starting PostgreSQL, Kafka, the scheduler and the migrator, then adding 5,000 payments.", flush=True)
    run(*down, env=env)
    env["REBASE_CLOCK_OFFSET"] = f"PT{int((START - datetime.now(timezone.utc)).total_seconds())}S"
    run(*COMPOSE, "up", "-d", "--wait", env=env)
    run("docker", "run", "--rm", "--network", "rebase-demo_default", "-e", "REBASE_DB_PASSWORD",
        "-e", "REBASE_DB_USER=rebase", "-e", "REBASE_DB_URL=jdbc:postgresql://postgres:5432/rebase",
        "rebase-demo-seed", "--rows", "5000", "--key", "/tmp/unused.csv", env=env)

    token = call(SCHEDULER, "/api/v1/dev/token", {"subject": "demo", "role": "operator"})["accessToken"]
    created = call(MIGRATOR, "/api/v1/migrations", {"name": "demo", "fromTzdb": "2025c", "toTzdb": "2026f"}, token)
    path = f"/api/v1/migrations/{created['id']}"

    def current():
        return call(MIGRATOR, path, token=token)

    show("1. Dry run. Nothing has moved yet", wait("the scan", current, lambda m: m["status"] != "SCANNING"))
    call(MIGRATOR, path + "/start", {"percent": 1}, token)
    show("2. Trial on about 1% of payments", wait("the trial", current, lambda m: m["status"] != "RUNNING"))
    call(MIGRATOR, path + "/start", {"percent": 100}, token)
    unsettled = ("PLANNED", "CLAIMED", "MOVED")
    last = wait("the rest", current, lambda m: m["status"] != "RUNNING" or not any(m["counts"].get(s) for s in unsettled))
    show("3. Everything clear has moved", last)
    if last["status"] == "PAUSED":
        sys.exit(f"The migration paused itself: {last['pauseReason']}")

    print("\nThree of the moved payments, in UTC:")
    for row in call(MIGRATOR, path + "/rows?state=VERIFIED&limit=3", token=token)["items"]:
        print(f"  {row['oldDueAt']} -> {row['proposedDueAt']}  {row['reason']}")
    waiting = last["counts"].get("NEEDS_REVIEW", 0)
    if waiting:
        print(f"\n{waiting} payments are unclear, so they keep their time until a person decides.")
        print("Decide in the console: npm ci --prefix console && npm run dev --prefix console")
    print("\nStop and delete the demo: python3 demo.py --stop")


if __name__ == "__main__":
    main()
