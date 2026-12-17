#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CHART_DIR="${ROOT_DIR}/.helm/data-access-api"
source "${ROOT_DIR}/scripts/helm-env-args.sh"

assert_env() {
  local manifest="$1" name="$2" expected="$3"
  awk -v name="$name" -v expected="$expected" '
    $0 ~ "^[[:space:]]*- name: " name "$" {
      count++
      getline
      gsub(/^[[:space:]]+/, "")
      actual = $0
    }
    END {
      if (count != 1 || actual != expected) {
        printf "ERROR: %s: expected one entry with %s, got %d with %s\n", name, expected, count, actual > "/dev/stderr"
        exit 1
      }
    }
  ' <<< "$manifest"
}

build_helm_env_args 'FEATURE_ENABLE_DEV_TOKEN=false,FEATURE_DISABLE_SECURITY=false,FEATURE_EXAMPLE_FLAG=override,OTHER_SETTING=extra'
rc_chart="$(helm template feature-test "${CHART_DIR}" \
  --values "${CHART_DIR}/values/rc-feature.yaml" \
  --set spring.profile=preview --set aws.region=eu-west-2 \
  --set-string featureFlags.unchanged_flag=unchanged \
  "${EXTRA_ENV_ARGS[@]}")"

assert_env "$rc_chart" FEATURE_ENABLE_DEV_TOKEN 'value: "false"'
assert_env "$rc_chart" FEATURE_DISABLE_SECURITY 'value: "false"'
assert_env "$rc_chart" FEATURE_EXAMPLE_FLAG 'value: "override"'
assert_env "$rc_chart" FEATURE_UNCHANGED_FLAG 'value: "unchanged"'
assert_env "$rc_chart" OTHER_SETTING 'value: "extra"'

build_helm_env_args 'FEATURE_ENABLE_DEV_TOKEN=true,FEATURE_DISABLE_SECURITY=false'
enabled_chart="$(helm template feature-test "${CHART_DIR}" \
  --values "${CHART_DIR}/values/rc-feature.yaml" \
  --set spring.profile=preview --set aws.region=eu-west-2 \
  "${EXTRA_ENV_ARGS[@]}")"
assert_env "$enabled_chart" FEATURE_ENABLE_DEV_TOKEN 'value: "true"'
assert_env "$enabled_chart" FEATURE_DISABLE_SECURITY 'value: "false"'

baseline_chart="$(helm template feature-test "${CHART_DIR}" \
  --values "${CHART_DIR}/values/rc-feature.yaml" \
  --set spring.profile=preview --set aws.region=eu-west-2)"

assert_env "$baseline_chart" FEATURE_ENABLE_DEV_TOKEN 'value: "true"'
assert_env "$baseline_chart" FEATURE_DISABLE_SECURITY 'value: "false"'

production_chart="$(helm template feature-test "${CHART_DIR}" \
  --values "${CHART_DIR}/values/production.yaml" \
  --set spring.profile=main --set aws.region=eu-west-2)"

assert_env "$production_chart" FEATURE_ENABLE_DEV_TOKEN 'valueFrom:'
assert_env "$production_chart" FEATURE_DISABLE_SECURITY 'valueFrom:'

if build_helm_env_args 'FEATURE_=false' 2>/dev/null; then
  echo "ERROR: A feature flag without a name was accepted." >&2
  exit 1
fi

echo "Preset feature flags render once; other environment variables remain in extraEnv."
