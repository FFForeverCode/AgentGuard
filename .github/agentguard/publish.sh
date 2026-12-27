#!/usr/bin/env bash
set -euo pipefail
[[ "$DAY" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]
[[ "$RUN_KEY" =~ ^[0-9]+-[0-9]+$ ]]
[[ "$BRANCH" =~ ^codex/agentguard-[0-9]{8}-[0-9]{6}-$RUN_KEY-runtime$ ]]
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
review="$RUNNER_TEMP/review"
test -s "$review/report.md"
git switch -c "$BRANCH" "$GITHUB_SHA"
git config user.name 'github-actions[bot]'
git config user.email '41898282+github-actions[bot]@users.noreply.github.com'
dev=none
if test -s "$review/dev.patch"; then
  git apply --index --whitespace=error "$review/dev.patch"
  git diff --cached --check
  git diff --cached --no-renames --name-only -z > "$RUNNER_TEMP/paths"
  while IFS= read -r -d '' file; do
    case "/$file" in
      */.*|*/daily-logs/*|*/AGENTS.md|*/正式论文/*|*/验证指标.md|*/申报申明.md|*/论文选题-*|*/附件*|*/2027届*|*.pdf|*.doc*|*.pem|*.key|*.csv|*.sqlite*) exit 1 ;;
    esac
    [[ "$(git ls-files -s -- "$file" | cut -c1-6)" =~ ^100(644|755)$ ]]
  done < "$RUNNER_TEMP/paths"
  git status --short
  git diff --cached --stat
  git commit -m "AgentGuard development $RUN_KEY"
  dev=$(git rev-parse HEAD)
fi
log="daily-logs/codex/${DAY:0:4}/${DAY:5:2}/$DAY.md"
mkdir -p "$(dirname "$log")"
{
  printf '\n## %s · %s\n\nBase %s · Dev %s · Branch %s · 待审核\n\n' "$(date -Iseconds)" "$RUN_KEY" "$GITHUB_SHA" "$dev" "$BRANCH"
  cat "$review/report.md"
  printf '\n'
} >> "$log"
git add -- "$log"
git diff --cached --stat
git commit -m "AgentGuard daily report $RUN_KEY" -- "$log"
git status --short
git log -1 --format=%H
