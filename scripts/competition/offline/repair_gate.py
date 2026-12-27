"""Rebuild from current source and audited local dependencies, then run five isolated checks."""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
from uuid import uuid4
import zipfile

import accept
import browser_suite
import launch
import launch_http
import resume
import stage

REPO = launch.HERE.parents[2]
UI = "sha256:81f542d86a24733b15f8a9a1b7bd6866a36da35b50b0f8da8d967f741aaf93ee"
JAVA = "sha256:4263a85aaadf2b386ea68c1673c5591e7f0ec8000e791fa9be8685e30894cfc8"
DEPENDENCIES = "5d667f1c96e7889f3199823b876d8b6c18c8eb41ec2424df01d4c3c9b6f41a60"
SCENARIOS = ("real-default", "real-scope", "intake", "limits")


def source_receipt():
    paths = [REPO/"research.compose.yml", REPO/"research.env.example",
             launch.HERE/"suite.json", launch.HERE/"OfflineSuite.java"]
    paths.extend(launch.HERE.glob("*.py"))
    return {p.relative_to(REPO).as_posix(): stage.digest(p) for p in paths}


def manifest(folder):
    stage.manifest(folder/"SHA256SUMS", {
        p.relative_to(folder).as_posix():stage.digest(p) for p in folder.rglob("*") if p.is_file()
    })


def prepare(kit, base):
    bundle = kit/"inputs.zip"
    launch.require(not bundle.is_symlink() and stage.digest(bundle)==DEPENDENCIES, "unexpected offline environment")
    launch.require(not base.exists() and not base.is_relative_to(REPO)
                   and not base.is_relative_to(kit), "use a fresh external directory")
    baseline=source_receipt()
    base.mkdir(parents=True)
    inputs, http, papers = (base/n for n in ("inputs","http","papers"))
    policy = json.loads((launch.HERE/"suite.json").read_text("utf-8"))
    # Supply only fixed dependencies from the previous delivery. Never import research
    # bytecode, Java/JS source, reports, local settings or launcher code from the kit.
    with zipfile.ZipFile(bundle) as archive:
        lock=(REPO/"research-frontend/package-lock.json").read_bytes()
        launch.require(archive.read("inputs/ui/package-lock.json").replace(b"\r\n",b"\n")==
                       lock.replace(b"\r\n",b"\n"),"UI dependency lock changed")
        for entry in archive.infolist():
            if not entry.filename.startswith(("papers/","inputs/lib/","inputs/classes/com/cupk/aiacademy/",
                                               "inputs/ui-runtime/")):
                continue
            dest=base/entry.filename
            launch.require(dest.resolve().is_relative_to(base),"unsafe kit entry")
            dest.parent.mkdir(parents=True,exist_ok=True)
            with archive.open(entry) as src,dest.open("xb") as out:
                shutil.copyfileobj(src,out)
    stage.manifest(inputs/"papers.sha256",stage.PAPERS)
    launch.require(accept.verify_manifest(papers,inputs/"papers.sha256")==stage.PAPERS,"paper mismatch")
    app=REPO/"ai-learning-backend/src"
    for name in policy["resources"]:
        if name=="application-research.yml":
            resource=app/"main/resources"/name
            from hashlib import sha256
            launch.require(sha256(resource.read_bytes().replace(b"\r\n",b"\n")).hexdigest()==stage.CONFIG_SHA,
                           "application defaults changed, review required")
        else:
            launch.require(re.fullmatch(r"(research|verification)/[\w./-]+\.(json|txt|zip)",name)
                           and ".." not in name, "unknown test resource")
            resource=app/"test/resources"/name
        stage.copy(resource,inputs/"classes"/name,app)
    for kind in ("main","test"):
        root=app/kind/"java"
        for source in (root/"com/cupk/research").rglob("*.java"):
            stage.copy(source,inputs/"sources"/kind/source.relative_to(root),root)
    for name in ("chart_worker.py","pdf_tables.py"):
        stage.copy(REPO/"research-worker"/name,inputs/"research-worker"/name,REPO/"research-worker")
    for name in ("lib","classes","sources","research-worker"):
        shutil.copytree(inputs/name,http/name)
    shutil.copyfile(inputs/"papers.sha256",http/"papers.sha256")
    browser_suite.freeze(REPO/"research-frontend",inputs/"ui")
    manifest(http)
    manifest(inputs)
    verify_source(base,baseline)
    (base/"source.json").write_text(json.dumps(baseline,indent=2),encoding="utf-8")
    return baseline


def verify_source(base,baseline):
    policy=json.loads((launch.HERE/"suite.json").read_text("utf-8"))
    launch.require(source_receipt()==baseline, "runner or compose changed during acceptance")
    for name in ("http","inputs"):
        folder=base/name
        accept.check_inputs(folder,base/"papers",policy)
        launch.match_sources(folder,REPO/"ai-learning-backend/src")
        for worker in ("chart_worker.py","pdf_tables.py"):
            launch.require(stage.digest(folder/"research-worker"/worker)==stage.digest(REPO/"research-worker"/worker),
                           "worker drift")
        for resource in policy["resources"]:
            kind="main" if resource=="application-research.yml" else "test"
            launch.require(stage.digest(folder/"classes"/resource)==
                           stage.digest(REPO/"ai-learning-backend/src"/kind/"resources"/resource),"resource drift")
    browser_suite.match(REPO/"research-frontend",base/"inputs/ui")


def verify_artifacts(base, name, item, proof):
    """Re-read the evidence after all five containers finish, before issuing the summary."""
    results = base/name/"results"
    runner = base/name/"runner"
    common = ["accept.py","suite.json"]
    scripts = ["OfflineSuite.java","browser_suite.py"] if name=="suite" else ["paper_http_probe.py"]
    if name=="limits":
        scripts.append("upload_limits.py")
    for script in common+scripts:
        path = runner/script
        launch.require(not path.is_symlink() and stage.digest(path)==stage.digest(launch.HERE/script),
                       "acceptance runner changed")
    if name=="suite":
        data=json.loads((results/"summary.json").read_text("utf-8"))
        launch.require(all(item.get(key)==value for key,value in data.items())
                       and data["status"]=="PASS" and data["stage"]=="complete"
                       and data["interfaces"]==["lo"] and data["default_route"] is False and data["java_exit"]==0
                       and data["policy_sha256"]==stage.digest(launch.HERE/"suite.json")
                       and item["paper_proof_sha256"]==stage.digest(results/"t06.json"),
                       "suite summary or isolation evidence changed")
        policy=json.loads((launch.HERE/"suite.json").read_text("utf-8"))
        classes=accept.check_inputs(base/"inputs",base/"papers",policy)
        totals=accept.validate_results((results/"tests.tsv").read_text("utf-8"),classes,policy["minimum_tests"])
        launch.require(all(data[key]==value for key,value in totals.items()),"JUnit totals changed")
        launch.verify_papers(json.loads((results/"t06.json").read_text("utf-8")))
        browser_suite.verify_receipt(data,results)
        return
    launch.require(proof["inputs"]==item["inputs"] and item["runner"]==stage.digest(runner/"paper_http_probe.py")
                   and proof["accounts"]==dict(concurrent=[200,409],wrongPassword=401,foreignProject=404,unsigned=401),
                   "missing HTTP inputs, account checks or probe")
    if name in ("real-scope","real-default"):
        launch_http.verify_demo(proof,results,name)
    elif name=="limits":
        launch.require(item["fixtureRunner"]==stage.digest(runner/"upload_limits.py")
                       and proof["boundaries"]["requestOver"]["status"]==413
                       and proof["boundaries"]["requestOver"]["entityBytes"]==500_000_001
                       and proof["boundaries"]["requestOver"]["chunked"] is True
                       and proof["boundaries"]["requestOver"]["counts"]==[0,0]
                       and proof["boundaries"]["requestExact"]["status"]==200
                       and proof["boundaries"]["requestExact"]["entityBytes"]==500_000_000
                       and proof["selection"]["compare"] and proof["selection"]["ask"],"limits evidence missing")
    elif name=="intake":
        launch.require(proof["scan"]["page12"]=="FAILED" and proof["scan"]["status"]=="PARTIAL"
                       and proof["book"]["pages"]==541 and proof["book"]["status"]=="READY"
                       and proof["restart"]["sameOriginal"] is True,"intake evidence missing")


def join(base):
    summary={}
    ids=set()
    for name in ("suite",*SCENARIOS):
        directory=base/name
        receipt=directory/"verified.json"
        item=json.loads(receipt.read_text("utf-8"))
        cid=item["container"]
        launch.require(re.fullmatch("[a-f0-9]{64}",cid) and cid not in ids, "reused or missing container")
        ids.add(cid)
        if name=="suite":
            launch.require(item["image"]==UI and item["network_mode"]=="none" and item["full_stack"] is True
                           and item["inputs_sha256"]==stage.digest(base/"inputs/SHA256SUMS"),
                           "unverified full-stack receipt")
            proof=item
        else:
            path=directory/"results/http-proof.json"
            launch.require(item["image"]==JAVA and item["network"]=="none" and item["scenario"]==name
                           and item["inputs"]==stage.digest(base/"http/SHA256SUMS")
                           and item["proof"]==stage.digest(path),"unverified HTTP receipt")
            proof=json.loads(path.read_text("utf-8"))
        launch.require(proof["status"]=="PASS" and proof["stage"]=="complete", "incomplete stage")
        verify_artifacts(base,name,item,proof)
        summary[name]=dict(container=cid,receipt=stage.digest(receipt))
    return summary


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kit",type=Path,required=True,help="extracted 3989c8b8 environment directory")
    parser.add_argument("--out",type=Path,default=REPO.parent/"work"/("qa-"+uuid4().hex[:8]))
    parser.add_argument("--prepare-only",action="store_true",help="check local source and assets without Docker")
    args=parser.parse_args()
    base=args.out.resolve()
    print("Run directory",base,flush=True)
    if not args.prepare_only:
        for image in (JAVA,UI):
            error=resume.preflight(image)
            if error:
                raise SystemExit(error)
    baseline=prepare(args.kit.resolve(),base)
    if args.prepare_only:
        print("PREPARED_ONLY. No application or browser started.")
        return
    common=["--papers",str(base/"papers")]
    launch.main([*common,"--image",UI,"--inputs",str(base/"inputs"),"--with-ui","--out",str(base/"suite")])
    for name in SCENARIOS:
        subprocess.run([sys.executable,"-B",str(launch.HERE/"launch_http.py"),name,*common,
                        "--image",JAVA,"--inputs",str(base/"http"),"--out",str(base/name)],check=True)
    verify_source(base,baseline)
    evidence=join(base)
    with (base/"repair-verified.json").open("x",encoding="utf-8") as out:
        json.dump(dict(status="PASS",stages=evidence,source=stage.digest(base/"source.json")),out,indent=2)
    print("PASS",base/"repair-verified.json")


if __name__=="__main__":
    main()
