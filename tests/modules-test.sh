#!/usr/bin/env bash
# Testy opcji -m / --module: każdy skrypt przyjmuje katalog modułu albo artifactId.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN="$HERE/../scripts"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
pass=0; fail=0
p="$tmp/p"

expect() { # $1 = opis, $2 = oczekiwany fragment, reszta = skrypt i argumenty (uruchamiane w katalogu projektu)
  local name="$1" text="$2" out
  shift 2
  out="$(cd "$p" && PATH="$tmp/fake:$PATH" "$BIN/$1" "${@:2}" 2>&1)"
  if [[ "$out" == *"$text"* ]]; then pass=$((pass + 1))
  else fail=$((fail + 1)); echo "FAIL $name"; echo "$out"; fi
}

put() { mkdir -p "$p/$(dirname "$1")"; echo "$2" >"$p/$1"; }
# katalog svc/orders ma artifactId order-service; w pom.xml są też mylące artifactId (parent, komentarz, zależność)
put pom.xml '<project><artifactId>root-app</artifactId></project>'
put svc/orders/pom.xml '<?xml version="1.0"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <!-- <artifactId>from-comment</artifactId> -->
  <parent><groupId>g</groupId><artifactId>root-app</artifactId></parent>
  <dependencies><dependency><artifactId>from-dependency</artifactId></dependency></dependencies>
  <artifactId>
    order-service
  </artifactId>
</project>'
put api/pom.xml '<project><parent><artifactId>root-app</artifactId></parent><artifactId>demo-api</artifactId></project>'
put svc/orders/src/main/java/a/Order.java 'class Order {}'
put src/main/java/a/Root.java 'class Root {}'
put svc/orders/target/checkstyle-result.xml '<checkstyle><file name="svc/orders/src/main/java/a/Order.java"><error line="1" severity="error" message="m" source="X"/></file></checkstyle>'

mkdir -p "$tmp/fake"
cat >"$tmp/fake/mvn" <<'MVN'
#!/usr/bin/env bash
plugin='<build><plugins><plugin><artifactId>maven-checkstyle-plugin</artifactId></plugin></plugins></build>'
for a in "$@"; do
  [[ "$a" == -Doutput=* ]] && echo "<projects><project><artifactId>root-app</artifactId></project><project><artifactId>order-service</artifactId>$plugin</project></projects>" >"${a#*=}"
done
MVN
chmod +x "$tmp/fake/mvn"

expect "mvn-run: artifactId" "-pl svc/orders -am" mvn-run.sh -n -m order-service
expect "mvn-run: :artifactId" "-pl svc/orders -am" mvn-run.sh -n -m :order-service
expect "mvn-run: katalog" "-pl api -am" mvn-run.sh -n -m api
expect "mvn-run: artifactId projektu głównego" "-pl . -am" mvn-run.sh -n -m root-app
expect "mvn-run: lista po przecinku" "-pl svc/orders,api -am" mvn-run.sh -n -m order-service,demo-api
expect "mvn-run: nieznana nazwa bez zmian" "-pl nope -am" mvn-run.sh -n -m nope
expect "quality-run: artifactId" "-pl svc/orders -am" quality-run.sh -n -m order-service
expect "quality-report: artifactId" "| checkstyle | 1 |" quality-report.sh --module order-service
expect "quality-report: katalog" "| checkstyle | 1 |" quality-report.sh --module svc/orders
expect "spec-map: artifactId" "svc/orders/src/main/java/a/Order.java" spec-map.sh -m order-service
expect "spec-map: artifactId projektu głównego" " src/main/java/a/Root.java" spec-map.sh -m root-app
expect "pom-info: katalog" "Moduły (1): order-service" pom-info.sh -m svc/orders
expect "pom-info: artifactId" "Moduły (1): order-service" pom-info.sh -m order-service

echo "pass=$pass fail=$fail"
(( fail == 0 ))
