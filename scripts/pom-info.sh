#!/usr/bin/env bash
# pom-info.sh: streszcza efektywny POM projektu (pluginy jakości i testów, wykonania, kluczowe zależności,
# profile, ostrzeżenia o konfiguracji). Wynik mvn help:effective-pom jest cache'owany w /tmp do czasu
# zmiany któregokolwiek pom.xml.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=/dev/null
source "$SCRIPT_DIR/../lib/modules.sh"

usage() {
  cat <<'EOF'
Użycie: pom-info.sh [opcje]
  -C, --dir KATALOG        katalog główny projektu (domyślnie: bieżący)
  -P, --profile NAZWA      aktywuj profil przy liczeniu efektywnego POM; można powtarzać
  -m, --module MODUŁ       pokaż tylko ten moduł (artifactId albo katalog); można powtarzać
      --refresh            policz efektywny POM od nowa (pomiń cache)
      --quality-goals      zamiast streszczenia wypisz cele pluginów jakości (używa quality-run.sh)
  -h, --help
EOF
}
die() { echo "Błąd: $*" >&2; exit 64; }

dir="."; refresh=false; profiles=(); modules=(); extra=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    -C|--dir)     [[ $# -ge 2 ]] || die "$1 wymaga wartości"; dir="$2"; shift 2 ;;
    -P|--profile) [[ $# -ge 2 ]] || die "$1 wymaga wartości"; profiles+=("$2"); shift 2 ;;
    -m|--module)  [[ $# -ge 2 ]] || die "$1 wymaga wartości"; modules+=("$2"); shift 2 ;;
    --refresh)    refresh=true; shift ;;
    --quality-goals) extra+=(--quality-goals); shift ;;
    -h|--help)    usage; exit 0 ;;
    *)            die "nieznana opcja: $1" ;;
  esac
done
[[ -f "$dir/pom.xml" ]] || die "brak pom.xml w katalogu: $dir"
command -v java >/dev/null 2>&1 || { echo "Błąd: brak polecenia java w PATH" >&2; exit 69; }

profile_arg=()
if (( ${#profiles[@]} )); then
  joined="$(IFS=,; echo "${profiles[*]}")"
  profile_arg=(-P "$joined")
fi

abs_dir="$(cd "$dir" && pwd)"
module_args=()
for m in ${modules[@]+"${modules[@]}"}; do module_args+=(--module "$(module_artifact "$abs_dir" "$m")"); done
hash="$( { echo "$abs_dir ${profiles[*]-}"; find "$abs_dir" -name pom.xml -not -path '*/target/*' -not -path '*/node_modules/*' \
  | sort | xargs cat 2>/dev/null; } | cksum | cut -d' ' -f1)"
cache="/tmp/pom-info-$hash.xml"

if $refresh || [[ ! -s "$cache" ]]; then
  command -v mvn >/dev/null 2>&1 || die "brak polecenia mvn w PATH"
  log="$(mktemp /tmp/pom-info-log.XXXXXX)"
  if ! (cd "$abs_dir" && mvn -B -ntp help:effective-pom ${profile_arg[@]+"${profile_arg[@]}"} -Doutput="$cache.tmp") >"$log" 2>&1; then
    echo "Błąd: mvn help:effective-pom się nie powiódł (log: $log):" >&2
    grep -E '^\[ERROR\]' "$log" | head -n 15 >&2
    rm -f "$cache.tmp"
    exit 1
  fi
  mv "$cache.tmp" "$cache"
  rm -f "$log"
fi

exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$SCRIPT_DIR/../lib/PomInfo.java" \
  --effective-pom "$cache" --dir "$abs_dir" ${module_args[@]+"${module_args[@]}"} ${extra[@]+"${extra[@]}"}
