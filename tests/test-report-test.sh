#!/usr/bin/env bash
# Testy kodów wyjścia test-report.sh na przygotowanych raportach Surefire.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPORT="$HERE/../scripts/test-report.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

good='<testsuite name="a.OkTest" tests="1"><testcase classname="a.OkTest" name="ok" time="0.1"/></testsuite>'
bad='<testsuite name="a.BadTest" tests="1"><testcase classname="a.BadTest" name="no" time="0.1"><failure type="AssertionError" message="x">x</failure></testcase></testsuite>'
cut='<testsuite name="a.CutTest" tests="1"'

run_case() { # $1 = opis, $2 = oczekiwany kod, $3 = oczekiwany fragment, reszta = treści raportów
  local name="$1" want="$2" text="$3" dir n=0 xml out code
  shift 3
  dir="$(mktemp -d "$tmp/case.XXXXXX")"
  mkdir -p "$dir/target/surefire-reports"
  for xml in "$@"; do n=$((n + 1)); echo "$xml" >"$dir/target/surefire-reports/TEST-$n.xml"; done
  out="$("$REPORT" --dir "$dir" 2>&1)"; code=$?
  if [[ $code -eq $want && "$out" == *"$text"* ]]; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name: kod=$code (oczekiwano $want)"; echo "$out"; fi
}

run_case "wszystko przeszło" 0 "passed=1" "$good"
run_case "niezaliczony test" 1 "failed=1" "$bad"
run_case "tylko ucięty raport" 2 "nie udało się odczytać" "$cut"
run_case "ucięty obok poprawnego" 2 "nie udało się odczytać" "$good" "$cut"
run_case "ucięty obok niezaliczonego" 1 "nie udało się odczytać" "$bad" "$cut"

# Spock: po iteracjach z where: Surefire dopisuje zbiorczy wpis o nazwie feature'a
tc() { echo "<testcase classname=\"a.S\" name=\"$1\" time=\"0.1\">${2:-}</testcase>"; }
ko='<failure type="E" message="x">x</failure>'
suite() { echo "<testsuite name=\"a.S\">$*</testsuite>"; }
run_case "domyślne nazwy iteracji" 0 "run=3 passed=3" "$(suite "$(tc plain)" "$(tc 'rows [x: 1, #0]')" "$(tc 'rows [x: 2, #1]')" "$(tc rows)")"
run_case "nazwy z #zmienna" 0 "run=2 passed=2" "$(suite "$(tc 'code a ok')" "$(tc 'code b.c ok')" "$(tc 'code #code ok')")"
run_case "niezaliczona iteracja" 1 "run=2 passed=1 failed=1" "$(suite "$(tc 'v 1')" "$(tc 'v 2' "$ko")" "$(tc 'v #v')")"
run_case "niezaliczony wpis zbiorczy zostaje" 1 "run=2 passed=1 failed=1" "$(suite "$(tc 'v 1')" "$(tc 'v #v' "$ko")")"
run_case "zwykłe testy o podobnych nazwach" 0 "run=3 passed=3" "$(suite "$(tc 'rows [x]')" "$(tc rows)" "$(tc 'issue #12')")"

echo "pass=$pass fail=$fail"
(( fail == 0 ))
