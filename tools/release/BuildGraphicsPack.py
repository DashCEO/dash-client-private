"""Generate a client-only Modrinth pack. Never rehost the shader pack or third-party mods."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED, ZIP_STORED

ROOT = Path(__file__).resolve().parents[2]
CREDIT = ("Default shaders: Complementary Reimagined by EminGTR / Complementary Development "
          "via Iris and Sodium. DashVisuals is responsible for integration and support.")
PROJECTS = {"iris": "YL57xq9U", "sodium": "AANobbMI", "shaderpack": "HVnmMxH1", "fabric-api": "P7dR8mSH"}


def catalog():
    items = json.loads((ROOT / "release/graphics-modrinth.json").read_text(encoding="utf-8"))
    if sorted(row["id"] for row in items) != sorted(PROJECTS):
        raise ValueError("Invalid or duplicate graphics catalog IDs")
    for row in items:
        role = row["id"]
        u = urlsplit(row["url"])
        name = row["file"]
        ext = ".zip" if role == "shaderpack" else ".jar"
        if (not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9+._-]{0,149}", name) or not name.endswith(ext)
                or u.scheme != "https" or u.netloc != "cdn.modrinth.com" or u.query or u.fragment
                or not re.fullmatch(r"/data/" + PROJECTS[role] + r"/versions/[a-zA-Z0-9]+/"
                                    + re.escape(name), unquote(u.path))):
            raise ValueError(f"Non-canonical download for {role}")
        for algorithm in ("sha1", "sha256", "sha512"):
            if not re.fullmatch(r"[a-f0-9]{%d}" % (hashlib.new(algorithm).digest_size * 2), row[algorithm]):
                raise ValueError(f"Invalid {algorithm} for {role}")
        if not 0 < row["size"] <= 64 * 1024 * 1024:
            raise ValueError("Unexpected file size")
    return items


def index(jar, items):
    properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
                      if "=" in line and not line.startswith("#"))
    with ZipFile(jar) as z:
        info = json.loads(z.read("fabric.mod.json"))
        if (info["id"] != "dash-visuals" or info["version"] != properties["version"]
                or info["depends"]["minecraft"] != "~" + properties["minecraft_version"]
                or info["depends"]["fabricloader"] != ">=" + properties["loader_version"]):
            raise ValueError("Runtime does not match the project")
        seed = z.read("com/dash/client/client/render/ShaderPackDefaults.class")
        shader = next(item for item in items if item["id"] == "shaderpack")
        if not all(shader[field].encode() in seed for field in ("sha256", "file")):
            raise ValueError("Shader selection in Runtime is out of sync with Loader")
        for ext in ("vsh", "fsh"):
            if not z.read("assets/dash-client/shaders/ported/wet_world." + ext):
                raise ValueError("Missing wet world shader")
    files = []
    for item in items:
        folder = "shaderpacks" if item["id"] == "shaderpack" else "mods"
        files.append({
            "path": f'{folder}/{item["file"]}',
            "hashes": {algorithm: item[algorithm] for algorithm in ("sha1", "sha512", "sha256")},
            "env": {"client": "required", "server": "unsupported"},
            "downloads": [item["url"]],
            "fileSize": item["size"],
        })
    return {
        "formatVersion": 1,
        "game": "minecraft",
        "versionId": info["version"],
        "name": "DashVisuals",
        "summary": CREDIT,
        "files": files,
        "dependencies": {"minecraft": properties["minecraft_version"], "fabric-loader": properties["loader_version"]},
    }


def build(jar, output):
    items = catalog()
    metadata = index(jar, items)
    output.mkdir(parents=True, exist_ok=True)
    name = output / f'DashVisuals-{metadata["versionId"]}.mrpack'
    notices = [CREDIT, "Complementary Reimagined is downloaded unmodified from Modrinth.",
               "https://www.complementary.dev/", ""]
    for item in items:
        _, _, project, _, version, _ = urlsplit(item["url"]).path.split("/")
        kind = "shader" if item["id"] == "shaderpack" else "mod"
        notices.append(f'{item["file"]}  https://modrinth.com/{kind}/{project}/version/{version}')
    with ZipFile(name, "w") as pack:
        pack.writestr(ZipInfo("modrinth.index.json"), json.dumps(metadata, indent=2) + "\n", ZIP_DEFLATED)
        pack.writestr(ZipInfo("overrides/mods/dash-visuals.jar"), jar.read_bytes(), ZIP_STORED)
        pack.writestr(ZipInfo("overrides/DASH-GRAPHICS.txt"), "\n".join(notices) + "\n", ZIP_DEFLATED)
    with ZipFile(name) as pack:
        if pack.testzip() or pack.read("overrides/mods/dash-visuals.jar") != jar.read_bytes():
            raise ValueError("Pack verification failed")
    checksum = hashlib.sha256(name.read_bytes()).hexdigest()
    name.with_suffix(".mrpack.sha256").write_text(f"{checksum}  {name.name}\n", encoding="ascii")
    print(f"{name}  SHA-256 {checksum}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    build(args.jar, args.output)
