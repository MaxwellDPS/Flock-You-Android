#!/bin/bash
# Writes update-sideload.json, the file a sideload build reads from a GitHub release to update
# itself (com.flockyou.update.GitHubReleases, docs/SELF_UPDATE.md). Used by the sideload release
# job of android-ci.yml and by release-on-tag.yml, after ci-release-signing.sh sign.
#
#   ci-update-feed.sh <apk> <signing mode> <cert sha256> <tag> <output file>
#
# <signing mode> is what ci-release-signing.sh decided: "keystore" is written as
# "signing": "permanent", "ephemeral" as "one-off". The app never offers a one-off release.
# Package name and version are read from the APK itself, so the file cannot disagree with it.
set -euo pipefail

apk="${1:?apk}"
mode="${2:?signing mode}"
cert="$(printf '%s' "${3:?certificate SHA-256}" | tr 'A-F' 'a-f')"
tag="${4:?tag}"
out="${5:?output file}"
: "${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set}"

case "${mode}" in
    keystore) signing="permanent" ;;
    ephemeral) signing="one-off" ;;
    *) echo "::error::Unknown signing mode '${mode}'"; exit 1 ;;
esac
if ! printf '%s' "${cert}" | grep -Eq '^[0-9a-f]{64}$'; then
    echo "::error::'${cert}' is not a certificate SHA-256"
    exit 1
fi

build_tools="$(ls -d "${ANDROID_HOME:?ANDROID_HOME must be set}"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
if [ -z "${build_tools}" ] || [ ! -x "${build_tools}aapt2" ]; then
    echo "::error::aapt2 not found under ${ANDROID_HOME}/build-tools"
    exit 1
fi
badging="$("${build_tools}aapt2" dump badging "${apk}")"
# First line: package: name='com.flockyou' versionCode='16199' versionName='0.1.61' ...
package_line="$(sed -n '/^package: /{p;q;}' <<<"${badging}")"
field() { printf '%s\n' "${package_line}" | sed -n "s/^.* $1='\([^']*\)'.*$/\1/p"; }
package="$(field name)"
version_code="$(field versionCode)"
version_name="$(field versionName)"
if [ -z "${package}" ] || [ -z "${version_code}" ] || [ -z "${version_name}" ]; then
    echo "::error::Could not read package name and version of ${apk}"
    exit 1
fi

size="$(wc -c < "${apk}" | tr -d ' ')"
sha="$(openssl dgst -sha256 -r "${apk}" | cut -d' ' -f1)"

jq -n \
    --arg package "${package}" \
    --argjson versionCode "${version_code}" \
    --arg versionName "${version_name}" \
    --arg signing "${signing}" \
    --arg cert "${cert}" \
    --arg url "https://github.com/${GITHUB_REPOSITORY}/releases/download/${tag}/$(basename "${apk}")" \
    --argjson size "${size}" \
    --arg sha "${sha}" \
    '{package: $package, flavor: "sideload", versionCode: $versionCode, versionName: $versionName,
      signing: $signing, certSha256: $cert, apk: {url: $url, size: $size, sha256: $sha}}' \
    > "${out}"
cat "${out}"
if [ "${signing}" != "permanent" ]; then
    echo "::notice title=Not offered as an update::Signed with a one-off key, so installed apps will not offer this release as an update."
fi
