"""Prepare checksums and the unsigned manifest from already validated release files."""
import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import re
import zipfile

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--sequence", type=int, required=True)
    parser.add_argument("--directory", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[a-f0-9]{40}", args.commit) or args.sequence < 1:
        raise ValueError("Invalid release identity")
    base = f"https://github.com/DashCEO/dash-client-private/releases/download/v{args.version}/"
    def artifact(name, role, mod_id, version=None):
        file = args.directory / name
        with zipfile.ZipFile(file) as jar:
            if jar.testzip() is not None:
                raise ValueError("Corrupt JAR: " + name)
            metadata = json.loads(jar.read("fabric.mod.json"))
            if metadata.get("id") != mod_id or (version and metadata.get("version") != version):
                raise ValueError("Wrong Fabric identity: " + name)
        digest = hashlib.file_digest(file.open("rb"), "sha256").hexdigest()
        return {"role": role, "file": name, "url": base + name, "size": file.stat().st_size, "sha256": digest}
    # The schema-1 Loader only discovers an update if the tag is newer and
    # the asset name matches that tag. Never repack the recovery JAR.
    recovery = (args.version, args.sequence) == ("1.0.42", 43)
    runtime = artifact(f"dash-client-{args.version}.jar", "runtime", "dash-client",
                       "1.0.39" if recovery else args.version)
    if recovery and runtime["sha256"] != "59982878600f87d3eaa65207f2f6333350ea95256ae58d0f7df6eac651af10ed":
        raise ValueError("Expected the exact published 1.0.39 Runtime")
    api = artifact("fabric-api-0.141.6+1.21.11.jar", "fabric-api", "fabric-api")
    now = datetime.now(timezone.utc).replace(microsecond=0)
    utc = lambda date: date.isoformat().replace("+00:00", "Z")
    manifest = {
        "schema": 1, "version": args.version, "sourceCommit": args.commit, "releaseSequence": args.sequence,
        "publishedAt": utc(now), "expiresAt": utc(now + timedelta(days=365)),
        "requirements": {"minecraft": "1.21.11", "fabricLoader": "0.19.5", "javaMin": 21, "javaMax": 25, "architecture": "x64"},
        "runtime": runtime, "dependencies": [api],
    }
    (args.directory / "dash-release.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for name in (runtime["file"], "DashClientLoader.exe"):
        digest = hashlib.file_digest((args.directory / name).open("rb"), "sha256").hexdigest()
        (args.directory / (name + ".sha256")).write_text(digest + "  " + name + "\n", encoding="utf-8")
    # Existing Runtime verifiers reject extra fields. Bind a separate EXE
    # envelope to the exact bytes (including line endings) of this manifest.
    exe = args.directory / "DashClientLoader.exe"
    loader = {
        "schema": 1, "product": "DashClientLoader", "version": args.version, "releaseSequence": args.sequence,
        "runtimeManifestSha256": hashlib.sha256((args.directory / "dash-release.json").read_bytes()).hexdigest(),
        "architecture": "x64", "file": exe.name, "size": exe.stat().st_size,
        "sha256": hashlib.sha256(exe.read_bytes()).hexdigest(),
    }
    (args.directory / "dash-loader.json").write_text(json.dumps(loader, indent=2) + "\n", encoding="utf-8")
    print("Prepared Runtime and Loader manifests and checksums. Sign and verify both before publication.")

if __name__ == "__main__":
    main()
