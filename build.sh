#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="${ROOT}/app"
BUILD_DIR="${ROOT}/build"

CLEAN=0
if [[ "${1:-}" == "--clean" || "${1:-}" == "-c" ]]; then
  CLEAN=1
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "${SDK_ROOT}" ]]; then
  echo "ERROR: ANDROID_HOME or ANDROID_SDK_ROOT must be set." >&2
  exit 1
fi

BUILD_TOOLS_VER="${BUILD_TOOLS_VER:-34.0.0}"
ANDROID_PLATFORM_VER="${ANDROID_PLATFORM_VER:-34}"
BUILD_TOOLS="${SDK_ROOT}/build-tools/${BUILD_TOOLS_VER}"
ANDROID_JAR="${SDK_ROOT}/platforms/android-${ANDROID_PLATFORM_VER}/android.jar"

JAVAC="${JAVA_HOME:+${JAVA_HOME}/bin/}javac"
KEYTOOL="${JAVA_HOME:+${JAVA_HOME}/bin/}keytool"
AAPT2="${BUILD_TOOLS}/aapt2"
D8="${BUILD_TOOLS}/d8"
ZIPALIGN="${BUILD_TOOLS}/zipalign"
APKSIGNER="${BUILD_TOOLS}/apksigner"

for tool in "${JAVAC}" "${KEYTOOL}" "${AAPT2}" "${D8}" "${ZIPALIGN}" "${APKSIGNER}"; do
  if ! command -v "${tool}" >/dev/null 2>&1 && [[ ! -x "${tool}" ]]; then
    echo "ERROR: Required tool not found: ${tool}" >&2
    exit 1
  fi
done
if [[ ! -f "${ANDROID_JAR}" ]]; then
  echo "ERROR: Android platform jar not found: ${ANDROID_JAR}" >&2
  exit 1
fi

if [[ "${CLEAN}" -eq 1 && -d "${BUILD_DIR}" ]]; then
  rm -rf "${BUILD_DIR}"
fi

GEN_DIR="${BUILD_DIR}/gen"
CLASSES_DIR="${BUILD_DIR}/classes"
DEX_DIR="${BUILD_DIR}/dex"
RES_ZIP="${BUILD_DIR}/res.zip"
BASE_APK="${BUILD_DIR}/base.apk"
UNSIGNED_APK="${BUILD_DIR}/unsigned.apk"
ALIGNED_APK="${BUILD_DIR}/aligned.apk"
OUT_APK="${BUILD_DIR}/FrameHUD.apk"
TMP_DIR="${BUILD_DIR}/tmp"

KEYSTORE_PATH="${KEYSTORE_PATH:-${BUILD_DIR}/debug.keystore}"
KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-${KEYSTORE_PASS}}"

mkdir -p "${BUILD_DIR}" "${GEN_DIR}" "${CLASSES_DIR}" "${DEX_DIR}" "${TMP_DIR}"
export TMPDIR="${TMP_DIR}"

echo "[1/6] aapt2 compile"
rm -f "${RES_ZIP}"
"${AAPT2}" compile --dir "${APP_DIR}/res" -o "${RES_ZIP}"

echo "[2/6] aapt2 link"
rm -f "${BASE_APK}"
"${AAPT2}" link -I "${ANDROID_JAR}" \
  --manifest "${APP_DIR}/AndroidManifest.xml" \
  --java "${GEN_DIR}" \
  -o "${BASE_APK}" \
  "${RES_ZIP}"

echo "[3/6] javac"
mapfile -t LIB_JARS < <(find "${APP_DIR}/libs" -maxdepth 1 -name '*.jar' 2>/dev/null | sort)
mapfile -t JAVA_FILES < <(find "${APP_DIR}/src" "${GEN_DIR}" -name '*.java' | sort)
LAMBDA_STUBS="${BUILD_TOOLS}/core-lambda-stubs.jar"
BOOT_CP="${ANDROID_JAR}:${LAMBDA_STUBS}"
COMPILE_CP="${ANDROID_JAR}"
if [[ "${#LIB_JARS[@]}" -gt 0 ]]; then
  IFS=: eval 'LIB_CP="${LIB_JARS[*]}"'
  COMPILE_CP="${ANDROID_JAR}:${LIB_CP}"
fi

"${JAVAC}" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "${BOOT_CP}" \
  -classpath "${COMPILE_CP}" \
  -d "${CLASSES_DIR}" \
  "${JAVA_FILES[@]}"

echo "[4/6] d8"
mapfile -t CLASS_FILES < <(find "${CLASSES_DIR}" -name '*.class' | sort)
D8_INPUTS=("${CLASS_FILES[@]}")
if [[ "${#LIB_JARS[@]}" -gt 0 ]]; then
  D8_INPUTS+=("${LIB_JARS[@]}")
fi
"${D8}" --lib "${ANDROID_JAR}" --min-api 26 --output "${DEX_DIR}" "${D8_INPUTS[@]}"

echo "[5/6] package + zipalign"
cp -f "${BASE_APK}" "${UNSIGNED_APK}"
(cd "${DEX_DIR}" && zip -q -u "${UNSIGNED_APK}" classes.dex)
rm -f "${ALIGNED_APK}"
"${ZIPALIGN}" -f -p 4 "${UNSIGNED_APK}" "${ALIGNED_APK}"

echo "[6/6] apksigner"
if [[ ! -f "${KEYSTORE_PATH}" ]]; then
  "${KEYTOOL}" -genkeypair -v \
    -keystore "${KEYSTORE_PATH}" \
    -storepass "${KEYSTORE_PASS}" \
    -alias "${KEY_ALIAS}" \
    -keypass "${KEY_PASS}" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=FrameHUD Debug,O=Local,C=JP" >/dev/null 2>&1
fi

rm -f "${OUT_APK}"
"${APKSIGNER}" sign \
  --ks "${KEYSTORE_PATH}" \
  --ks-pass "pass:${KEYSTORE_PASS}" \
  --key-pass "pass:${KEY_PASS}" \
  --ks-key-alias "${KEY_ALIAS}" \
  --out "${OUT_APK}" \
  "${ALIGNED_APK}"

"${APKSIGNER}" verify --verbose "${OUT_APK}"

SIZE_KB="$(du -k "${OUT_APK}" | cut -f1)"
echo ""
echo "BUILD SUCCESS: ${OUT_APK} (${SIZE_KB} KB)"
