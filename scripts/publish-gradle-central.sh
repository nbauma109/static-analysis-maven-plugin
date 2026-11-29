#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
: "${CENTRAL_TOKEN_USERNAME:?Central publishing token username is required}"
: "${CENTRAL_TOKEN_PASSWORD:?Central publishing token password is required}"

version="$(python3 scripts/gradle-release-bundle.py --print-version)"
bundle=gradle-plugin/build/central-bundle.zip
test -s "$bundle"
token="$(printf '%s:%s' "$CENTRAL_TOKEN_USERNAME" "$CENTRAL_TOKEN_PASSWORD" | base64 -w0)"
echo "::add-mask::$token"
endpoint=https://central.sonatype.com/api/v1/publisher
deployment="$(curl --fail-with-body --silent --show-error --connect-timeout 30 --max-time 600 \
    --header "Authorization: Bearer $token" \
    --form "bundle=@$bundle;type=application/octet-stream" \
    "$endpoint/upload?publishingType=AUTOMATIC&name=static-analysis-gradle-plugin-$version")"
if [[ ! "$deployment" =~ ^[0-9a-fA-F-]{36}$ ]]; then
    echo "Central did not return a deployment identifier." >&2
    exit 1
fi
echo "Gradle Central deployment: $deployment"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    printf 'Gradle Central deployment: `%s`\n' "$deployment" >> "$GITHUB_STEP_SUMMARY"
fi

for attempt in $(seq 1 90); do
    response="$(curl --fail-with-body --silent --show-error --connect-timeout 30 --max-time 60 \
        --retry 3 --request POST --header "Authorization: Bearer $token" \
        "$endpoint/status?id=$deployment")"
    state="$(jq -er '.deploymentState' <<< "$response")"
    echo "Central deployment status: $state"
    case "$state" in
        PUBLISHED) exit 0 ;;
        FAILED)
            jq '.errors' <<< "$response" >&2
            exit 1
            ;;
        PENDING|VALIDATING|VALIDATED|PUBLISHING) sleep 15 ;;
        *)
            echo "Unexpected Central deployment status: $state" >&2
            exit 1
            ;;
    esac
done

echo "Central deployment $deployment has not completed. Inspect it in the Portal before retrying." >&2
exit 1
