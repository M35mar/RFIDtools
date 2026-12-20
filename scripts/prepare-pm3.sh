#!/usr/bin/env bash
# Prepare a clean staged copy of the pinned proxmark3 submodule under
# core/pm3/build/pm3-src/ so third_party/proxmark3 is NEVER dirtied in-place:
#
#   1. stage the required source trees (client/, common/, include/) into
#      PM3_STAGE_DIR, invalidated automatically via .prepare-stamp whenever
#      the submodule HEAD, any patch, the linenoise zip, or this script changes;
#   2. materialise client/deps/linenoise/ from the vendored linenoise-ng zip;
#   3. apply the upstream one-line autocompletion patch deterministically;
#   4. apply all patches/pm3-*.patch files and verify a marker in EVERY touched file;
#   5. make the bzip2/lz4 ExternalProject steps portable (failing loudly if the
#      expected upstream pattern disappeared).
#
# Usage: scripts/prepare-pm3.sh
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
UPSTREAM_ROOT="$REPO_ROOT/third_party/proxmark3"
PM3_ROOT="${PM3_STAGE_DIR:-$REPO_ROOT/core/pm3/build/pm3-src}"
STAMP_FILE="$PM3_ROOT/.prepare-stamp"

if [ ! -f "$UPSTREAM_ROOT/client/experimental_lib/CMakeLists.txt" ]; then
    echo "proxmark3 submodule missing at $UPSTREAM_ROOT (run: git submodule update --init --recursive)" >&2
    exit 1
fi

ZIP_UPSTREAM="$UPSTREAM_ROOT/client/deps/linenoise-ng-1.0.1.zip"
if [ ! -f "$ZIP_UPSTREAM" ]; then
    echo "vendored linenoise zip missing: $ZIP_UPSTREAM" >&2
    exit 1
fi

CONSOLE_PATCH="$REPO_ROOT/patches/pm3-console.patch"
HELP_PATCH="$REPO_ROOT/patches/pm3-help-grab.patch"
CMDSCRIPT_PATCH="$REPO_ROOT/patches/pm3-cmdscript.patch"

hash_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    else
        python3 -c 'import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$1"
    fi
}

SUBMODULE_HEAD="$(git -C "$UPSTREAM_ROOT" rev-parse HEAD 2>/dev/null || echo unknown)"
EXPECTED_STAMP="$(printf '%s\n%s\n%s\n%s\n%s\n%s\n' \
    "$SUBMODULE_HEAD" \
    "$(hash_file "$ZIP_UPSTREAM")" \
    "$(hash_file "$CONSOLE_PATCH")" \
    "$(hash_file "$HELP_PATCH")" \
    "$(hash_file "$CMDSCRIPT_PATCH")" \
    "$(hash_file "$0")")"

verify_all_markers() {
    grep -q "int startIndex = 0;" "$PM3_ROOT/client/deps/linenoise/linenoise.cpp" 2>/dev/null || return 1
    grep -q "lua_interrupt_hook" "$PM3_ROOT/client/src/cmdscript.c" 2>/dev/null || return 1
    grep -q "grabber_capture_begin" "$PM3_ROOT/client/src/scripting.c" 2>/dev/null || return 1
    grep -q "grabber_take_copy" "$PM3_ROOT/client/src/ui.c" 2>/dev/null || return 1
    grep -q "pm3_user_interrupt_get" "$PM3_ROOT/client/src/ui.h" 2>/dev/null || return 1
    grep -q "pm3_user_interrupt_get" "$PM3_ROOT/client/src/util.c" 2>/dev/null || return 1
    grep -q "PRINTANDLOG_GRAB) | PRINTANDLOG_PRINT" "$PM3_ROOT/client/src/cmdparser.c" 2>/dev/null || return 1
    grep -q "pm3_cmdscript_run_pending" "$PM3_ROOT/client/src/pm3.c" 2>/dev/null || return 1
    grep -q "pm3_cmdscript_run_pending" "$PM3_ROOT/client/src/proxmark3.c" 2>/dev/null || return 1
    grep -q "pm3_cmdscript_run_pending" "$PM3_ROOT/client/src/proxmark3.h" 2>/dev/null || return 1
    grep -q '${CMAKE_COMMAND} -E make_directory ${BZIP2_BUILD_DIR}' "$PM3_ROOT/client/CMakeLists.txt" 2>/dev/null || return 1
    grep -q '${CMAKE_COMMAND} -E make_directory ${BZIP2_BUILD_DIR}' "$PM3_ROOT/client/experimental_lib/CMakeLists.txt" 2>/dev/null || return 1
    return 0
}

if [ -f "$STAMP_FILE" ] && [ "$(cat "$STAMP_FILE")" = "$EXPECTED_STAMP" ] && verify_all_markers; then
    echo ">> proxmark3 staged sources up-to-date ($PM3_ROOT)"
    exit 0
fi

echo ">> staging clean proxmark3 sources into $PM3_ROOT"
rm -rf "$PM3_ROOT"
mkdir -p "$PM3_ROOT"
for sub in client common common_fpga include; do
    if [ -d "$UPSTREAM_ROOT/$sub" ]; then
        cp -a "$UPSTREAM_ROOT/$sub" "$PM3_ROOT/$sub"
    fi
done
if [ -f "$UPSTREAM_ROOT/tools/mkversion.sh" ]; then
    mkdir -p "$PM3_ROOT/tools"
    cp -a "$UPSTREAM_ROOT/tools/mkversion.sh" "$PM3_ROOT/tools/mkversion.sh"
fi
for topfile in Makefile.defs Makefile.host VERSION; do
    if [ -f "$UPSTREAM_ROOT/$topfile" ]; then
        cp -a "$UPSTREAM_ROOT/$topfile" "$PM3_ROOT/$topfile"
    fi
done

DEPS="$PM3_ROOT/client/deps"
LND="$DEPS/linenoise"
ZIP="$DEPS/linenoise-ng-1.0.1.zip"

echo ">> extracting linenoise-ng from vendored zip"
rm -rf "$LND"
mkdir -p "$LND"
if python3 -c "import zipfile" 2>/dev/null; then
    python3 - "$ZIP" "$LND" <<'PY'
import sys, zipfile
zip_path, out_dir = sys.argv[1], sys.argv[2]
prefix = "linenoise-ng-1.0.1/"
keep = {
    "src/ConvertUTF.cpp": "ConvertUTF.cpp",
    "src/ConvertUTF.h": "ConvertUTF.h",
    "src/linenoise.cpp": "linenoise.cpp",
    "src/wcwidth.cpp": "wcwidth.cpp",
    "include/linenoise.h": "linenoise.h",
    "LICENSE": "LICENSE",
    "README.md": "README.md",
}
with zipfile.ZipFile(zip_path) as z:
    for member, name in keep.items():
        with z.open(prefix + member) as src, open(f"{out_dir}/{name}", "wb") as dst:
            dst.write(src.read())
print("   extracted 7 files")
PY
elif python -c "import zipfile" 2>/dev/null; then
    python - "$ZIP" "$LND" <<'PY'
import sys, zipfile
zip_path, out_dir = sys.argv[1], sys.argv[2]
prefix = "linenoise-ng-1.0.1/"
keep = {
    "src/ConvertUTF.cpp": "ConvertUTF.cpp",
    "src/ConvertUTF.h": "ConvertUTF.h",
    "src/linenoise.cpp": "linenoise.cpp",
    "src/wcwidth.cpp": "wcwidth.cpp",
    "include/linenoise.h": "linenoise.h",
    "LICENSE": "LICENSE",
    "README.md": "README.md",
}
with zipfile.ZipFile(zip_path) as z:
    for member, name in keep.items():
        with z.open(prefix + member) as src, open(f"{out_dir}/{name}", "wb") as dst:
            dst.write(src.read())
print("   extracted 7 files")
PY
elif command -v unzip >/dev/null 2>&1; then
    unzip -o -j "$ZIP" \
        "linenoise-ng-1.0.1/src/ConvertUTF.cpp" \
        "linenoise-ng-1.0.1/src/ConvertUTF.h" \
        "linenoise-ng-1.0.1/src/linenoise.cpp" \
        "linenoise-ng-1.0.1/src/wcwidth.cpp" \
        "linenoise-ng-1.0.1/include/linenoise.h" \
        "linenoise-ng-1.0.1/LICENSE" \
        "linenoise-ng-1.0.1/README.md" \
        -d "$LND"
else
    echo "No suitable tool found to extract $ZIP (python3, python, unzip)" >&2
    exit 1
fi

sed -i -e 's/^  int startIndex = pos;$/  int startIndex = 0;/' "$LND/linenoise.cpp"
if ! grep -q "int startIndex = 0;" "$LND/linenoise.cpp"; then
    echo "autocompletion patch did not apply" >&2
    exit 1
fi

echo ">> generating linenoise.cmake"
cat > "$DEPS/linenoise.cmake" <<'EOF'
add_library(pm3rrg_rdv4_linenoise STATIC
        linenoise/ConvertUTF.cpp
        linenoise/linenoise.cpp
        linenoise/wcwidth.cpp
)

target_compile_definitions(pm3rrg_rdv4_linenoise PRIVATE NDEBUG)
target_include_directories(pm3rrg_rdv4_linenoise INTERFACE linenoise)
target_compile_options(pm3rrg_rdv4_linenoise PRIVATE -Wall -Werror -O3)
set_property(TARGET pm3rrg_rdv4_linenoise PROPERTY POSITION_INDEPENDENT_CODE ON)
EOF

apply_patch() {
    local label="$1"
    local patch_file="$2"
    if git -C "$PM3_ROOT" apply --ignore-whitespace "$patch_file"; then
        echo ">> $label applied (git apply)"
    elif command -v patch >/dev/null 2>&1 && (cd "$PM3_ROOT" && patch -p1 --forward < "$patch_file"); then
        echo ">> $label applied (patch)"
    else
        echo "$label did not apply cleanly: $patch_file" >&2
        exit 1
    fi
}

# Temporary .git isolates `git apply` to $PM3_ROOT so it never resolves paths
# against the parent RFIDtools repository.
git -C "$PM3_ROOT" init -q
apply_patch "console streaming/stop patch" "$CONSOLE_PATCH"
apply_patch "help capture patch" "$HELP_PATCH"
apply_patch "cmdscript queue patch" "$CMDSCRIPT_PATCH"
rm -rf "$PM3_ROOT/.git"

portable_dep_step() {
    local file="$1"
    if grep -q '${CMAKE_COMMAND} -E make_directory ${BZIP2_BUILD_DIR}' "$file"; then
        return 0
    fi
    if ! grep -q 'mkdir -p \${BZIP2_BUILD_DIR}' "$file"; then
        echo "portable_dep_step: expected bzip2/lz4 pattern not found in $file" >&2
        exit 1
    fi
    echo ">> portable bzip2/lz4 configure steps in ${file#$PM3_ROOT/}"
    sed -e 's#mkdir -p \${BZIP2_BUILD_DIR}#${CMAKE_COMMAND} -E make_directory ${BZIP2_BUILD_DIR}#' \
        -e 's#mkdir -p \${LZ4_BUILD_DIR}#${CMAKE_COMMAND} -E make_directory ${LZ4_BUILD_DIR}#' \
        -e 's#tar -C \${BZIP2_BUILD_DIR} -x#tar -C ${BZIP2_BUILD_DIR} -x -f -#' \
        -e 's#tar -C \${LZ4_BUILD_DIR} -x#tar -C ${LZ4_BUILD_DIR} -x -f -#' \
        "$file" > "$file.tmp"
    mv "$file.tmp" "$file"
}

portable_dep_step "$PM3_ROOT/client/CMakeLists.txt"
portable_dep_step "$PM3_ROOT/client/experimental_lib/CMakeLists.txt"

if ! verify_all_markers; then
    echo "patch verification failed: one or more expected per-file markers missing in $PM3_ROOT" >&2
    exit 1
fi

printf '%s\n' "$EXPECTED_STAMP" > "$STAMP_FILE"
echo ">> proxmark3 staged sources ready ($PM3_ROOT)"
