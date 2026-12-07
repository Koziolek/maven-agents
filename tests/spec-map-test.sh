#!/usr/bin/env bash
# Testy spec-map.sh na przygotowanym drzewie źródeł.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN="$HERE/../scripts/spec-map.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

expect() { # $1 = opis, $2 = oczekiwany kod, $3 = wzorzec grep -E, reszta = argumenty spec-map.sh
  local name="$1" want="$2" re="$3" out code
  shift 3
  out="$("$RUN" -C "$tmp" "$@" 2>&1)"; code=$?
  if [[ $code -eq $want ]] && grep -qE -- "$re" <<<"$out"; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name: kod=$code (oczekiwano $want)"; echo "$out"; fi
}

put() { mkdir -p "$tmp/$(dirname "$1")"; echo "$2" >"$tmp/$1"; }

git init -q "$tmp"
put src/main/java/a/Covered.java 'public class Covered {}'
put src/test/groovy/a/CoveredSpec.groovy 'class CoveredSpec {}'
put api/src/main/java/a/Port.java 'public interface Port {}'
put src-gen/src/main/java/a/Gen.java 'public record Gen() {}'
put src-gen/src/test/java/a/GenTest.java 'class GenTest {}'

expect "klasa ze specyfikacją" 0 '^class +src/main/java/a/Covered.java → src/test/groovy/a/CoveredSpec.groovy' src/main/java/a/Covered.java
expect "brak testu" 1 '^interface +api/src/main/java/a/Port.java → BRAK' -m api
expect "moduł o nazwie zaczynającej się od src" 0 'Gen.java → src-gen/src/test/java/a/GenTest.java' -m src-gen
expect "pliki zmienione w git" 1 'Klas: 3, bez testów: 1'
expect "brak plików" 2 'Brak plików' -m nope
expect "nieznana opcja" 64 'nieznana opcja' --nope

echo "pass=$pass fail=$fail"
(( fail == 0 ))
