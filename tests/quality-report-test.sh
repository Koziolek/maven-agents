#!/usr/bin/env bash
# Testy quality-report.sh na przygotowanym raporcie XML i logu Mavena.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPORT="$HERE/../scripts/quality-report.sh"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0

check() { # $1 = opis, reszta = warunek
  local name="$1"; shift
  if "$@"; then pass=$((pass + 1)); else fail=$((fail + 1)); echo "FAIL $name"; fi
}
has() { grep -qF -- "$1" <<<"$out"; }
has_not() { ! has "$1"; }

# Checkstyle wypisuje uwagi na konsolę w formacie podobnym do javac; liczyć je wolno tylko raz (z XML)
mkdir -p "$tmp/target" "$tmp/src/main/java/demo"
cat >"$tmp/target/checkstyle-result.xml" <<XML
<?xml version="1.0" encoding="UTF-8"?>
<checkstyle version="10">
  <file name="$tmp/src/main/java/demo/A.java">
    <error line="2" column="22" severity="error" message="Missing a Javadoc comment." source="com.puppycrawl.tools.checkstyle.checks.javadoc.JavadocVariableCheck"/>
  </file>
</checkstyle>
XML
cat >"$tmp/mvn.log" <<LOG
[ERROR] src/main/java/demo/A.java:[2,22] (javadoc) JavadocVariable: Missing a Javadoc comment.
[WARNING] src/main/java/demo/A.java:[3,5] (design) VisibilityModifier: Variable 'x' must be private.
[WARN] src/main/java/demo/A.java:[4,1] (sizes) LineLength: Line is longer than 80 characters.
[ERROR] $tmp/src/main/java/demo/B.java:[7,9] cannot find symbol
[WARNING] $tmp/src/main/java/demo/B.java:[8,1] (a, b) is deprecated
LOG
out="$("$REPORT" --dir "$tmp" --log "$tmp/mvn.log")"; code=$?

check "kod wyjścia 1" test "$code" -eq 1
check "checkstyle liczony raz" has "| checkstyle | 1 | 0 | 0 |"
check "javac tylko z prawdziwych linii kompilatora" has "| javac | 1 | 1 | 0 |"
check "brak uwag checkstyle jako javac" has_not "javac/compiler: (javadoc)"
check "błąd kompilacji zostaje" has "cannot find symbol"
check "ostrzeżenie javac z nawiasem zostaje" has "(a, b) is deprecated"

# pozostałe formaty raportów XML
x="$tmp/xml"; mkdir -p "$x/target" "$x/src/main/java/demo" "$x/src/main/groovy/demo"
touch "$x/src/main/java/demo/A.java" "$x/src/main/groovy/demo/G.groovy"
echo "<pmd><file name=\"$x/src/main/java/demo/A.java\"><violation beginline=\"1\" priority=\"3\" rule=\"UnusedLocal\">x</violation></file></pmd>" >"$x/target/pmd.xml"
echo "<pmd-cpd><duplication lines=\"9\" tokens=\"80\"><file line=\"1\" path=\"$x/src/main/java/demo/A.java\"/></duplication></pmd-cpd>" >"$x/target/cpd.xml"
echo '<BugCollection><BugInstance type="NP_NULL" priority="1"><SourceLine sourcepath="demo/A.java" start="3"/></BugInstance></BugCollection>' >"$x/target/spotbugsXml.xml"
echo '<CodeNarc><Package path="demo"><File name="G.groovy"><Violation ruleName="UnusedImport" priority="3" lineNumber="2"/></File></Package></CodeNarc>' >"$x/target/CodeNarc.xml"
out="$("$REPORT" --dir "$x")"
check "pmd" has "| pmd | 0 | 1 | 0 |"
check "cpd" has "| cpd | 0 | 1 | 0 |"
check "spotbugs" has "| spotbugs | 1 | 0 | 0 |"
check "codenarc" has "| codenarc | 0 | 0 | 1 |"
check "ścieżka źródłowa odtworzona" has "src/main/groovy/demo/G.groovy"

echo "pass=$pass fail=$fail"
(( fail == 0 ))
