#!/bin/bash
# API-surface guard (see docs/PITFALLS-AND-LESSONS.md):
#  1) No Java 9+ APIs in the pure-Java core (they crash on older Android runtimes
#     even though the API-34 stub declares them and javac/lint stay silent).
#  2) Reflection-created classes must survive R8 in the release dex.
# Usage: bash tools/check_api_surface.sh [apk-path]
set -eu
cd "$(dirname "$0")/.."
fail=0

echo "== forbidden Java 9+ APIs in Java core =="
if grep -rnE "appendTail\(|appendReplacement\(|\bList\.of\(|\bMap\.of\(|\bSet\.of\(|java\.util\.Optional|String\.repeat\(" \
     app/src/main/java/app/sila/tts/persian app/src/main/java/app/sila/tts/audio \
     app/src/full/java/app/sila/tts/engine/OnnxPocketCore.java 2>/dev/null \
     | grep -v "^\s*//" | grep -v "NOTE: manual append"; then
  echo "FAIL: Java 9+ API found (see docs/PITFALLS-AND-LESSONS.md dam 1)"; fail=1
else
  echo "OK: no Java 9+ APIs"
fi

APK="${1:-}"
if [ -n "$APK" ] && [ -f "$APK" ]; then
  echo "== reflection classes in $APK dex =="
  python3 - "$APK" <<'PY'
import sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
dex = b"".join(z.read(n) for n in z.namelist() if n.endswith(".dex"))
ok = True
has_ort = b"Lai/onnxruntime/OrtEnvironment;" in dex
if not has_ort:
    print("OK  mini flavor: no ONNX Runtime in dex (reflection classes not expected)")
else:
    for cls in ["Lapp/sila/tts/engine/OnnxEngine;", "Lapp/sila/tts/engine/OnnxG2p;"]:
        found = cls.encode() in dex
        print(("OK  " if found else "FAIL") + f"  {cls} in dex: {found}")
        ok = ok and found
sys.exit(0 if ok else 1)
PY
  [ $? -eq 0 ] || fail=1
fi

if [ "$fail" -ne 0 ]; then echo "CHECK_API_SURFACE: FAILED"; exit 1; fi
echo "CHECK_API_SURFACE: PASS"
