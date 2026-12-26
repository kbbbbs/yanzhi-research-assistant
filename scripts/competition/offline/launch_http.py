"""Run one supplementary P0 live HTTP check with frozen inputs and no network."""
import argparse
import json
from pathlib import Path
import shutil

import launch
import stage


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=("intake", "real-scope", "limits"))
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--papers", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--image", required=True)
    args = parser.parse_args()
    inputs, papers, out = (p.resolve() for p in (args.inputs, args.papers, args.out))
    launch.require(not out.exists() and not any(out.is_relative_to(p) for p in (inputs, papers)),
                   "fresh output directory required")
    source = launch.HERE.parents[2]/"ai-learning-backend/src"
    launch.match_sources(inputs, source)
    launch.require(launch.accept.verify_manifest(papers, inputs/"papers.sha256") == stage.PAPERS, "incorrect paper set")
    launch.check_engine(launch.docker("context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}"))
    out.mkdir(parents=True)
    runner, results = out/"runner", out/"results"
    runner.mkdir()
    results.mkdir()
    for name in ("accept.py", "paper_http_probe.py", "suite.json"):
        shutil.copyfile(launch.HERE/name, runner/name)
    if args.scenario == "limits":
        shutil.copyfile(launch.HERE/"upload_limits.py", runner/"upload_limits.py")
    mounts = {"/runner":runner, "/results":results, "/inputs":inputs, "/papers":papers}
    cmd = launch.create_args(args.image, mounts)
    cmd[-1] = "/runner/paper_http_probe.py"
    if args.scenario != "intake":
        cmd.append("--" + args.scenario)
    cmd[1:1] = ["--cpus", "2"]
    cid = launch.docker(*cmd)
    try:
        spec, = json.loads(launch.docker("inspect", "--type", "container", cid))
        launch.validate(spec, cid, args.image, mounts, scenario=args.scenario)
        launch.docker("start", cid)
        status = launch.docker("wait", cid, timeout=2400)
        launch.require(status == "0", "see results/http-proof.json for failure")
        proof = json.loads((results/"http-proof.json").read_text("utf-8"))
        launch.require(proof["status"] == "PASS" and proof["inputs"] == stage.digest(inputs/"SHA256SUMS"),
                       "missing or inconsistent HTTP proof")
        launch.match_sources(inputs, source)
        receipt = dict(scenario=args.scenario, container=cid, image=args.image, network="none",
                       proof=stage.digest(results/"http-proof.json"), runner=stage.digest(runner/"paper_http_probe.py"),
                       inputs=proof["inputs"])
        if args.scenario == "limits":
            receipt["fixtureRunner"] = stage.digest(runner/"upload_limits.py")
        (out/"verified.json").write_text(json.dumps(receipt, sort_keys=True)+"\n", encoding="utf-8")
    finally:
        launch.docker("rm", "--force", cid)


if __name__ == "__main__":
    main()
