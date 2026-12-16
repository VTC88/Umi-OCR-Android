"""Verify exact code, models and icon resources against the ARM64 release."""
from pathlib import Path
from hashlib import sha256
import sys
import zipfile

def contents(path):
    print(path.name, sha256(path.read_bytes()).hexdigest())
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise SystemExit("Duplicate APK entry")
        return {name: sha256(archive.read(name)).hexdigest() for name in names}

arm, lab = (contents(Path(path)) for path in sys.argv[1:])
for key in ("classes", "assets/", "res/"):
    production = {path: digest for path, digest in arm.items() if path.startswith(key)}
    actual = {path: digest for path, digest in lab.items() if path.startswith(key)}
    if not production or actual != production:
        raise SystemExit(f"Different or absent {key} entries: {sorted(set(production.items()) ^ set(actual.items()))}")
    manifest = "".join(f"{production[path]}  {path}\n" for path in sorted(production))
    print(key, len(production), "entries identical; content manifest SHA256", sha256(manifest.encode()).hexdigest())
    if key == "classes":
        for path in sorted(production):
            print(path, production[path])

libraries = {name for name in lab if name.startswith("lib/") and name.endswith(".so")}
if libraries != {
    "lib/x86_64/libmlkit_google_ocr_pipeline.so",
    "lib/x86_64/libonnxruntime.so",
    "lib/x86_64/libonnxruntime4j_jni.so",
}:
    raise SystemExit(f"Unexpected lab native libraries: {sorted(libraries)}")
