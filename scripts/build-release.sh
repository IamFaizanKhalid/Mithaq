#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

./gradlew :app:assembleRelease -PabiSplits=true --console=plain "$@"

app_name="Mithaq"
version_name="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n1)"
if [[ -z "$version_name" ]]; then
  echo "Could not read versionName from app/build.gradle.kts" >&2
  exit 1
fi

apk_dir="$repo_root/app/build/outputs/apk/release"
out_dir="$repo_root/build/release"
rm -rf "$out_dir"
mkdir -p "$out_dir"

for abi in arm64-v8a armeabi-v7a x86_64 universal; do
  source_apk="$apk_dir/app-${abi}-release.apk"
  if [[ ! -f "$source_apk" ]]; then
    echo "Missing release APK: $source_apk" >&2
    exit 1
  fi
  cp "$source_apk" "$out_dir/${app_name}_v${version_name}_${abi}.apk"
done

echo "Release APKs written to $out_dir:"
ls -1 "$out_dir"
