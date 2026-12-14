#!/bin/bash
# Build manual do APK (sem Gradle) — MultiTV 1.0 (codigo novo).
#
# Pipeline: aapt2 + javac + d8 + zipalign + apksigner, tudo LOCAL
# (nenhuma rede neste build). Bibliotecas: os AARs locais em
# libs-aar/ (media3 1.4.1 completo + recyclerview/core).
#
# Uso: ./build-apk.sh
set -euo pipefail

PROJ="$(cd "$(dirname "$0")" && pwd)"
TC="$HOME/workspace/android-toolchain"
export JAVA_HOME="$TC/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$TC/android-sdk"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
B="$PROJ/build/manual"

VERSION_CODE=4
VERSION_NAME="1.3"

KS_PASS="$(grep '^storepass:' "$PROJ/keystore-credenciais.txt" | awk '{print $2}')"
KEY_PASS="$(grep '^keypass:' "$PROJ/keystore-credenciais.txt" | awk '{print $2}')"

# pacote de cada AAR conhecido (para gerar o R da biblioteca)
declare -A AAR_PKG=(
    ["media3-ui-1.4.1"]="androidx.media3.ui"
    ["media3-exoplayer-1.4.1"]="androidx.media3.exoplayer"
    ["recyclerview-1.3.2"]="androidx.recyclerview"
    ["core-1.13.1"]="androidx.core"
    ["core-ktx-1.13.1"]="androidx.core.ktx"
    ["customview-1.1.0"]="androidx.customview"
    ["customview-poolingcontainer-1.0.0"]="androidx.customview.poolingcontainer"
    ["lifecycle-runtime-2.6.2"]="androidx.lifecycle.runtime"
    ["exifinterface-1.3.7"]="androidx.exifinterface"
    ["media-1.7.0"]="androidx.media"
    ["versionedparcelable-1.1.1"]="androidx.versionedparcelable"
    ["interpolator-1.0.0"]="androidx.interpolator"
)

rm -rf "$B"
mkdir -p "$B/gen" "$B/classes" "$B/dex" "$B/libs" "$B/libres"

echo "[0/7] extrai classes.jar e resources dos AARs locais"
LIBJARS=""
DEX_INPUTS=()
LIBRES_ZIPS=()
LIB_RS=()
for aar in "$PROJ"/libs-aar/*.aar; do
    name="$(basename "$aar" .aar)"
    unzip -o -q "$aar" classes.jar -d "$B/aar-$name"
    cp "$B/aar-$name/classes.jar" "$B/libs/$name.jar"
    unzip -l "$aar" > "$B/list-$name.txt"
    if grep -qE "^\s*[0-9]+\s+.*libs/[^ ]*\.jar" "$B/list-$name.txt"; then
        unzip -o -q "$aar" "libs/*.jar" -d "$B/aar-$name"
        for j in "$B/aar-$name"/libs/*.jar; do
            cp "$j" "$B/libs/$name-$(basename "$j")"
        done
    fi
    if grep -qE "res/" "$B/list-$name.txt"; then
        unzip -o -q "$aar" "res/*" "R.txt" -d "$B/aar-$name" || true
        if [ -d "$B/aar-$name/res" ]; then
            "$BT/aapt2" compile --dir "$B/aar-$name/res" -o "$B/libres/$name.zip"
            LIBRES_ZIPS+=("$B/libres/$name.zip")
            pkg="${AAR_PKG[$name]:-}"
            if [ -n "$pkg" ] && [ -f "$B/aar-$name/R.txt" ]; then
                LIB_RS+=("$name|$pkg|$B/aar-$name/R.txt")
            fi
        fi
    fi
done
for j in "$B"/libs/*.jar "$PROJ"/libs-aar/*.jar; do
    [ -f "$j" ] || continue
    LIBJARS="$LIBJARS:$j"
    DEX_INPUTS+=("$j")
done
echo "    libs prontas"

echo "[1/7] aapt2 compile (recursos do app)"
"$BT/aapt2" compile --dir "$PROJ/app/src/main/res" -o "$B/compiled-res.zip"

echo "[2/7] aapt2 link (app + bibliotecas, gera R do app e simbolos finais)"
"$BT/aapt2" link -o "$B/app-unsigned.apk" -I "$JAR" \
    --manifest "$PROJ/app/src/main/AndroidManifest.xml" \
    --java "$B/gen" \
    --output-text-symbols "$B/symbols.txt" \
    --auto-add-overlay \
    --min-sdk-version 26 --target-sdk-version 34 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    "$B/compiled-res.zip" "${LIBRES_ZIPS[@]}"

echo "[3/7] gera o R.java de cada biblioteca a partir dos simbolos finais"
for entry in "${LIB_RS[@]}"; do
    IFS='|' read -r lname lpkg lrtxt <<< "$entry"
    outdir="$B/gen/$(echo "$lpkg" | tr '.' '/')"
    mkdir -p "$outdir"
    python3 "$PROJ/tools/gen_lib_r.py" "$B/symbols.txt" "$lrtxt" "$lpkg" "$outdir/R.java"
done

echo "[4/7] javac (fontes + R gerados, bytecode Java 8)"
find "$PROJ/app/src/main/java" "$B/gen" -name "*.java" > "$B/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 8 -cp "$JAR$LIBJARS" \
    -d "$B/classes" @"$B/sources.txt"

echo "[5/7] d8 (DEX)"
(cd "$B/classes" && "$JAVA_HOME/bin/jar" cf ../classes.jar .)
"$BT/d8" --min-api 26 --lib "$JAR" --output "$B/dex" "$B/classes.jar" "${DEX_INPUTS[@]}"
ls -la "$B/dex"

echo "[6/7] empacota os DEX e alinha"
cp "$B/app-unsigned.apk" "$B/app-with-dex.apk"
(cd "$B" && zip -j app-with-dex.apk dex/*.dex > /dev/null)
"$BT/zipalign" -f -p 4 "$B/app-with-dex.apk" "$B/app-aligned.apk"

echo "[7/7] assina (keystore propria do projeto, alias multitv)"
"$BT/apksigner" sign \
    --ks "$PROJ/multitv.keystore" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
    --out "$PROJ/multitv-$VERSION_NAME.apk" "$B/app-aligned.apk"

"$BT/apksigner" verify "$PROJ/multitv-$VERSION_NAME.apk"
echo "APK pronto: $PROJ/multitv-$VERSION_NAME.apk"
ls -la "$PROJ/multitv-$VERSION_NAME.apk"
sha256sum "$PROJ/multitv-$VERSION_NAME.apk"
