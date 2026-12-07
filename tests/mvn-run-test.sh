#!/usr/bin/env bash
# Testy mvn-run.sh: składanie komendy i obsługa wyniku, z atrapą mvn.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN="$HERE/../scripts/mvn-run.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

expect() { # $1 = opis, $2 = oczekiwany kod, $3 = oczekiwany fragment, reszta = argumenty mvn-run.sh
  local name="$1" want="$2" text="$3" out code
  shift 3
  out="$(PATH="$tmp/fake:$PATH" "$RUN" -C "$tmp/p" "$@" 2>&1)"; code=$?
  if [[ $code -eq $want && "$out" == *"$text"* ]]; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name: kod=$code (oczekiwano $want)"; echo "$out"; fi
}

mkdir -p "$tmp/fake" "$tmp/p"
echo '<project/>' >"$tmp/p/pom.xml"
cat >"$tmp/fake/mvn" <<'MVN'
#!/usr/bin/env bash
mkdir -p target/surefire-reports
echo '<testsuite name="a.T"><testcase classname="a.T" name="no"><failure type="E" message="boom">boom</failure></testcase></testsuite>' >target/surefire-reports/TEST-a.xml
echo '[ERROR] Failed to execute goal x on project p: There are test failures.'
echo '[INFO] BUILD FAILURE'
exit 1
MVN
chmod +x "$tmp/fake/mvn"

expect "domyślnie test" 0 "mvn -B -ntp test)" -n
expect "clean, profile, moduł z -am" 0 "mvn -B -ntp clean test -P a,b -pl api -am)" -n -c -P a -P b -m api
expect "--no-am" 0 "-pl api)" -n -m api --no-am
expect "kilka testów" 0 "-Dtest=A,B -Dsurefire.failIfNoSpecifiedTests=false" -n -t A -t B
expect "--it wymusza verify i pomija jednostkowe" 0 "mvn -B -ntp verify -Dtest=NONE" -n -i FooIT
expect "-D w obu formach i argumenty po --" 0 "-Da=1 -Db=2 -o)" -n -D a=1 -Db=2 -- -o
expect "nieznany cel" 64 "nieobsługiwany cel" -g deploy
expect "--skip-tests z --test" 64 "nie łączy się" --skip-tests -t A
expect "kod mvn jest przekazywany" 1 "EXIT=1" -l "$tmp/run.log"
expect "streszczenie błędów buildu" 1 "There are test failures" -l "$tmp/run.log"
expect "raport testów po buildzie" 1 "failed=1" -l "$tmp/run.log"

echo "pass=$pass fail=$fail"
(( fail == 0 ))
