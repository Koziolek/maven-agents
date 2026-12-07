#!/usr/bin/env bash
# Testy kodów wyjścia jmh-report.sh dla brakujących i błędnych plików.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPORT="$HERE/../scripts/jmh-report.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

run_case() { # $1 = opis, $2 = oczekiwany kod, reszta = argumenty
  local name="$1" want="$2" out code
  shift 2
  out="$("$REPORT" "$@" 2>&1)"; code=$?
  if [[ $code -eq $want ]]; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name: kod=$code (oczekiwano $want)"; echo "$out"; fi
}

mkdir "$tmp/empty"
echo 'nie json' >"$tmp/broken.json"
echo '["\uZZZZ"]' >"$tmp/escape.json"

run_case "katalog bez wyników" 2 --dir "$tmp/empty"
run_case "nieistniejący katalog" 2 --dir "$tmp/nope"
run_case "nieistniejący plik" 2 "$tmp/nope.json"
run_case "uszkodzony JSON" 2 "$tmp/broken.json"
run_case "błędna sekwencja \\u" 2 "$tmp/escape.json"
run_case "nieznana opcja" 64 --nope
run_case "opcja bez wartości" 64 --dir

result() { # $1 = wynik w ns/op
  echo "[{\"benchmark\":\"a.B.run\",\"mode\":\"avgt\",\"forks\":1,\"threads\":1,\"primaryMetric\":{\"score\":$1,\"scoreError\":1,\"scoreConfidence\":[$(($1 - 1)),$(($1 + 1))],\"scoreUnit\":\"ns/op\"}}]"
}
result 100 >"$tmp/base.json"
result 200 >"$tmp/slow.json"
run_case "poprawny wynik" 0 "$tmp/base.json"
run_case "bez zmian względem bazy" 0 "$tmp/base.json" --baseline "$tmp/base.json"
run_case "regresja względem bazy" 1 "$tmp/slow.json" --baseline "$tmp/base.json"

echo "pass=$pass fail=$fail"
(( fail == 0 ))
