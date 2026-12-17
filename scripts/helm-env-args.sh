#!/usr/bin/env bash

build_helm_env_args() {
  local extra_env="$1" pair key value feature_key
  local -a pairs
  EXTRA_ENV_ARGS=()

  if [ -n "$extra_env" ]; then
    IFS=',' read -r -a pairs <<< "$extra_env"
    for pair in "${pairs[@]}"; do
      pair=$(echo "$pair" | xargs)
      [ -z "$pair" ] && continue
      if [[ "$pair" != *=* ]]; then
        echo "Invalid extra env '$pair'. Expected key=value format." >&2
        return 1
      fi

      key=$(echo "${pair%%=*}" | xargs)
      value=$(echo "${pair#*=}" | xargs)
      if [[ ! "$key" =~ ^[A-Z][A-Z0-9_]*$ ]]; then
        echo "Invalid extra env key '$key'. Use uppercase letters, digits, and underscore only." >&2
        return 1
      fi

      if [[ "$key" == FEATURE_* ]]; then
        feature_key=$(printf '%s' "${key#FEATURE_}" | tr '[:upper:]' '[:lower:]')
        if [ -z "$feature_key" ]; then
          echo "Invalid extra env key '$key'. A feature name is required." >&2
          return 1
        fi
        EXTRA_ENV_ARGS+=(--set-string "featureFlags.${feature_key}=${value}")
      else
        EXTRA_ENV_ARGS+=(--set-string "extraEnv.${key}=${value}")
      fi
    done
  fi
}
