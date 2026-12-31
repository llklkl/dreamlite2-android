#!/usr/bin/env bash
# Build a signed release APK on Linux with SDK 35 and JDK 17+.
# Local builds create a key once. CI must supply its own persistent test key.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
: "${sdk:?Set ANDROID_HOME to the Android SDK directory}"
bt="$sdk/build-tools/35.0.0"
android="$sdk/platforms/android-35/android.jar"
if [[ ! -x "$bt/aapt2" || ! -f "$android" ]]; then
    echo 'Install platforms;android-35 and build-tools;35.0.0 first.' >&2
    exit 1
fi

src=app/src/main
pkg=com.llklkl.dreamlite
version_code=${DREAMLITE_VERSION_CODE-2}
version_name=${DREAMLITE_VERSION_NAME:-1.0.1}
if [[ ! "$version_code" =~ ^[1-9][0-9]{0,9}$ ]] || (( version_code > 2100000000 )); then
    echo 'DREAMLITE_VERSION_CODE must be an integer from 1 to 2100000000.' >&2
    exit 1
fi
test_apk=${DREAMLITE_TEST_APK:-0}
if [[ "$test_apk" == 1 ]]; then
    signing=${DREAMLITE_SIGNING_DIR:?Set DREAMLITE_SIGNING_DIR to the CI signing directory}
    if [[ ! -f "$signing/dreamlite.p12" || ! -s "$signing/dreamlite.p12" ||
          ! -f "$signing/password" || ! -s "$signing/password" ||
          "$signing/dreamlite.p12" -ef "$PWD/.signing/dreamlite.p12" ]]; then
        echo 'Test builds require a dedicated CI keystore and password.' >&2
        exit 1
    fi
else
    signing=${DREAMLITE_SIGNING_DIR:-"$PWD/.signing"}
fi
version=1.32.0
aar=${ORT_AAR:-"$PWD/build/onnxruntime-android-$version.aar"}
mkdir -p build dist
work=$(mktemp -d "$PWD/build/apk.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
if [[ ! -f "$aar" ]]; then
    url="https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android"
    curl --fail --location --retry 3 -o "$work/ort.aar" "$url/$version/onnxruntime-android-$version.aar"
    mv "$work/ort.aar" "$aar"
fi
echo "8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628  $aar" | sha256sum -c -
# Only use the runtime itself, excluding the AAR's network telemetry provider.
unzip -q "$aar" classes.jar 'jni/arm64-v8a/*.so' 'jni/x86_64/*.so' -d "$work"
mv "$work/jni" "$work/lib"

# The Gradle namespace is supplied explicitly to standalone AAPT2.
mkdir -p "$work"/{gen,classes}
sed "s/<manifest /<manifest package=\"$pkg\" /" "$src/AndroidManifest.xml" > "$work/AndroidManifest.xml"
resources=(-A licenses)
if [[ -d "$src/assets" ]]; then resources+=(-A "$src/assets"); fi
if [[ -d "$src/res" ]]; then
    "$bt/aapt2" compile --dir "$src/res" -o "$work/res.zip"
    resources+=("$work/res.zip")
fi
if [[ "$test_apk" == 1 ]]; then
    # Keep the Java namespace and launcher class while allowing side-by-side installs.
    mkdir "$work/values"
    echo '<resources><string name="app_name">绘光测试版</string></resources>' > "$work/values/label.xml"
    "$bt/aapt2" compile -o "$work/label.zip" "$work/values/label.xml"
    resources+=(--rename-manifest-package "$pkg.test" -R "$work/label.zip")
fi
"$bt/aapt2" link -I "$android" --manifest "$work/AndroidManifest.xml" \
    --min-sdk-version 29 --target-sdk-version 35 --version-code "$version_code" --version-name "$version_name" \
    --java "$work/gen" -o "$work/app.apk" "${resources[@]}"

find "$src/java" "$work/gen" -name '*.java' -print0 |
    xargs -0 javac --release 11 -encoding UTF-8 -classpath "$android:$work/classes.jar" -d "$work/classes"
(cd "$work/classes" && zip -qr "$work/app.jar" .)
"$bt/d8" --release --min-api 29 --lib "$android" --output "$work" "$work/app.jar" "$work/classes.jar"
(cd "$work" && zip -q -r app.apk classes*.dex lib)
"$bt/zipalign" -P 16 -f 4 "$work/app.apk" "$work/aligned.apk"

key="$signing/dreamlite.p12"
pass="$signing/password"
if [[ "$test_apk" != 1 && ! -e "$key" && ! -e "$pass" ]]; then
    (
        umask 077
        mkdir -p "$signing"
        openssl rand -hex 32 > "$pass"
        keytool -genkeypair -storetype PKCS12 -alias dreamlite -keyalg RSA -keysize 3072 \
            -keystore "$key" -storepass:file "$pass" -validity 10000 -dname 'CN=DreamLite2 Android'
    )
fi
"$bt/apksigner" sign --ks "$key" --ks-key-alias dreamlite --ks-pass "file:$pass" \
    --v4-signing-enabled false --out "$work/signed.apk" "$work/aligned.apk"
"$bt/apksigner" verify --verbose --print-certs "$work/signed.apk"
"$bt/zipalign" -P 16 -c 4 "$work/signed.apk"
mv "$work/signed.apk" dist/dreamlite2.apk
(cd dist && sha256sum dreamlite2.apk | tee dreamlite2.apk.sha256)
