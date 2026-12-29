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

# Ветка apk: один коммит без истории, в нём APK и release.json, за которым следит приложение.
base=https://raw.githubusercontent.com/MBudkin/UpVoice/apk
json=$(python - "$version" "$notes" "$base/UpVoice-$version.apk" "$apk" <<'P'
import hashlib, json, sys
version, notes, url, apk = sys.argv[1:]
data = open(apk, "rb").read()
print(json.dumps(dict(version=version, notes=notes, url=url, size=len(data), sha256=hashlib.sha256(data).hexdigest())))
P
)
export GIT_INDEX_FILE="$PWD/.git/release-index"
trap 'rm -f "$GIT_INDEX_FILE"' EXIT
git read-tree --empty
put() { git update-index --add --cacheinfo "100644,$1,$2"; }
put "$(git hash-object -w --no-filters "$apk")" "UpVoice-$version.apk"
put "$(printf '%s\n' "$json" | git hash-object -w --stdin)" release.json
git push -f origin "$(git commit-tree "$(git write-tree)" -m "UpVoice $version"):refs/heads/apk"
echo "Готово. Приложения увидят версию $version в течение суток, по кнопке минут через пять."
