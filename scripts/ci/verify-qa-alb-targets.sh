#!/usr/bin/env bash
set -euo pipefail

cluster="${1:?ECS cluster is required}"
target_groups="${2:?Target-group JSON is required}"
aws_cli="${AWS_CLI:-aws}"
attempts="${ALB_TARGET_HEALTH_ATTEMPTS:-5}"
timeout_seconds="${AWS_CLI_TIMEOUT_SECONDS:-30}"
sleep_seconds="${ALB_TARGET_HEALTH_SLEEP_SECONDS:-10}"

[[ "$cluster" =~ ^[A-Za-z0-9_-]{1,255}$ ]]
[[ "$attempts" =~ ^[1-9][0-9]*$ && "$timeout_seconds" =~ ^[1-9][0-9]*$ && "$sleep_seconds" =~ ^[0-9]+$ ]]
jq -e 'type == "object" and length > 0 and all(to_entries[];
  (.key == "identity" or .key == "patient" or .key == "appointment" or .key == "notification") and
  (.value | type == "string" and startswith("arn:")))' <<< "$target_groups" >/dev/null || {
  echo 'ALB target-group configuration is invalid.' >&2
  exit 1
}

run_aws_json() {
  local error_file="$1"
  shift
  local result status
  result="$(timeout "${timeout_seconds}s" "$aws_cli" "$@" 2>"$error_file")" || {
    status=$?
    if ((status == 124)); then
      echo "AWS CLI timed out while running: $*" >&2
    else
      echo "AWS CLI failed while running: $*" >&2
      sed -n '1p' "$error_file" >&2
    fi
    return 1
  }
  printf '%s' "$result"
}

while IFS=$'\t' read -r service target_group; do
  service="${service//$'\r'/}"
  target_group="${target_group//$'\r'/}"
  task_error_file="$(mktemp)"
  task_arns="$(run_aws_json "$task_error_file" ecs list-tasks --cluster "$cluster" --service-name "$service" \
    --desired-status RUNNING --query 'taskArns[]' --output text)" || { rm -f "$task_error_file"; exit 1; }
  rm -f "$task_error_file"
  mapfile -t task_arn_list < <(printf '%s\n' "$task_arns" | tr '\t' '\n' | sed '/^$/d')
  ((${#task_arn_list[@]} > 0)) && [[ "${task_arn_list[0]}" != None ]] || {
    echo "No running ECS tasks found for ALB target validation: $service." >&2
    exit 1
  }

  task_error_file="$(mktemp)"
  task_json="$(run_aws_json "$task_error_file" ecs describe-tasks --cluster "$cluster" --tasks "${task_arn_list[@]}" --output json)" || {
    rm -f "$task_error_file"
    exit 1
  }
  rm -f "$task_error_file"
  task_ips="$(jq -c '[.tasks[]? | .attachments[]?.details[]? |
    select(.name == "privateIPv4Address") | .value] | unique' <<< "$task_json")" || {
    echo "ECS task response is not valid JSON for ALB target validation: $service." >&2
    exit 1
  }
  jq -e 'length > 0' <<< "$task_ips" >/dev/null || {
    echo "No private IPs found for current ECS tasks: $service." >&2
    exit 1
  }

  for ((attempt = 1; attempt <= attempts; attempt++)); do
    error_file="$(mktemp)"
    trap 'rm -f "$error_file"' RETURN
    if health="$(run_aws_json "$error_file" elbv2 describe-target-health --target-group-arn "$target_group" --output json)"; then
      if ! jq -e 'type == "object"' <<< "$health" >/dev/null; then
        echo "ALB returned invalid JSON for $service (attempt $attempt/$attempts)." >&2
        rm -f "$error_file"
        trap - RETURN
        exit 1
      else
        matched="$(jq -c --argjson expected "$task_ips" '
          if ((.TargetHealthDescriptions? | type) != "array") then null
          else [.TargetHealthDescriptions[] |
            select(.Target?.Id as $id | ($expected | index($id)) != null)]
          end' <<< "$health")"
        if [[ "$matched" == null ]]; then
          reason='ALB returned null or omitted targetHealthDescriptions'
        else
          states="$(jq -r 'map(.TargetHealth?.State // "missing") | unique | join(",")' <<< "$matched")"
          matched_count="$(jq 'length' <<< "$matched")"
          expected_count="$(jq 'length' <<< "$task_ips")"
          if [[ "$matched_count" == "$expected_count" ]] &&
             jq -e 'length > 0 and all(.[]; (.TargetHealth?.State // "") == "healthy")' <<< "$matched" >/dev/null; then
            echo "ALB targets healthy for current ECS tasks: $service."
            rm -f "$error_file"
            trap - RETURN
            break
          fi
          reason="current target states=$states; matched=$matched_count/$expected_count"
        fi
        if ((attempt == attempts)); then
          echo "ALB target validation failed for $service after $attempts attempts: $reason." >&2
          rm -f "$error_file"
          trap - RETURN
          exit 1
        fi
        echo "ALB target validation pending for $service (attempt $attempt/$attempts): $reason; retrying." >&2
      fi
    else
      rm -f "$error_file"
      trap - RETURN
      exit 1
    fi
    rm -f "$error_file"
    trap - RETURN
    sleep "$sleep_seconds"
  done
done < <(jq -r 'to_entries[] | [.key,.value] | @tsv' <<< "$target_groups")
