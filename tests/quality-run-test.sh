#!/usr/bin/env bash
# Testy quality-run.sh z atrapą mvn (bez sieci i bez prawdziwego Mavena).
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN="$HERE/../scripts/quality-run.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

check() { # $1 = opis, reszta = warunek
  local name="$1"; shift
  if "$@"; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL $name"; fi
}
has() { grep -qF -- "$1" "$tmp/mvn.log"; }
has_not() { ! has "$1"; }

# atrapa: efektywny POM z formatterem; "formatowanie" dopisuje linię do każdego pliku .java
mkdir -p "$tmp/fake"
cat >"$tmp/fake/mvn" <<'MVN'
#!/usr/bin/env bash
for a in "$@"; do
  case "$a" in
    -Doutput=*)
      echo '<project><artifactId>demo</artifactId><build><plugins><plugin><artifactId>formatter-maven-plugin</artifactId></plugin></plugins></build></project>' >"${a#*=}" ;;
    formatter:format) find . -name '*.java' -exec sh -c 'echo "// sformatowane" >>"$1"' _ {} \; ;;
  esac
done
MVN
chmod +x "$tmp/fake/mvn"

# pakiet "target" w źródłach kontra katalogi wynikowe "target" obok pom.xml
p="$tmp/project"
files=(src/main/java/demo/target/Aim.java "api/src/main/java/demo/target/with space/B.java" target/gen/Gen.java api/target/gen/Gen.java)
for f in "${files[@]}"; do mkdir -p "$p/$(dirname "$f")"; echo 'class X {}' >"$p/$f"; done
echo '<project/>' >"$p/pom.xml"; echo '<project/>' >"$p/api/pom.xml"

PATH="$tmp/fake:$PATH" "$RUN" -C "$p" -l "$tmp/mvn.log" >/dev/null

check "pakiet target jest sprawdzany" has "UNFORMATTED formatter src/main/java/demo/target/Aim.java"
check "pakiet target w module (ścieżka ze spacją)" has "UNFORMATTED formatter api/src/main/java/demo/target/with space/B.java"
check "target/ projektu pominięty" has_not "UNFORMATTED formatter target/"
check "target/ modułu pominięty" has_not "UNFORMATTED formatter api/target/"
check "oryginał bez zmian" test "$(cat "$p/src/main/java/demo/target/Aim.java")" = "class X {}"

echo "pass=$pass fail=$fail"
(( fail == 0 ))
