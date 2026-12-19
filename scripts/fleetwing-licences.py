"""Package notices from the resolved native dependencies for both Android ABIs."""
import json
from pathlib import Path
import subprocess


def runtime_deps(target):
    cargo = subprocess.check_output([
        "cargo", "metadata", "--locked", "--format-version=1", "--filter-platform", target,
        "--manifest-path", "fleetwing/Cargo.toml",
    ])
    data = json.loads(cargo)
    graph = {node["id"]: node["deps"] for node in data["resolve"]["nodes"]}
    seen = set()
    pending = [data["resolve"]["root"]]
    while pending:
        key = pending.pop()
        if key in seen:
            continue
        seen.add(key)
        pending.extend(dep["pkg"] for dep in graph[key]
                       if any(kind["kind"] is None for kind in dep["dep_kinds"]))
    return {p["id"]: p for p in data["packages"]
            if p["id"] in seen and p["id"] != data["resolve"]["root"]}


packages = runtime_deps("aarch64-linux-android") | runtime_deps("x86_64-linux-android")
parts = ["WebRTC frame interfaces"]
headers = Path("third-party/webrtc/include")
parts.extend((headers / name).read_text() for name in ("LICENSE", "PATENTS"))
for package in sorted(packages.values(), key=lambda p: (p["name"], p["version"])):
    root = Path(package["manifest_path"]).parent
    files = [p for p in sorted(root.iterdir()) if p.is_file() and
             p.name.startswith(("LICENSE", "LICENCE", "COPYING", "NOTICE", "COPYRIGHT"))]
    if package["name"] == "aws-lc-sys":
        files.append(root / "aws-lc/LICENSE")
    if not files:
        raise SystemExit("Missing licence text for " + package["name"])
    parts.append("{name} {version} ({license})".format(**package))
    parts.extend(p.read_text() for p in files)
out = Path("app/build/fleetwing/assets/fleetwing-licences.txt")
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text("\n\n".join(parts) + "\n")
