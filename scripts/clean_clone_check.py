"""Clean-clone start-up check (LOCAL-T002, LOCAL-05): does a fresh clone start and work with only
the documented steps?

1. Stops the local stack (`docker compose down` — volumes and data are kept).
2. Clones the committed state into a temporary folder (untracked or uncommitted files cannot help).
3. Follows the README: `cp .env.example .env`, `docker compose up --build --wait`, under a separate
   Compose project name so it gets fresh volumes and network.
4. Runs the Playwright suite against it (registration, email, booking, waitlist, admin, axe).
5. Removes the clean stack and its volumes, then restarts the original stack.

Usage (repository root):  python scripts/clean_clone_check.py
"""
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROJECT = "sbclean"
PLAYWRIGHT_IMAGE = "mcr.microsoft.com/playwright:v1.64.0-noble"


def run(cmd, cwd, check=True, timeout=None):
    print("$", " ".join(cmd))
    started = time.time()
    result = subprocess.run(cmd, cwd=cwd, timeout=timeout)
    print(f"  -> exit {result.returncode} ({time.time() - started:.0f} s)")
    if check and result.returncode != 0:
        raise SystemExit(result.returncode)
    return result.returncode


def main():
    tmp = Path(tempfile.mkdtemp(prefix="smart-booking-clean-"))
    clone = tmp / "smart-booking"
    e2e_exit = None
    try:
        run(["docker", "compose", "down"], ROOT)
        run(["git", "clone", "--quiet", "--no-hardlinks", str(ROOT), str(clone)], ROOT)
        shutil.copyfile(clone / ".env.example", clone / ".env")
        run(["docker", "compose", "-p", PROJECT, "up", "--build", "--wait"], clone, timeout=1800)
        e2e_exit = run(["docker", "run", "--rm", "--network", f"{PROJECT}_default", "--ipc=host",
                        "-v", f"{clone / 'tests' / 'e2e'}:/e2e", "-w", "/e2e",
                        "-e", "EDGE_HOST=frontend:8080", "-e", "API_URL=http://frontend:8080",
                        "-e", "MAILPIT_URL=http://mailpit:8025", "-e", "CI=1",
                        PLAYWRIGHT_IMAGE, "sh", "-c", "npm ci --no-fund --no-audit && npx playwright test"],
                       clone, check=False, timeout=1800)
    finally:
        if clone.exists():
            run(["docker", "compose", "-p", PROJECT, "down", "-v"], clone, check=False)
        run(["docker", "compose", "up", "-d", "--wait"], ROOT, check=False)
        shutil.rmtree(tmp, ignore_errors=True)
    print("CLEAN CLONE CHECK", "PASS" if e2e_exit == 0 else "FAIL")
    sys.exit(0 if e2e_exit == 0 else 1)


if __name__ == "__main__":
    main()
