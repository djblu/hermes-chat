#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK}"
export PATH="$JAVA_HOME/bin:$PATH"
tools="$ANDROID_HOME/build-tools/35.0.0"
platform="$ANDROID_HOME/platforms/android-35/android.jar"
keystore="${HERMES_SIGNING_KEYSTORE:-$PWD/.signing/hermes-chat.p12}"
# Keep signing updates with the original key if it was created before the rename.
if [[ -z "${HERMES_SIGNING_KEYSTORE:-}" && ! -f "$keystore" && -f "$PWD/.signing/hermes-lan.p12" ]]; then
    keystore="$PWD/.signing/hermes-lan.p12"
fi
mkdir -p build/{classes,dex,dependencies} dist

fetch() {
    local relative="$1" target="build/dependencies/${1##*/}"
    if [[ ! -s "$target" ]]; then
        curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$relative" -o "$target.tmp"
        mv "$target.tmp" "$target"
    fi
}

fetch com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9.jar
fetch com/squareup/okio/okio/1.17.2/okio-1.17.2.jar
./tailnet/build-native.sh
classpath="build/dependencies/okhttp-3.14.9.jar:build/dependencies/okio-1.17.2.jar"
mkdir -p build/generated
"$tools/aapt2" compile --dir app/src/main/res -o build/resources.zip
"$tools/aapt2" link -I "$platform" --manifest app/src/main/AndroidManifest.xml \
    --version-code 32 --version-name 1.0.1 --java build/generated -o build/unsigned.apk build/resources.zip
mapfile -t sources < <(find app/src/main/java build/generated -name '*.java' | sort)
javac --release 8 -classpath "$platform:$classpath" -d build/classes "${sources[@]}"
jar cf build/app-classes.jar -C build/classes .
"$tools/d8" --release --min-api 26 --lib "$platform" --output build/dex \
    build/app-classes.jar ${classpath//:/ }
(cd build/dex && jar uf ../unsigned.apk classes*.dex)
(cd build/native && jar uf ../unsigned.apk assets/licenses \
    lib/arm64-v8a/libhermestailnet.so lib/armeabi-v7a/libhermestailnet.so lib/x86_64/libhermestailnet.so)
"$tools/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

if [[ -z "${HERMES_SIGNING_KEYSTORE:-}" ]]; then
    umask 077
    mkdir -p .signing
    if [[ ! -s .signing/password ]]; then openssl rand -hex 24 > .signing/password; fi
    HERMES_KEYSTORE_PASSWORD="$(cat .signing/password)"
    export HERMES_KEYSTORE_PASSWORD
    if [[ ! -f "$keystore" ]]; then
        keytool -genkeypair -keystore "$keystore" -storetype PKCS12 \
            -storepass:env HERMES_KEYSTORE_PASSWORD -alias hermes -keyalg RSA \
            -keysize 3072 -validity 10000 -dname 'CN=Hermes Chat'
    fi
    umask 022
fi

"$tools/apksigner" sign --ks "$keystore" --ks-key-alias "${HERMES_KEY_ALIAS:-hermes}" \
    --v4-signing-enabled false --ks-pass env:HERMES_KEYSTORE_PASSWORD --out dist/hermes-chat.apk build/aligned.apk
"$tools/apksigner" verify --verbose dist/hermes-chat.apk
