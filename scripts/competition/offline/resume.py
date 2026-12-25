"""Inspect the local Docker engine, then optionally run the full offline suite."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
from uuid import uuid4

import browser_suite
import launch
import stage

REPO = Path(__file__).resolve().parents[3]
ID = re.compile(r"sha256:[a-f0-9]{64}")
M2 = (Path.home()/".m2/repository").resolve()


def check_inputs(work, policy):
    papers = work/"papers"
    if {p.name for p in papers.iterdir()} != set(stage.PAPERS):
        raise ValueError("unexpected paper directory")
    for name, expected in stage.PAPERS.items():
        path = papers/name
        if path.is_symlink() or not path.is_file() or stage.digest(path) != expected:
            raise ValueError("wrong paper")
    jars = stage.cache_jars(work.parent/"research-args", M2, policy)
    shared = REPO/"ai-learning-backend/target/classes/com/cupk/aiacademy"
    if not any(shared.rglob("*.class")):
        raise ValueError("missing shared classes")
    front = browser_suite.files(REPO/"research-frontend")
    print(f"Reviewed local inputs: papers={len(stage.PAPERS)}, jars={len(jars)}, UI files={len(front)}")


def preflight(image):
    if image is not None and not ID.fullmatch(image):
        return "IMMUTABLE_ID_REQUIRED"
    try:
        host = launch.docker("context","inspect","desktop-linux","--format","{{.Endpoints.docker.Host}}")
        launch.check_engine(host)
        if launch.docker("version","--format","{{.Server.Os}}") != "linux":
            return "LINUX_ENGINE_REQUIRED"
        if image is None:
            ids = launch.docker("image","ls","--no-trunc","--quiet").splitlines()
            cached = sorted({line for line in ids if ID.fullmatch(line)})
            for item in cached:
                print(item)
            return "SELECT_LOCAL_IMAGE" if cached else "IMAGE_NOT_CACHED"
        records = json.loads(launch.docker("image","inspect",image))
        if (len(records) != 1 or records[0]["Id"] != image or records[0]["Os"] != "linux"):
            return "IMAGE_MISMATCH"
    except FileNotFoundError:
        return "DOCKER_CLI_MISSING"
    except PermissionError:
        return "ENGINE_ACCESS_DENIED"
    except subprocess.CalledProcessError as exc:
        message = str(exc.stderr).lower()
        if any(s in message for s in ("permission denied","access is denied","拒绝访问")):
            return "ENGINE_ACCESS_DENIED"
        if "no such image" in message or "no such object" in message:
            return "IMAGE_NOT_CACHED"
        return "ENGINE_UNAVAILABLE"
    except (OSError, subprocess.TimeoutExpired):
        return "ENGINE_UNAVAILABLE"
    except (ValueError, KeyError, TypeError):
        return "LOCAL_CONTEXT_REQUIRED"
    return None


def run(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, default=REPO.parent/"work/docker-goal")
    parser.add_argument("--image", help="reviewed local Linux image, full sha256:... ID")
    parser.add_argument("--check", action="store_true", help="read-only. Omitting the ID lists cached IDs only")
    args = parser.parse_args(argv)
    if not args.check and not args.image:
        return "IMMUTABLE_ID_REQUIRED"
    error = preflight(args.image)
    if error:
        return error
    work = args.work.resolve()
    try:
        policy = json.loads((launch.HERE/"suite.json").read_text("utf-8"))
        check_inputs(work, policy)
    except (OSError, ValueError, KeyError):
        return "INPUTS_INCOMPLETE"
    if args.check:
        return "PREFLIGHT_ONLY"
    directory = work/("accept-"+uuid4().hex)
    inputs, papers, out = directory/"inputs", work/"papers", directory/"run"
    print("Run directory:", directory, flush=True)
    stage.prepare(REPO, work.parent/"research-args", inputs, papers, None, M2, policy, with_ui=True)
    launch.main(["--image", args.image, "--with-ui", "--inputs", str(inputs),
                 "--papers", str(papers), "--out", str(out)])
    return "VERIFIED"


if __name__ == "__main__":
    status = run()
    print(status)
    sys.exit(0 if status in ("SELECT_LOCAL_IMAGE","PREFLIGHT_ONLY","VERIFIED") else 1)
