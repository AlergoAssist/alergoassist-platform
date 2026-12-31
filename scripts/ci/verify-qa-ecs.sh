#!/usr/bin/env bash
set -euo pipefail

cluster="${QA_CLUSTER_NAME:?QA_CLUSTER_NAME is required}"
[[ "$cluster" =~ ^[A-Za-z0-9_-]{1,255}$ ]]
declare -A images=()
for pair in "$@"; do
  service="${pair%%=*}"
  image="${pair#*=}"
  if [[ "$service" != identity && "$service" != patient && "$service" != appointment && "$service" != consultation && "$service" != notification ]] || [[ "$image" == "$pair" || -z "$image" ]]; then
    echo "Expected service=image arguments for Identity, Patient, Appointment, Consultation or Notification." >&2
    exit 1
  fi
  images["$service"]="$image"
done
services=(identity patient appointment consultation notification)

for index in "${!services[@]}"; do
  service="${services[index]}"
  image="${images[$service]:-}"
  if [[ -z "$image" ]]; then
    continue
  fi
  state="$(aws ecs describe-services --cluster "$cluster" --services "$service" \
    --query 'services[0].[status,desiredCount,runningCount,pendingCount,taskDefinition]' --output text)"
  read -r status desired running pending revision <<< "$state"
  if [[ "$status" != ACTIVE || ! "$desired" =~ ^[1-9][0-9]*$ || "$running" != "$desired" || "$pending" != 0 || "$revision" != arn:* ]]; then
    echo "ECS service $service is not stable with a registered task definition." >&2
    exit 1
  fi

  definitions="$(aws ecs describe-task-definition --task-definition "$revision" \
    --query 'taskDefinition.containerDefinitions[].{name:name,image:image}' --output json)"
  task_rows="$(aws ecs list-tasks --cluster "$cluster" --service-name "$service" \
    --desired-status RUNNING --query 'taskArns[]' --output text)"
  task_arns=()
  while IFS=$'\t' read -r -a row; do
    task_arns+=("${row[@]}")
  done <<< "$task_rows"
  if [[ "${#task_arns[@]}" != "$desired" ]]; then
    echo "ECS service $service did not list its expected number of tasks." >&2
    exit 1
  fi
  declare -A seen=()
  for arn in "${task_arns[@]}"; do
    if [[ "$arn" != arn:* || -v 'seen[$arn]' ]]; then
      echo "ECS service $service returned an invalid or duplicate task ARN." >&2
      exit 1
    fi
    seen["$arn"]=1
  done

  # ECS accepts up to 100 task ARNs per request.
  for ((offset = 0; offset < ${#task_arns[@]}; offset += 100)); do
    batch=("${task_arns[@]:offset:100}")
    aws ecs describe-tasks --cluster "$cluster" --tasks "${batch[@]}" --output json \
      | node scripts/ci/verify-qa-ecs-tasks.mjs "$service" "$revision" "$image" "$definitions" "${batch[@]}"
  done
  printf '%s: %s, %s/%s healthy tasks, %s\n' "$service" "$status" "$running" "$desired" "$revision"
done
