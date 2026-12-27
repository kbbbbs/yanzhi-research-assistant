"""Recheck the recorded P0-7 controlled follow-up without a network or a live service.

Run with Python 3.10+. The caller supplies the evidence/ folder from the handoff.
Independent runs have independent IDs. Never borrow a run, response, or revision
from a different test to fill in missing data.
"""
import argparse
import hashlib
import json
from pathlib import Path


class AuditFailure(ValueError):
    """A required receipt is incomplete or inconsistent."""


def require(ok, msg):
    if not ok:
        raise AuditFailure(msg)


def read_bundle(directory):
    def load(rel):
        return json.loads((directory / rel).read_bytes())

    files = {
        "run": "d06/p03-run.json", "restart": "d06/restart.json",
        "early": "early/early.json", "earlyPair": "early/pair.json",
        "pair": "pair/pair.json", "faults": "branches/branches.json",
        "limits": "d07/d07.json",
        "joint": "joint/joint.json", "jointPair": "joint/pair.json",
        "draft": "joint/joint-confirmed.json", "copy": "joint/joint-copy.json",
        "review": "joint/joint-review.json", "rerun": "joint/joint-rerun-preview.json",
    }
    result = {label: load(path) for label, path in files.items()}
    result["requests"] = [json.loads(line) for line in
                          (directory / "d06/requests.jsonl").read_bytes().splitlines()]
    result["fixtures"] = {name: (directory / f"fixtures/{name}.txt").read_bytes()
                          for name in ("D0", "D1", "D2", "D2B")}
    result["verified"] = (directory / "joint/P07-verified.md").read_text(encoding="utf8")
    result["work"] = (directory / "joint/P07-work.md").read_text(encoding="utf8")
    return result


def decisions(rows, effect):
    expected = ["SUPPORTED", "SUPPORTED", "INSUFFICIENT", "SUPPORTED", effect, "SUPPORTED"]
    require([d["stage"] for d in rows] == ["INITIAL"] * 3 + ["FINAL"] * 3, "D06 stages")
    require([d["verdict"] for d in rows] == expected, "D06 decisions")
    require([d["checkedCount"] for d in rows] == [2, 2, 2, 3, 3, 3], "D06 coverage")
    require([d["totalCount"] for d in rows] == [2, 2, 2, 3, 3, 3], "D06 denominators")
    require([d["adoptable"] for d in rows] == [False] * 3 + [True, False, True], "D06 write permissions")
    keys = [(d["claimId"], d["claimRev"]) for d in rows]
    require(len(set(keys[:3])) == 3 and keys[:3] == keys[3:], "questions changed during follow-up")
    return {key for key, _ in keys[:3]}


def events(run):
    rows = run["events"]
    require(rows and all(row["runId"] == run["runId"] for row in rows), "foreign event")
    require([row["seq"] for row in rows] == list(range(1, run.get("lastSeq", len(rows)) + 1)),
            "event sequence is incomplete or duplicated")


def check_pair(pair, hashes):
    ids = {pair["parent"]}
    for name, effect in (("D2", "CONFLICT"), ("D2B", "INCOMPARABLE")):
        trial = pair[name]
        state = trial["state"]
        require(state["parentRunId"] == pair["parent"] and state["runId"] not in ids,
                "pair must have two independent children")
        ids.add(state["runId"])
        require(state["status"] == "SUCCEEDED" and trial["scope"] != trial["initialScope"], "paired run")
        require(trial["versions"][:2] == pair["initial"], "different initial selection")
        require([v["sha256"] for v in trial["versions"]] == [hashes["D0"], hashes["D1"], hashes[name]],
                "wrong response document")
        require(trial["requests"][-1]["sha256"] == hashes[name] and
                [r["request"] for r in trial["requests"]] == ["/search", "/D2"] and
                trial["requests"][0]["term"] == "audio local attention", "unexpected paired request")
        events(state)
        decisions(trial["decisions"], effect)
    narrow = pair["narrow"]
    require([r["decision"]["verdict"] for r in narrow] == ["SUPPORTED", "REFUTED"], "narrow alternative")
    require(all(r["parent"] == pair["D2"]["state"]["runId"] and r["requests"] == 0 for r in narrow),
            "narrow alternative must reuse the confirmed sources")


def check_faults(rows):
    expected = {
        # state, attempt, network requests, paper count
        "disabled": ("SUCCEEDED", 1, 0, 2), "duplicate": ("SUCCEEDED", 1, 1, 2),
        "denied": ("PARTIAL", 2, 1, 2), "transient": ("SUCCEEDED", 1, 3, 3),
        "timeout": ("PARTIAL", 1, 2, 2), "cancel": ("CANCELLED", 1, 2, 2),
        "restart": ("WAITING_INPUT", 1, 2, 2),
    }
    require(len(rows) == len(expected) and {item["scenario"] for item in rows} == set(expected),
            "missing or duplicated fault scenario")
    for test in rows:
        tag, run = test["scenario"], test["run"]
        actual = (run["status"], run["attempt"], len(test["requests"]), test["papers"])
        require(actual == expected[tag], "fault result: " + tag)
        events(run)
        cost = run["budget"]
        require(cost["requests"] == actual[2] == cost.get("sourceRequests", 0) + cost.get("downloadRequests", 0),
                "unaccounted provider request: " + tag)
        require(cost["additions"] == actual[3] - 2, "paper count: " + tag)


def check_joint(data, hashes):
    joint, pair, draft = data["joint"], data["jointPair"], data["draft"]
    review, fork, preview = data["review"], data["copy"], data["rerun"]
    check_pair(pair, hashes)
    test = pair["D2"]
    require(joint["status"] == "PASS" and joint["oldRunId"] == joint["parent"] ==
            preview["runId"] == test["state"]["runId"] != joint["newRunId"], "wrong rerun lineage")
    require(joint["s0"] == test["initialScope"] != test["scope"] == joint["s1"] ==
            draft["scopeId"] == review["scopeId"] == preview["scopeId"], "draft must bind published S1")
    require(joint["rejected"] == [[422, "NOT_ADOPTABLE"]] * 2 and joint["included"] == 2
            and joint["selected"] == [1, 3] and draft["draftRev"] == 2, "mixed write or wrong revision")
    texts = [row["sentence"] for row in test["decisions"] if row["adoptable"]]
    require([line["text"] for line in draft["lines"]] == texts and draft["references"] and
            all(line["status"] == "VERIFIED" and line["evidenceIds"] for line in draft["lines"]),
            "unconfirmed or changed statement")
    require(draft["scopeId"] in data["verified"] and all(data["verified"].count(t) == 1 for t in texts),
            "export missing confirmed text")
    require(review["status"] == joint["review"] == "UNVERIFIED" and joint["conflict"] and
            review["externalCalls"] == 0 and "冲突" in review["body"] and
            any("冲突" in section["disagreement"] for section in review["components"]), "conflict lost")
    require(preview["canRun"] and not preview["externalSearch"] and len(preview["kept"]) == 3 and
            not preview["changed"] and not preview["unavailable"] and joint["newCalls"] == 0 and
            joint["newDecisions"] == [row["verdict"] for row in test["decisions"][3:]], "local rerun")
    origin = fork["copyOf"]
    require(origin["draftId"] == draft["draftId"] != fork["draftId"] and
            origin["draftRev"] == draft["draftRev"] and origin["scopeId"] == joint["s1"] and
            fork["scopeId"] == joint["scope"] != joint["s1"] and joint["originalUnchanged"], "wrong fork")
    require(not fork["references"] and not joint["copyVerified"] and len(fork["lines"]) == 2 and
            all(line["status"] == "INVALIDATED" and not line["evidenceIds"] for line in fork["lines"]) and
            data["work"].count("【待核】") == 2 and fork["scopeId"] in data["work"], "stale proof in copy")


def check(data):
    run, start = data["run"], data["restart"]
    fixtures = data["fixtures"]
    require(b"split-A" in fixtures["D2"] and fixtures["D2"].replace(b"split-A", b"split-B") == fixtures["D2B"],
            "D2B must differ only by split")
    hashes = {key: hashlib.sha256(value).hexdigest() for key, value in fixtures.items()}
    require(run["status"] == "SUCCEEDED" and run["initialScopeId"] != run["scopeId"], "scope transition")
    require(run["versions"][:2] == run["initialVersions"] and len(run["versions"]) == 3, "initial pins")
    require([v["sha256"] for v in run["versions"]] == [hashes[k] for k in ("D0", "D1", "D2")],
            "controlled materials drift")
    questions = decisions(run["decisions"], "CONFLICT")
    for key in ("screenedClaimIds", "recheckedClaimIds"):
        require(len(run[key]) == 3 and set(run[key]) == questions, "missed claim: " + key)
    events(run)
    require(all(run[k] == start[k] for k in ("runId", "scopeId", "initialScopeId")), "wrong restart identity")
    require(start["events"] == len(run["events"]) and start["sameReceipt"] and start["productionRestart"] and
            start["budgetDecisionsAndEvidencePreserved"] and start["otherUser"] == 404, "restart protection")
    calls = data["requests"]
    require([(c["method"], c["path"], c["query"], c["status"]) for c in calls] ==
            [("GET", "/search", "audio local attention", 200), ("GET", "/D2", "", 200)], "unexpected provider calls")
    require(calls[1]["responseSha256"] == hashes["D2"], "D2 hash mismatch")
    require(any(r["status"] == "DUPLICATE" for r in run["supplement"]["records"]), "missing duplicate")
    cost = run["budget"]
    keys = ["rounds", "logicalQueries", "sourceRequests", "downloadRequests", "requests", "candidates",
            "additions", "adopted", "versions"]
    require([cost[k] for k in keys] == [1, 1, 1, 1, 2, 1, 1, 1, 3] and start["externalCalls"] == 2,
            "budget changed")
    early = data["early"]
    child = data["earlyPair"]["D2"]
    require(early["runId"] == child["state"]["runId"] != run["runId"] and
            early["scopeId"] == child["initialScope"], "wrong early receipt")
    require(early["state"] == "RUNNING" and early["http"] == 422 and early["code"] == "NOT_ADOPTABLE" and
            early["adoptable"] == [False] * 3 and early["before"] == early["after"], "premature write")
    for key in ("pair", "earlyPair"):
        check_pair(data[key], hashes)
    check_faults(data["faults"])
    check_joint(data, hashes)
    for name, count in (("unapproved", 0), ("sufficient", 0), ("citationOnly", 2)):
        item = data["limits"][name]
        require(len(item["requests"]) == item["run"]["budget"]["requests"] == count, "D07: " + name)
    return {"status": "PASS", "questions": len(questions), "events": len(run["events"]),
            "requests": len(calls), "faults": len(data["faults"]), "early": early["http"]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path)
    args = parser.parse_args()
    try:
        result = check(read_bundle(args.evidence))
    except (KeyError, TypeError, ValueError, IndexError, OSError) as err:
        raise SystemExit(f"Evidence check failed: {err}") from err
    print(json.dumps(result))


if __name__ == "__main__":
    main()
