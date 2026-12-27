"""Build read-only /inputs from a local Maven cache. Use --source-only for compilation in isolation."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


LAUNCHER = Path("org/junit/platform/junit-platform-launcher/1.12.2/junit-platform-launcher-1.12.2.jar")
# Only the reviewed, uncustomized research profile may be staged. Ignore checkout line endings.
CONFIG_SHA = "17271d5454324544e5157058f651027161a5833fe9b4abc135e680f24c210ded"
PAPERS = {
    "1706.03762v1.pdf": "e74c5da5e5bc241751f49d63a885dcf4aa667f1eaf368d5592c616a3eb056edd",
    "1706.03762v7.pdf": "207f9087ba59a2d8cd460f29aae1a08a94b4e9c8551196e792a75cb1745eccb2",
    "1706.03762v1_img.pdf": "cf208251e77da525e8417fac8171a6accb1e0eeacd89777197fc4420cc5e3e79",
    "UnderstandingDeepLearning_02_09_26_C.pdf": "f8237d393163900fa8e43210e680a3f987b45ccac7750b372e156fae3df0bf32",
    "parmar18a.pdf": "183a35fabae814b36b0f0d995b362b6d9d554b11c73b47218686aaa22abd49cf",
}


def digest(path):
    h = sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def cache_jars(args, m2, policy):
    # Consume only the classpath. Never execute an existing argfile, its main class or its options.
    match = re.match(r'\s*-cp\s+"([^"\r\n]+)"', args.read_text(encoding="utf-8-sig"))
    if not match:
        raise ValueError("expected a quoted Windows -cp argument")
    candidates = [Path(item) for item in match[1].split(";") if item.lower().endswith(".jar")]
    candidates.append(m2 / LAUNCHER)
    jars = {}
    for jar in candidates:
        resolved = jar.resolve(strict=True)
        if (not resolved.is_relative_to(m2) or not resolved.is_file()
                or resolved.name != jar.name or jar.name in jars):
            raise ValueError(f"unexpected or duplicate dependency: {jar.name}")
        jars[jar.name] = resolved
    if set(jars) != set(policy["jars"]):
        raise ValueError("classpath does not match suite.json")
    return jars


def copy(source, target, root):
    if not source.resolve(strict=True).is_relative_to(root):
        raise ValueError("input escapes approved directory")
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)


def manifest(path, entries):
    data = "".join(f"{entries[name]}  {name}\n" for name in sorted(entries))
    path.write_bytes(data.encode("utf-8"))


def prepare(repo, args, out, papers, javac, m2, policy, *, with_ui=False, ui_runtime=None):
    if ui_runtime is not None and not with_ui:
        raise ValueError("runtime archives require --with-ui")
    if with_ui and javac is not None:
        raise ValueError("browser acceptance requires source-only mode")
    if out.exists():
        raise FileExistsError(out)
    if out.is_relative_to(papers) or out.is_relative_to(repo):
        raise ValueError("use a separate output directory outside the checkout and papers")
    if {p.name for p in papers.iterdir()} != set(PAPERS):
        raise ValueError("unexpected paper directory entries")
    for name, expected in PAPERS.items():
        source = papers / name
        if source.is_symlink() or not source.is_file() or digest(source) != expected:
            raise ValueError(f"wrong paper revision: {name}")
    jars = cache_jars(args, m2, policy)
    app = repo / "ai-learning-backend"
    resources = {}
    for name in policy["resources"]:
        if name == "application-research.yml":
            resource = app / "src/main/resources" / name
            if sha256(resource.read_bytes().replace(b"\r\n", b"\n")).hexdigest() != CONFIG_SHA:
                raise ValueError("local configuration differs from reviewed research profile")
        elif re.fullmatch(r"(research|verification)/[\w./-]+\.(json|txt|zip)", name) and ".." not in name:
            resource = app / "src/test/resources" / name
        else:
            raise ValueError(f"unexpected resource: {name}")
        resources[name] = resource

    sources = {}
    for scope in ("main", "test"):
        java = app / "src" / scope / "java"
        root = java / "com/cupk/research"
        group = sorted(root.rglob("*.java"))
        if not group or any(not p.resolve().is_relative_to(root) for p in group):
            raise ValueError(f"invalid {scope} sources")
        for source in group:
            sources[source] = Path(scope) / source.relative_to(java)

    out.mkdir(parents=True, exist_ok=False)
    classes = out / "classes"
    for name, source in jars.items():
        copy(source, out / "lib" / name, m2)
    # No old research bytecode, target/test-classes, credentials or application defaults.
    shared = app / "target/classes/com/cupk/aiacademy"
    for source in shared.rglob("*.class"):
        copy(source, classes / "com/cupk/aiacademy" / source.relative_to(shared), shared)
    for name, source in resources.items():
        copy(source, classes / name, app)
    for name in ("chart_worker.py", "pdf_tables.py"):
        copy(repo / "research-worker" / name, out / "research-worker" / name, repo)

    if javac is None:
        for source, relative in sources.items():
            copy(source, out / "sources" / relative, app)
    else:
        env = {k: v for k, v in os.environ.items() if k.upper() not in {
            "JDK_JAVAC_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH"}}
        with tempfile.TemporaryDirectory() as tmp:
            response = Path(tmp) / "sources.txt"
            response.write_bytes("".join(f'"{p.as_posix()}"\n' for p in sources).encode("utf-8"))
            subprocess.run([str(javac), "-proc:none", "--release", "21", "-encoding", "UTF-8",
                            "-parameters", "-d", "classes", "-cp", f"classes{os.pathsep}lib/*",
                            f"@{response}"], cwd=out, env=env, check=True)
    if with_ui:
        import browser_suite
        browser_suite.freeze(repo/"research-frontend",out/"ui")
        if ui_runtime is not None:
            browser_suite.stage_runtime(ui_runtime, out / "ui-archives")
    manifest(out / "papers.sha256", PAPERS)
    hashes = {p.relative_to(out).as_posix(): digest(p) for p in out.rglob("*") if p.is_file()}
    manifest(out / "SHA256SUMS", hashes)
    return len(sources), len(jars), len(hashes)


def parse_args(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("args", "out", "papers"):
        parser.add_argument("--" + name, required=True, type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--source-only", action="store_true", help="stage sources without executing a host compiler")
    mode.add_argument("--javac", type=Path, help="compile locally using this JDK compiler")
    parser.add_argument("--with-ui", action="store_true", help="include frontend build, mock and live tests")
    parser.add_argument("--ui-runtime", type=Path, help="directory of pinned offline Linux UI archives")
    return parser.parse_args(argv)


def main():
    options = parse_args()
    here = Path(__file__).resolve().parent
    policy = json.loads((here / "suite.json").read_text(encoding="utf-8-sig"))
    compiler = None if options.source_only else options.javac.resolve(strict=True)
    counts = prepare(here.parents[2], options.args.resolve(), options.out.resolve(),
                     options.papers.resolve(), compiler,
                     (Path.home() / ".m2/repository").resolve(), policy, with_ui=options.with_ui, ui_runtime=options.ui_runtime)
    action = "Staged" if options.source_only else "Compiled"
    print(f"{action} %d sources, staged %d jars, hashed %d files. No JVM tests run." % counts)


if __name__ == "__main__":
    main()
