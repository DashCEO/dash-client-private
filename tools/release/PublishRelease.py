"""Publish already tested, signed release files. Uses Git Credential Manager in memory.

No token is written to disk or emitted. Draft release stays unpublished on failure.
Run only after the source commit has been pushed and all validation has passed.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request
import tempfile
from zipfile import ZipFile

REPO = "DashCEO/dash-client-private"
API = "https://api.github.com"

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--version", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--notes", type=Path, required=True)
    parser.add_argument("--bundles", type=Path, help="Also validate and upload the Windows ZIP and Modrinth pack")
    parser.add_argument("--previous-latest", help="Refuse publication if the Client channel has moved")
    parser.add_argument("--visuals", action="store_true", help="Use the isolated DashVisuals release channel")
    args = parser.parse_args()
    product = "DashVisuals" if args.visuals else "DashClient"
    prefix = "dash-visuals" if args.visuals else "dash-client"
    tag = ("visuals-v" if args.visuals else "v") + args.version
    executable = product + "Loader.exe"
    if not re.fullmatch(r"\d+\.\d+\.\d+", args.version) or not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        raise ValueError("Invalid version or source commit")
    jar = args.directory / f"{prefix}-{args.version}.jar"
    digest = hashlib.file_digest(jar.open("rb"), "sha256").hexdigest()
    manifest = json.loads((args.directory / "dash-release.json").read_text("utf-8"))
    if (manifest.get("edition") != ("visuals" if args.visuals else None)
            or manifest["runtime"]["file"] != jar.name
            or manifest["runtime"]["url"] != f"https://github.com/{REPO}/releases/download/{tag}/{jar.name}"):
        raise ValueError("Release channel mismatch")
    if manifest["sourceCommit"] != args.commit or manifest["version"] != args.version or manifest["runtime"]["sha256"] != digest:
        raise ValueError("Signed manifest and publication inputs do not match")
    expected = {jar.name, jar.name + ".sha256", executable, executable + ".sha256", "dash-release.json", "dash-release.sig.json"}
    expected.update({"dash-loader.json", "dash-loader.sig.json"})
    loader = json.loads((args.directory / "dash-loader.json").read_text("utf-8"))
    exe = args.directory / executable
    if loader != {
        "schema": 1, "product": product + "Loader", "version": args.version, "releaseSequence": manifest["releaseSequence"],
        "runtimeManifestSha256": hashlib.sha256((args.directory / "dash-release.json").read_bytes()).hexdigest(),
        "architecture": "x64", "file": exe.name, "size": exe.stat().st_size,
        "sha256": hashlib.sha256(exe.read_bytes()).hexdigest(),
    }:
        raise ValueError("Loader manifest and publication inputs do not match")
    for file, sha in [(jar, digest), (exe, loader["sha256"])]:
        if (args.directory / (file.name + ".sha256")).read_text("utf-8").strip() != sha + "  " + file.name:
            raise ValueError("Incorrect checksum file for " + file.name)
    for artifact in manifest["dependencies"]:
        if not re.fullmatch(r"[A-Za-z0-9_+.\-]+\.jar", artifact["file"]):
            raise ValueError("Invalid dependency name")
        if hashlib.sha256((args.directory / artifact["file"]).read_bytes()).hexdigest() != artifact["sha256"]:
            raise ValueError("Invalid dependency checksum")
        expected.add(artifact["file"])
    files = [args.directory / name for name in sorted(expected)]
    if args.bundles:
        from BuildGraphicsPack import build
        base = product + "-" + args.version
        package = args.bundles / (base + "-Windows-x64.zip")
        modpack = args.bundles / (base + ".mrpack")
        folder = "SignedVisuals" if args.visuals else "SignedRuntime"
        contents = {base + "/" + ("" if path.name.startswith(executable) else folder + "/")
                    + path.name: path for path in files}
        contents[base + "/README.txt"] = args.bundles / "README.txt"
        with ZipFile(package) as archive:
            if sorted(archive.namelist()) != sorted(contents):
                raise ValueError("Unexpected Windows ZIP contents")
            for name, path in contents.items():
                if archive.read(name) != path.read_bytes():
                    raise ValueError("Windows ZIP mismatch: " + name)
        with tempfile.TemporaryDirectory() as tmp:
            build(jar, Path(tmp))
            if (Path(tmp) / modpack.name).read_bytes() != modpack.read_bytes():
                raise ValueError("Unexpected Modrinth bundle")
        for bundle in (package, modpack):
            checksum = bundle.with_name(bundle.name + ".sha256")
            if checksum.read_text("ascii").split() != [hashlib.sha256(bundle.read_bytes()).hexdigest(), bundle.name]:
                raise ValueError("Invalid bundle checksum: " + bundle.name)
            files.extend((bundle, checksum))
            expected.update((bundle.name, checksum.name))
    if not all(path.is_file() for path in files):
        raise ValueError("Release file set is incomplete")
    credential = subprocess.run(
        ["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n",
        text=True, capture_output=True, check=True,
        env=dict(os.environ, GIT_TERMINAL_PROMPT="0", GCM_INTERACTIVE="Never"),
    )
    values = dict(line.split("=", 1) for line in credential.stdout.splitlines() if "=" in line)
    token = values.get("password")
    if not token:
        raise ValueError("GitHub publishing credentials unavailable")

    def request(url, method="GET", body=None, raw=False):
        headers = {"Authorization": "Bearer " + token, "User-Agent": "DashClient-release", "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28"}
        if body is not None:
            headers["Content-Type"] = "application/octet-stream" if raw else "application/json"
            body = body if raw else json.dumps(body).encode("utf-8")
        with urllib.request.urlopen(urllib.request.Request(url, body, headers, method=method), timeout=180) as response:
            return json.load(response)

    remote = request(f"{API}/repos/{REPO}/commits/{args.commit}")
    if remote["sha"] != args.commit:
        raise ValueError("Source commit has not been published")
    notes = args.notes.read_text("utf-8")
    marker = f"DASH_RELEASE_ASSET {jar.name} {jar.stat().st_size} {digest}"
    body = notes.rstrip() + "\n\n```text\n" + marker + "\n```\n"
    if args.visuals:
        body = notes.rstrip() + "\n"
        prior_latest = request(f"{API}/repos/{REPO}/releases/latest")["id"]
    releases = request(f"{API}/repos/{REPO}/releases?per_page=100")
    if args.previous_latest and request(f"{API}/repos/{REPO}/releases/latest")["tag_name"] != args.previous_latest:
        raise ValueError("Client channel changed before staging")
    matches = [r for r in releases if r["tag_name"] == tag]
    if matches:
        release = matches[0]
        if not release["draft"] or release["target_commitish"] != args.commit:
            raise ValueError("Refusing to alter an existing published or unrelated release")
    else:
        title = "DashClient Loader v1.0.42 — Runtime v1.0.39" if tag == "v1.0.42" else f"{product} v{args.version} — Loader & Runtime"
        release = request(f"{API}/repos/{REPO}/releases", "POST", {"tag_name": tag, "target_commitish": args.commit, "name": title, "body": body, "draft": True, "prerelease": False})
    assets = request(release["assets_url"])
    if {asset["name"] for asset in assets} - expected:
        raise ValueError("Draft contains unexpected assets")
    for path in files:
        data = path.read_bytes()
        asset_digest = "sha256:" + hashlib.sha256(data).hexdigest()
        existing = [a for a in assets if a["name"] == path.name]
        if existing:
            asset = existing[0]
        else:
            upload = release["upload_url"].split("{")[0] + "?name=" + urllib.parse.quote(path.name)
            asset = request(upload, "POST", data, raw=True)
        if asset.get("size") != len(data) or asset.get("digest") != asset_digest:
            raise ValueError("Uploaded asset digest mismatch: " + path.name)
        print("Verified GitHub asset:", path.name, asset_digest, flush=True)
    staged = request(release["assets_url"])
    if ({a["name"]: a["digest"] for a in staged if a["state"] == "uploaded"}
            != {f.name: "sha256:" + hashlib.sha256(f.read_bytes()).hexdigest() for f in files}
            or len(staged) != len(files)):
        raise ValueError("Draft verification failed")
    if args.previous_latest and request(f"{API}/repos/{REPO}/releases/latest")["tag_name"] != args.previous_latest:
        raise ValueError("Client channel changed during staging")
    published = request(release["url"], "PATCH", {"body": body, "draft": False, "prerelease": False, "make_latest": "false" if args.visuals else "true"})
    latest = request(f"{API}/repos/{REPO}/releases/latest")
    if published["draft"] or published["tag_name"] != tag:
        raise ValueError("Publication was not confirmed")
    if args.visuals:
        if latest["id"] != prior_latest:
            raise ValueError("Full release changed during publication")
        print("Published Visuals:", published["html_url"])
        return
    if latest["id"] != published["id"]:
        raise ValueError("Release published but Latest verification failed")
    print("Published Latest:", published["html_url"])

if __name__ == "__main__":
    main()
