#!/usr/bin/env bash
# Собирает APK и публикует выпуск, который увидят установленные приложения.
# Использование: tools/release.sh "Что нового"
set -euo pipefail
cd "$(dirname "$0")/.."

notes="${1:?Напишите, что нового}"
version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
# С другим ключом Android не поставит обновление поверх прежней версии.
signer=1a97d02f06ed21d6a64f9c763026682f6fb12f223f882f9b7aa7f749062d217c

[ -z "$(git status --porcelain)" ] || { echo "Есть незакоммиченные изменения" >&2; exit 1; }
git fetch -q origin
[ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] || { echo "Сначала git push" >&2; exit 1; }

./gradlew testDebugUnitTest lintDebug assembleRelease
sdk=$(cygpath -m "${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}")
apksigner=$(ls "$sdk"/build-tools/*/lib/apksigner.jar | sort -V | tail -n 1)
java -jar "$apksigner" verify --print-certs app/build/outputs/apk/release/app-release.apk | grep -q "$signer" \
  || { echo "APK подписан не тем ключом" >&2; exit 1; }

mkdir -p dist
apk="dist/UpVoice-$version.apk"
cp app/build/outputs/apk/release/app-release.apk "$apk"
gh release create "v$version" "$apk" --target main --title "UpVoice $version" --notes "$notes"
