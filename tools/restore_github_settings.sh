#!/usr/bin/env bash
# Reapply Muon's repository security settings (docs/ci.md). On GitHub Free, switching visibility
# between private and public drops branch protection and rulesets. Safe to rerun: every write
# is a PUT, or a POST/DELETE only after a read shows the object missing or extra.
#
# Usage: tools/restore_github_settings.sh [--dry-run] [OWNER/REPO]   (default averylicious/muon)
# Needs an authenticated gh with admin access. --dry-run still reads, but prints every write.
set -euo pipefail

dry_run=false
repo=averylicious/muon
for arg in "$@"; do
  case "$arg" in
    --dry-run) dry_run=true ;;
    -h|--help) sed -n '2,7p' "$0"; exit 0 ;;
    -*) echo "Unknown option: $arg" >&2; exit 2 ;;
    *) repo=$arg ;;
  esac
done
[[ "$repo" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || { echo "Invalid repository: $repo" >&2; exit 2; }
api="repos/$repo"
# GitHub Actions' app ID, as main's existing required checks record it.
actions_app=15368

write() {
  local method=$1 path=$2 body=${3:-}
  if $dry_run; then
    echo "DRY RUN: $method $path"
    [[ -z "$body" ]] || printf '%s\n' "$body" | python3 -I -m json.tool
    return
  fi
  if [[ -n "$body" ]]; then
    printf '%s' "$body" | gh api -X "$method" "$path" --input - >/dev/null
  else
    gh api -X "$method" "$path" >/dev/null
  fi
  echo "OK: $method $path"
}

# Prints the response, or {} when the object does not exist; any other failure stops the script.
read_or_empty() {
  local out err
  err=$(mktemp)
  if out=$(gh api "$1" 2>"$err"); then
    rm -f "$err"
    printf '%s' "$out"
  elif grep -q 'HTTP 404' "$err"; then
    rm -f "$err"
    printf '{}'
  else
    cat "$err" >&2
    rm -f "$err"
    exit 1
  fi
}

echo "== Actions permissions"
write PUT "$api/actions/permissions" '{"enabled": true, "allowed_actions": "all", "sha_pinning_required": true}'
write PUT "$api/actions/permissions/workflow" \
  '{"default_workflow_permissions": "read", "can_approve_pull_request_reviews": false}'

echo "== Vulnerability alerts and Dependabot security updates"
write PUT "$api/vulnerability-alerts"
write PUT "$api/automated-security-fixes"

echo "== release environment (v* tags only)"
# A PUT without reviewers could drop ones added in the GUI, so existing protection is carried over.
environment=$(read_or_empty "$api/environments/release" | python3 -I -c '
import json, sys
current = json.load(sys.stdin)
body = {"deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": True}}
for rule in current.get("protection_rules", []):
    if rule["type"] == "required_reviewers":
        body["reviewers"] = [{"type": r["type"], "id": r["reviewer"]["id"]} for r in rule["reviewers"]]
        body["prevent_self_review"] = rule.get("prevent_self_review", False)
    elif rule["type"] == "wait_timer":
        body["wait_timer"] = rule["wait_timer"]
print(json.dumps(body))
')
write PUT "$api/environments/release" "$environment"

policies=$(read_or_empty "$api/environments/release/deployment-branch-policies")
have_tag_policy=false
while IFS=$'\t' read -r id name type; do
  [[ -n "$id" ]] || continue
  if [[ "$name" == 'v*' && "$type" == tag ]]; then
    have_tag_policy=true
  else
    write DELETE "$api/environments/release/deployment-branch-policies/$id"
  fi
done < <(printf '%s' "$policies" | python3 -I -c '
import json, sys
for p in json.load(sys.stdin).get("branch_policies", []):
    print(p["id"], p["name"], p.get("type", "branch"), sep="\t")
')
$have_tag_policy || write POST "$api/environments/release/deployment-branch-policies" '{"name": "v*", "type": "tag"}'

echo "== Rulesets"
rulesets=$(gh api --paginate "$api/rulesets?includes_parents=false" --jq '.[] | [.id, .name] | @tsv')

ruleset() {
  local name=$1 body=$2 id
  id=$(printf '%s\n' "$rulesets" | awk -F '\t' -v name="$name" '$2 == name { print $1; exit }')
  if [[ -n "$id" ]]; then
    write PUT "$api/rulesets/$id" "$body"
  else
    write POST "$api/rulesets" "$body"
  fi
}

ruleset 'Protect gen-4-progressive-blur' "$(cat <<JSON
{
  "name": "Protect gen-4-progressive-blur",
  "target": "branch",
  "enforcement": "active",
  "bypass_actors": [],
  "conditions": {"ref_name": {"include": ["refs/heads/gen-4-progressive-blur"], "exclude": []}},
  "rules": [
    {"type": "pull_request", "parameters": {
      "required_approving_review_count": 0, "dismiss_stale_reviews_on_push": false,
      "require_code_owner_review": false, "require_last_push_approval": false,
      "required_review_thread_resolution": false}},
    {"type": "required_status_checks", "parameters": {
      "strict_required_status_checks_policy": false, "do_not_enforce_on_create": false,
      "required_status_checks": [
        {"context": "Build, test and sign", "integration_id": $actions_app},
        {"context": "Branch direction", "integration_id": $actions_app}]}},
    {"type": "non_fast_forward"},
    {"type": "deletion"}
  ]
}
JSON
)"

ruleset 'Protect Stable v* tags' '{
  "name": "Protect Stable v* tags",
  "target": "tag",
  "enforcement": "active",
  "bypass_actors": [],
  "conditions": {"ref_name": {"include": ["refs/tags/v*"], "exclude": []}},
  "rules": [{"type": "deletion"}, {"type": "update"}, {"type": "non_fast_forward"}]
}'

echo "== main branch protection"
write PUT "$api/branches/main/protection" "$(cat <<JSON
{
  "required_status_checks": {"strict": true, "checks": [
    {"context": "Build, test and sign", "app_id": $actions_app},
    {"context": "Branch direction", "app_id": $actions_app}]},
  "enforce_admins": false,
  "required_pull_request_reviews": {
    "dismiss_stale_reviews": false, "require_code_owner_reviews": false,
    "require_last_push_approval": false, "required_approving_review_count": 0},
  "restrictions": null,
  "required_linear_history": false,
  "allow_force_pushes": false,
  "allow_deletions": false,
  "block_creations": false,
  "required_conversation_resolution": false,
  "lock_branch": false,
  "allow_fork_syncing": false
}
JSON
)"

$dry_run && echo "Dry run: nothing was changed." || echo "Settings applied to $repo."
