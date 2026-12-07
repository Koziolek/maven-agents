#!/usr/bin/env bash
# Testy pom-info.sh i PomInfo.java z atrapą mvn zwracającą przygotowany efektywny POM.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN="$HERE/../scripts/pom-info.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

expect() { # $1 = opis, $2 = oczekiwany kod, $3 = oczekiwany fragment, reszta = argumenty pom-info.sh
  local name="$1" want="$2" text="$3" out code
  shift 3
  out="$(PATH="$tmp/fake:$PATH" "$RUN" -C "$tmp/p" "$@" 2>&1)"; code=$?
  if [[ $code -eq $want && "$out" == *"$text"* ]]; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name: kod=$code (oczekiwano $want)"; echo "$out"; fi
}

mkdir -p "$tmp/fake" "$tmp/p"
echo "<project><!-- $tmp --><profiles><profile><id>benchmark</id></profile></profiles></project>" >"$tmp/p/pom.xml"
cat >"$tmp/effective.xml" <<'XML'
<project>
  <artifactId>demo</artifactId>
  <dependencies><dependency><groupId>org.spockframework</groupId><artifactId>spock-core</artifactId><version>2.3</version><scope>test</scope></dependency></dependencies>
  <build><plugins>
    <plugin><artifactId>maven-checkstyle-plugin</artifactId><version>3.6.0</version>
      <executions><execution><id>style</id><goals><goal>check</goal></goals></execution></executions></plugin>
    <plugin><artifactId>formatter-maven-plugin</artifactId><version>2.0</version></plugin>
    <plugin><artifactId>spotbugs-maven-plugin</artifactId><version>4.0</version></plugin>
  </plugins></build>
</project>
XML
cat >"$tmp/fake/mvn" <<MVN
#!/usr/bin/env bash
echo run >>"$tmp/calls"
for a in "\$@"; do [[ "\$a" == -Doutput=* ]] && cp "$tmp/effective.xml" "\${a#*=}"; done
MVN
chmod +x "$tmp/fake/mvn"

expect "moduły i profile" 0 "benchmark (.)"
expect "ostrzeżenie o includes dla Spocka" 0 "includes Surefire nie zawiera *Spec"
expect "cel z id wykonania" 0 "SRC checkstyle:check@style" --quality-goals
expect "cel naprawiający" 0 "FIX formatter:format" --quality-goals
expect "cel na bytecode" 0 "BYTECODE spotbugs:check" --quality-goals
expect "nieznany moduł" 64 "brak modułów" -m nope
expect "nieznana opcja" 64 "nieznana opcja" --nope

if [[ "$(wc -l <"$tmp/calls")" -eq 1 ]]; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL cache efektywnego POM"; fi

echo "pass=$pass fail=$fail"
(( fail == 0 ))
