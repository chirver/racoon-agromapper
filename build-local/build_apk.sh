#!/usr/bin/env bash
# Compila el APK SIN Android Studio ni Gradle (útil en entornos sin acceso a Google Maven).
#   FLAVOR=parrot (por defecto) → «Racoon Mapper»: Bluegrass/Disco, ARSDK3. Id com.racoonair.mapper.
#   FLAVOR=ardupilot            → «Racoon Mapper ArduPilot»: ArduCopter/ArduPlane por MAVLink (radio USB).
#   FLAVOR=freeflight           → «Racoon FreeFlight»: vuelo libre, ajustes y calibraciones (ARSDK3). Id com.racoonair.freeflight.
#   FLAVOR=anafi                → «Racoon Mapper ANAFI»: ANAFI, GroundSDK 1.8. Id com.racoonair.mapper.anafi.
# Requisitos (rutas por variables de entorno):
#   KOTLINC     -> kotlinc/bin/kotlinc (Kotlin 2.0.x)
#   ANDROID_JAR -> android.jar de API 31
#   DX_JAR      -> dx-30.x.jar (viene dentro de dex2jar/dex-tools)
#   D8_JAR      -> jar con com.android.tools.r8.D8 (r8.jar de build-tools, o el jadx-*-all.jar que lo incluye).
#                  Obligatorio en anafi; si está definido se usa también en parrot.
#   STDLIB_JAR  -> kotlin-stdlib.jar
#   AAPT2       -> aapt2 (p. ej. el que trae apktool en prebuilt/linux/aapt2_64)
# Usa build-local/arsdk-3.14.dex (ARSDK3). En anafi compila GroundSDK 1.8.0 desde el código oficial de Parrot
# (third_party/groundsdk) con sus dependencias compiladas desde su código (build-local/groundsdk-deps.jar,
# ver build-local/build_groundsdk_deps.sh). Las librerías nativas de GroundSDK van en app/src/anafi/jniLibs.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
SRC="$ROOT/app/src"
FLAVOR="${FLAVOR:-parrot}"
OUT="${OUT:-$ROOT/build-local/out}/$FLAVOR"
VERSION_CODE="${VERSION_CODE:-1}"
VERSION_NAME="${VERSION_NAME:-0.1}"
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/apk/lib" "$OUT/gen"

case "$FLAVOR" in
  parrot) PKG=com.racoonair.mapper; MANIFEST="$SRC/main/AndroidManifest.xml"; EXTRA_CP=""; EXTRA_PKGS="" ;;
  anafi)  PKG=com.racoonair.mapper.anafi; MANIFEST="$SRC/anafi/AndroidManifest.xml"; EXTRA_CP=":$HERE/groundsdk-deps.jar"
          EXTRA_PKGS="--extra-packages com.parrot.drone.groundsdk:com.parrot.drone.groundsdk.arsdkengine:com.parrot.drone.groundsdk.sdkcore" ;;
  ardupilot) PKG=com.racoonair.mapper.ardupilot; MANIFEST="$SRC/ardupilot/AndroidManifest.xml"; EXTRA_CP=""; EXTRA_PKGS="" ;;
  # «Racoon FreeFlight»: vuelo libre, ajustes y calibraciones de Bluegrass/Disco (ARSDK3). Usa el enlace del sabor parrot.
  freeflight) PKG=com.racoonair.freeflight; MANIFEST="$SRC/freeflight/AndroidManifest.xml"; EXTRA_CP=""; EXTRA_PKGS=""; EXTRA_SRC="$SRC/parrot/java" ;;
  *) echo "FLAVOR desconocido: $FLAVOR"; exit 1 ;;
esac
echo "== Sabor: $FLAVOR ($PKG) =="

echo "[0/6] Recursos + manifest + clases R (aapt2)"
python3 - "$MANIFEST" "$OUT/AndroidManifest.xml" <<'PYEOF'
import sys
src = open(sys.argv[1]).read().replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
  '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.racoonair.mapper">')
open(sys.argv[2], 'w').write(src)
PYEOF
RES_ZIPS=("$OUT/res-main.zip")
"$AAPT2" compile --dir "$SRC/main/res" -o "$OUT/res-main.zip"
if [ "$FLAVOR" = anafi ]; then
  # Recursos oficiales de GroundSDK; los del sabor van ENCIMA (-R) para cambiar solo lo que hace falta.
  for m in groundsdk arsdkengine sdkcore; do
    "$AAPT2" compile --dir "$ROOT/third_party/groundsdk/res/$m" -o "$OUT/res-gsdk-$m.zip"; RES_ZIPS+=("$OUT/res-gsdk-$m.zip")
  done
fi
if [ -d "$SRC/$FLAVOR/res" ]; then "$AAPT2" compile --dir "$SRC/$FLAVOR/res" -o "$OUT/res-$FLAVOR.zip"; RES_ZIPS+=(-R "$OUT/res-$FLAVOR.zip"); fi
# El código vive en com.racoonair.mapper; el id de la app puede cambiar (ANAFI) para instalarse a la vez.
"$AAPT2" link -I "$ANDROID_JAR" --manifest "$OUT/AndroidManifest.xml" -o "$OUT/base.apk" \
  --min-sdk-version 26 --target-sdk-version 29 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --rename-manifest-package "$PKG" --java "$OUT/gen" $EXTRA_PKGS \
  --auto-add-overlay $( [ -d "$SRC/main/assets" ] && echo -A "$SRC/main/assets" ) "${RES_ZIPS[@]}"
if [ "$FLAVOR" = anafi ]; then
  echo "[0b/6] GroundSDK 1.8.0 (código oficial) → .class"
  find "$OUT/gen" "$ROOT/third_party/groundsdk/java" -name '*.java' > "$OUT/gsdk-src.txt"
  javac -nowarn --release 8 -cp "$ANDROID_JAR:$HERE/groundsdk-deps.jar:$STDLIB_JAR" \
    -encoding UTF-8 -d "$OUT/classes" @"$OUT/gsdk-src.txt" 2>&1 | grep -v '^Note:\|^warning:\|^1 warning' || true
  [ -f "$OUT/classes/com/parrot/drone/groundsdk/GroundSdk.class" ] || { echo "ERROR compilando GroundSDK"; exit 1; }
else
  javac -nowarn --release 8 -d "$OUT/classes" $(find "$OUT/gen" -name '*.java')
fi
if [ "$FLAVOR" = ardupilot ]; then
  echo "[0c/6] usb-serial-for-android (MIT) → .class"
  javac -nowarn --release 8 -cp "$ANDROID_JAR" -encoding UTF-8 -d "$OUT/classes" \
    $(find "$ROOT/third_party/usb-serial-for-android/java" -name '*.java') 2>&1 | grep -v '^Note:' || true
  [ -f "$OUT/classes/com/hoho/android/usbserial/driver/UsbSerialProber.class" ] || { echo "ERROR compilando usb-serial"; exit 1; }
fi

echo "[1/6] Kotlin → .class"
"$KOTLINC" "$SRC/main/java" ${EXTRA_SRC:-} "$SRC/$FLAVOR/java" -cp "$ANDROID_JAR:$ROOT/app/libs/arsdk-3.14-classes.jar$EXTRA_CP:$OUT/classes" \
  -d "$OUT/classes" -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -no-reflect -nowarn
(cd "$OUT/classes" && zip -qr ../app.jar .)

echo "[2/6] kotlin-stdlib limpio"
mkdir -p "$OUT/std" && (cd "$OUT/std" && unzip -qo "$STDLIB_JAR" -x 'META-INF/*' && find . -name module-info.class -delete && zip -qr ../stdlib.jar .)

echo "[3/6] .class → classes.dex (dx)"
DX_IN=("$OUT/app.jar" "$OUT/stdlib.jar")
[ "$FLAVOR" = anafi ] && DX_IN+=("$HERE/groundsdk-deps.jar")
# D8 siempre que esté (D8JAR de env.sh): la kotlin-stdlib 2.x trae lambdas invokedynamic (compareBy, sortedBy…)
# y con dx la app se cae con NoSuchMethodError LambdaMetafactory al planificar alas.
D8_JAR="${D8_JAR:-${D8JAR:-}}"
if [ -n "${D8_JAR:-}" ]; then
  # D8 traduce las lambdas de Java 8 (GroundSDK las usa); dx no, y Android no tiene LambdaMetafactory.
  java -Xmx3g -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api 26 --lib "$ANDROID_JAR" \
    --output "$OUT/dex" "${DX_IN[@]}"
else
  echo "AVISO: sin D8 (dx) la kotlin-stdlib puede fallar en el móvil (LambdaMetafactory)."
  [ "$FLAVOR" = anafi ] && { echo "ERROR: la app ANAFI necesita D8 (variable D8_JAR): dx no traduce las lambdas de GroundSDK"; exit 1; }
  java -Xmx3g -cp "$DX_JAR" com.android.dx.command.Main --dex --min-sdk-version=26 --multi-dex \
    --output="$OUT/dex" "${DX_IN[@]}"
fi
DEXES=()
n=0
for f in $(ls "$OUT/dex" | grep '\.dex$' | sort -V); do n=$((n+1)); d=$( [ $n = 1 ] && echo classes.dex || echo classes$n.dex ); cp "$OUT/dex/$f" "$OUT/apk/$d"; DEXES+=("$d"); done
n=$((n+1)); cp "$HERE/arsdk-3.14.dex" "$OUT/apk/classes$n.dex"; DEXES+=("classes$n.dex")

echo "[5/6] dex + librerías nativas"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
cp -r "$SRC/main/jniLibs/." "$OUT/apk/lib/"
[ -d "$SRC/$FLAVOR/jniLibs" ] && cp -r "$SRC/$FLAVOR/jniLibs/." "$OUT/apk/lib/"
cp "$ROOT/LICENSE-ARSDK.txt" "$OUT/apk/" 2>/dev/null || true
(cd "$OUT/apk" && zip -qr -X ../unsigned.apk "${DEXES[@]}" lib LICENSE-ARSDK.txt)

echo "[6/6] Firma (v1, clave de depuración)"
KS="$HERE/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias racoon \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Racoon Mapper Debug,O=Racoon Air,C=ES" >/dev/null
fi
NAME="racoon-mapper-$FLAVOR.apk"
cp "$OUT/unsigned.apk" "$OUT/$NAME"
jarsigner -keystore "$KS" -storepass android -keypass android -sigalg SHA256withRSA -digestalg SHA-256 \
  "$OUT/$NAME" racoon >/dev/null
echo "OK → $OUT/$NAME"
