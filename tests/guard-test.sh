#!/usr/bin/env bash
# Testy hooka guard.sh: każdy przypadek z guard-cases.txt podawany jako wejście hooka PreToolUse.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
G="${1:-$HERE/../hooks/guard.sh}"; CASES="${2:-$HERE/guard-cases.txt}"; PLUGIN_ROOT="${3:-$HERE/..}"
export CLAUDE_PLUGIN_ROOT="$PLUGIN_ROOT"
pass=0; fail=0
printf -v ok_arg '%*s' 3900 ''; ok_arg="${ok_arg// /a}"
long_arg="$ok_arg$ok_arg"
while IFS='|' read -r exp ag tool key val; do
  [[ -z "$exp" || "$exp" == \#* ]] && continue
  case "$ag" in
    P) ag="maven-agents:spock-tester" ;;
    R) ag="maven-agents:maven-test-runner" ;;
    Q) ag="maven-agents:maven-code-quality" ;;
  esac
  val="${val//PLUGIN_SCRIPTS/$PLUGIN_ROOT/scripts}"
  val="${val//OK_ARG/$ok_arg}"; val="${val//LONG_ARG/$long_arg}"
  js=$(jq -nc --arg a "$ag" --arg t "$tool" --arg k "$key" --arg v "$val" \
    '{session_id:"s",cwd:"/work/proj",hook_event_name:"PreToolUse",tool_name:$t,tool_input:{($k):$v}}
     + (if $a == "" then {} else {agent_type:$a, agent_id:"x"} end)')
  out=$(printf '%s' "$js" | bash "$G" 2>&1); code=$?
  got=allow; [[ $code == 2 ]] && got=deny
  if [[ "$got" == "$exp" ]]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL oczekiwano=$exp jest=$got [$ag] $tool: $val :: $out"; fi
done < "$CASES"
echo "pass=$pass fail=$fail"
