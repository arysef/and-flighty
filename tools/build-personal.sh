#!/bin/sh
# Keep the generated pair private and together. It identifies updates to this installation.
set -eu
umask 077
cd "$(dirname "$0")/.."
mkdir -p .local
chmod 700 .local
key=.local/airframe.p12
pass=.local/key.pass
if [ ! -e "$key" ] && [ ! -e "$pass" ]; then
    openssl rand -hex 24 > "$pass"
    keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass:file "$pass" \
        -alias airframe -dname "CN=Airframe Personal Android" -keyalg RSA -keysize 3072 -validity 10000
fi
if [ ! -s "$key" ] || [ ! -s "$pass" ]; then
    echo "Restore the original .local signing files before building an update." >&2
    exit 1
fi
./gradlew --console=plain :app:assembleRelease "$@"
mkdir -p artifacts
version=$(awk -F'"' '/^[[:space:]]*versionName "/ {print $2;exit}' app/build.gradle)
case "$version" in ''|*[!0-9.]*)
    echo "No numeric Airframe version" >&2; exit 1;;
esac
apk="Airframe-$version.apk"
cp app/build/outputs/apk/release/app-release.apk "artifacts/$apk"
(cd artifacts && shasum -a 256 "$apk" > "$apk.sha256")
echo "Built artifacts/$apk"
