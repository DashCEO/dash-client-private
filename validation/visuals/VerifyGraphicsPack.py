"""Download the pinned files of our mrpack into a NEW test instance. Do not launch Minecraft here."""
from pathlib import Path
import argparse
import hashlib
import json
import sys
from urllib.request import Request, urlopen
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools" / "release"))
from BuildGraphicsPack import catalog, index


def require(value, reason):
    if not value:
        raise ValueError(reason)


def verify(pack, runtime, fresh):
    with ZipFile(pack) as z:
        require(sorted(z.namelist()) == sorted(["modrinth.index.json", "overrides/DASH-GRAPHICS.txt",
                                                "overrides/mods/dash-visuals.jar"]), "Unexpected override")
        default = z.read("overrides/mods/dash-visuals.jar")
        require(default == runtime.read_bytes(), "Runtime in package differs from build")
        metadata = json.loads(z.read("modrinth.index.json"))
        items = catalog()
        require(metadata == index(runtime, items), "Manifest differs from the pinned catalog")
        notices = z.read("overrides/DASH-GRAPHICS.txt")
        require(b"Complementary Development" in notices, "Missing shader credit")
    fresh.mkdir(exist_ok=False)
    for file, item in zip(metadata["files"], items, strict=True):
        request = Request(file["downloads"][0], headers={"User-Agent": "DashVisuals-GraphicsQA/" + metadata["versionId"]})
        with urlopen(request, timeout=60) as response:
            require(response.status == 200 and response.url == request.full_url, "Unexpected download response")
            data = response.read(file["fileSize"] + 1)
        require(len(data) == file["fileSize"], "Size mismatch")
        for algorithm in ("sha1", "sha512", "sha256"):
            require(hashlib.new(algorithm, data).hexdigest() == file["hashes"][algorithm], algorithm + " mismatch")
        path = fresh / file["path"]
        path.parent.mkdir(exist_ok=True)
        with path.open("xb") as out:
            out.write(data)
        with ZipFile(path) as archive:
            require(archive.testzip() is None, "Corrupt archive")
            if item["id"] == "shaderpack":
                require("shaders/shaders.properties" in archive.namelist(), "Missing shader pack settings")
            else:
                mod = json.loads(archive.read("fabric.mod.json"))
                require(mod["id"] == item["id"] and mod["version"] == item["version"], "Wrong Fabric component")
        print(f'PASS {item["id"]} {item["version"]}: size, SHA1/256/512, archive')
    (fresh / "mods" / "dash-visuals.jar").write_bytes(default)
    (fresh / "DASH-GRAPHICS.txt").write_bytes(notices)
    print("PASS mrpack import, no external configs, local Runtime matches the original JAR")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("new_test_dir", type=Path)
    args = parser.parse_args()
    verify(args.file, args.runtime, args.new_test_dir)
