#!/usr/bin/env bash
# mvn-run.sh: składa i uruchamia komendę Maven do testów, zapisuje pełny log do pliku,
# wypisuje krótkie streszczenie buildu, a potem streszcza raporty Surefire/Failsafe
# (test-report.sh). Zawsze używa `mvn`, nigdy Maven Wrappera.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=/dev/null
source "$SCRIPT_DIR/../lib/modules.sh"

usage() {
  cat <<'EOF'
Użycie: mvn-run.sh [opcje] [-- dodatkowe argumenty mvn]

  -g, --goal CEL          test | verify | package | integration-test | install (domyślnie: test)
  -c, --clean             dodaj clean przed celem
  -t, --test WZORZEC      test Surefire (-Dtest), np. OrderServiceTest, 'OrderSpec#*empty*';
                          można powtarzać, wzorce zostaną połączone przecinkiem
  -i, --it WZORZEC        test Failsafe (-Dit.test); można powtarzać; wymusza cel verify
                          i pomija testy jednostkowe, jeśli nie podano --test
  -P, --profile NAZWA     profil Mavena; można powtarzać albo podać listę a,b
  -m, --module MODUŁ      moduł (-pl): katalog albo artifactId; można powtarzać; domyślnie dodaje -am
      --no-am             nie dodawaj -am przy --module
  -D KLUCZ=WARTOŚĆ        właściwość systemowa (także w formie -DKLUCZ=WARTOŚĆ); można powtarzać
      --skip-tests        -DskipTests (np. do zbudowania benchmarks.jar)
  -C, --dir KATALOG       katalog główny projektu (domyślnie: bieżący)
  -l, --log PLIK          plik logu (domyślnie: /tmp/mvn-run-<data>-<czas>.log)
  -n, --dry-run           tylko wypisz komendę, nic nie uruchamiaj
      --no-report         nie streszczaj raportów testów po buildzie (np. przy JMH)
  -h, --help              ta pomoc

Kody wyjścia: kod wyjścia mvn; 64 = błędne opcje.
EOF
}

die() { echo "Błąd: $*" >&2; echo "Pomoc: mvn-run.sh --help" >&2; exit 64; }
need_value() { [[ $# -ge 2 && -n "$2" ]] || die "opcja $1 wymaga wartości"; }
join_by_comma() { local IFS=,; echo "$*"; }
# czytelne cytowanie do wypisania komendy: proste argumenty bez zmian, reszta w '...'
shell_quote() {
  local out=() a
  for a in "$@"; do
    if [[ "$a" =~ ^[A-Za-z0-9_./=:,@+%#-]+$ ]]; then out+=("$a"); else out+=("'${a//\'/\'\\\'\'}'"); fi
  done
  echo "${out[*]}"
}

goal="test"; clean=false; no_am=false; skip_tests=false; dry_run=false; report=true
dir="."; log=""
tests=(); its=(); profiles=(); modules=(); props=(); extra=(); notes=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    -g|--goal)    need_value "$@"; goal="$2"; shift 2 ;;
    -c|--clean)   clean=true; shift ;;
    -t|--test)    need_value "$@"; tests+=("$2"); shift 2 ;;
    -i|--it)      need_value "$@"; its+=("$2"); shift 2 ;;
    -P|--profile) need_value "$@"; profiles+=("$2"); shift 2 ;;
    -m|--module)  need_value "$@"; modules+=("$2"); shift 2 ;;
    --no-am)      no_am=true; shift ;;
    -D)           need_value "$@"; props+=("-D$2"); shift 2 ;;
    -D?*)         props+=("$1"); shift ;;
    --skip-tests) skip_tests=true; shift ;;
    -C|--dir)     need_value "$@"; dir="$2"; shift 2 ;;
    -l|--log)     need_value "$@"; log="$2"; shift 2 ;;
    -n|--dry-run) dry_run=true; shift ;;
    --no-report)  report=false; shift ;;
    -h|--help)    usage; exit 0 ;;
    --)           shift; extra=("$@"); break ;;
    *)            die "nieznana opcja: $1" ;;
  esac
done

case "$goal" in
  test|verify|package|integration-test|install) ;;
  *) die "nieobsługiwany cel: $goal" ;;
esac
[[ -d "$dir" ]] || die "katalog nie istnieje: $dir"
[[ -f "$dir/pom.xml" ]] || die "brak pom.xml w katalogu: $dir"
if (( ${#modules[@]} )); then
  for i in "${!modules[@]}"; do modules[i]="$(module_dir "$dir" "${modules[i]}")"; done
fi
if $skip_tests && (( ${#tests[@]} + ${#its[@]} > 0 )); then
  die "--skip-tests nie łączy się z --test ani --it"
fi
if (( ${#its[@]} > 0 )) && [[ "$goal" == "test" || "$goal" == "package" ]]; then
  notes+=("cel zmieniony z '$goal' na 'verify', bo testy integracyjne (Failsafe) wymagają verify")
  goal="verify"
fi

# --- składanie komendy ---
cmd=(mvn -B -ntp)
$clean && cmd+=(clean)
cmd+=("$goal")
(( ${#profiles[@]} )) && cmd+=(-P "$(join_by_comma "${profiles[@]}")")
if (( ${#modules[@]} )); then
  cmd+=(-pl "$(join_by_comma "${modules[@]}")")
  $no_am || cmd+=(-am)
fi
if (( ${#tests[@]} )); then
  # failIfNoSpecifiedTests=false: moduły bez pasującego testu nie przerywają buildu
  cmd+=("-Dtest=$(join_by_comma "${tests[@]}")" -Dsurefire.failIfNoSpecifiedTests=false)
elif (( ${#its[@]} )); then
  cmd+=(-Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false)
fi
if (( ${#its[@]} )); then
  cmd+=("-Dit.test=$(join_by_comma "${its[@]}")" -Dfailsafe.failIfNoSpecifiedTests=false)
fi
$skip_tests && cmd+=(-DskipTests)
(( ${#props[@]} )) && cmd+=("${props[@]}")
(( ${#extra[@]} )) && cmd+=("${extra[@]}")

echo "KOMENDA: (cd $(shell_quote "$dir") && $(shell_quote "${cmd[@]}"))"
for n in ${notes[@]+"${notes[@]}"}; do echo "UWAGA: $n"; done
$dry_run && exit 0

command -v mvn >/dev/null 2>&1 || die "brak polecenia mvn w PATH"

# --- uruchomienie ---
[[ -n "$log" ]] || log="/tmp/mvn-run-$(date +%Y%m%d-%H%M%S).log"
marker="$(mktemp /tmp/mvn-run-marker.XXXXXX)"   # raporty nowsze niż ten plik pochodzą z tego uruchomienia
trap 'rm -f "$marker"' EXIT
echo "LOG: $log"

start=$(date +%s)
(cd "$dir" && "${cmd[@]}") >"$log" 2>&1
code=$?
elapsed=$(( $(date +%s) - start ))

echo "EXIT=$code  (czas: ${elapsed}s)"
grep -E 'BUILD (SUCCESS|FAILURE)' "$log" | tail -n 1 | sed -E 's/^\[[A-Z]+\] *//'

# podsumowanie reaktora (projekty wielomodułowe)
reactor="$(sed -n '/Reactor Summary/,/BUILD /p' "$log" | grep -E 'SUCCESS|FAILURE|SKIPPED' \
  | grep -v 'BUILD ' | sed -E 's/^\[[A-Z]+\] *//' | head -n 40)"
if [[ -n "$reactor" ]]; then
  echo "--- Reaktor ---"
  echo "$reactor"
fi

# błędy buildu (kompilacja, zależności, pluginy) bez szablonowych linii i bez listy testów,
# którą lepiej streszcza test-report.sh
if (( code != 0 )); then
  errors="$(grep -E '^\[ERROR\]' "$log" \
    | grep -vE '^\[ERROR\] *$|\[Help [0-9]+\]|Re-run Maven|For more information|To see the full stack trace|full debug logging|^\[ERROR\] *(Failures|Errors|Tests run):|^\[ERROR\]   [^ ]' \
    | sed -E 's/^\[ERROR\] ?//' | awk '!seen[$0]++' | head -n 25)"
  if [[ -n "$errors" ]]; then
    echo "--- Błędy buildu (max 25 linii) ---"
    echo "$errors"
  fi
fi

# wyniki JMH zapisane podczas tego uruchomienia
jmh_files="$(find "$dir" -type f -name 'jmh-result*.json' -newer "$marker" -not -path '*/node_modules/*' 2>/dev/null)"
if [[ -n "$jmh_files" ]]; then
  echo "--- Wyniki JMH (streszczenie: jmh-report.sh <plik>) ---"
  echo "$jmh_files"
fi

if $report && ! $skip_tests; then
  echo "--- Raporty testów ---"
  "$SCRIPT_DIR/test-report.sh" --dir "$dir" --newer-than "$marker"
fi

exit "$code"
