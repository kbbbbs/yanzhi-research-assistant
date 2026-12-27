"""Run one supplementary P0 live HTTP check with frozen inputs and no network."""
import argparse
import json
from pathlib import Path
import shutil

import launch
import stage


def verify_demo(proof, results, scenario):
    require = launch.require
    policy = {"real-scope":"native-first", "real-default":"auto"}[scenario]
    require(proof["ocrPolicy"] == policy, "unexpected OCR profile")
    demo = proof["realHTTP"]
    pins = [stage.PAPERS[k] for k in ("1706.03762v7.pdf","1706.03762v1.pdf","parmar18a.pdf")]
    for id_field in ("runId", "scopeId"):
        ids = {demo[tag][id_field] for tag in "ABC"}
        require(len(ids)==3 and all(ids),"reused execution or scope")
    parent = None
    original_versions = None
    for tag in "ABC":
        result = demo[tag]
        n = 3 if tag=="B" else 2
        require(result["parentRunId"] == parent and result["adoptable"] == [tag=="B",False,False]
                and all(type(flag) is bool for flag in result["adoptable"]), "parent or adoption mismatch")
        parent = result["runId"]
        versions = {v["sha256"]:v for v in result["versions"]}
        require(len(result["versions"])==n and set(versions)==set(pins[:n])
                and len({v["versionId"] for v in versions.values()})==n
                and all(v["versionId"] and v["workId"] and type(v["parseRev"]) is int and v["parseRev"]>0
                        for v in versions.values()), "unverified PDF versions")
        pair = [versions[key] for key in pins[:2]]
        if tag=="A":
            original_versions = pair
        require(pair==original_versions and pair[0]["workId"]==pair[1]["workId"], "original editions separated")
        if tag=="B":
            followup = versions[pins[2]]
            require(followup["workId"]!=pair[0]["workId"], "followup merged with original")
        require(result["calls"]==0 and result["checked"]==[n]*3
                and sorted(result["originals"])==sorted(pins[:n])
                and result["verdicts"]==["SUPPORTED" if tag=="B" else "INSUFFICIENT",
                                       "INSUFFICIENT","INSUFFICIENT"], "real paper scope drift")
    freeze = demo["restart"]
    require(freeze["unchanged"]==list("ABC") and freeze["sameDraft"] is True
            and freeze["sameExport"] is True and freeze["foreignDraft"]==404, "restart mismatch")
    path = results/"real-B.md"
    write = demo["writing"]
    require(write["cStatus"]==422 and write["cUnchanged"] is True and write["bRevision"]==2
            and write["foreignEvidence"]==write["foreignTicket"]==404
            and path.is_file() and not path.is_symlink() and 0 < path.stat().st_size < 2**20
            and stage.digest(path)==write["markdownSha256"], "writing or export mismatch")
    launch.browser_suite.verify_real_draft(path, demo["B"]["scopeId"], followup)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=("intake", "real-scope", "real-default", "limits"))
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
        if args.scenario in {"real-default","real-scope"}:
            verify_demo(proof,results,args.scenario)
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
