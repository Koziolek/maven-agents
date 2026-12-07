#!/usr/bin/env bash
# spec-map.sh: dla klas produkcyjnych (zmienionych w git albo podanych) pokazuje istniejące testy
# (Spec, Test, Tests, IT) i rodzaj typu (class, interface, record, enum...), żeby było wiadomo, co trzeba przetestować.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=/dev/null
source "$SCRIPT_DIR/../lib/modules.sh"

usage() {
  cat <<'EOF'
Użycie: spec-map.sh [opcje] [PLIK...]
  PLIK...              pliki produkcyjne (src/main/...) do sprawdzenia; bez nich: pliki zmienione w git
  -C, --dir KATALOG    katalog główny projektu (domyślnie: bieżący)
      --since REF      oprócz niezacommitowanych zmian weź pliki zmienione od REF (np. origin/main)
  -m, --module MODUŁ   wszystkie klasy modułu (katalog albo artifactId) do przeglądu pokrycia; można powtarzać
      --missing        pokaż tylko klasy bez żadnego testu
  -h, --help

Kolumny: typ, plik produkcyjny, testy (ścieżki względne) albo BRAK.
Kody wyjścia: 0 = każda klasa ma test, 1 = są klasy bez testów, 2 = brak plików do sprawdzenia, 64 = błędne opcje.
EOF
}
die() { echo "Błąd: $*" >&2; exit 64; }

dir="."; since=""; missing_only=false; modules=(); files=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    -C|--dir)    [[ $# -ge 2 ]] || die "$1 wymaga wartości"; dir="$2"; shift 2 ;;
    --since)     [[ $# -ge 2 ]] || die "$1 wymaga wartości"; since="$2"; shift 2 ;;
    -m|--module) [[ $# -ge 2 ]] || die "$1 wymaga wartości"; modules+=("$2"); shift 2 ;;
    --missing)   missing_only=true; shift ;;
    -h|--help)   usage; exit 0 ;;
    -*)          die "nieznana opcja: $1" ;;
    *)           files+=("$1"); shift ;;
  esac
done
[[ -d "$dir" ]] || die "katalog nie istnieje: $dir"
cd "$dir" || exit 64

# --- lista plików produkcyjnych ---
list_files() {
  if (( ${#files[@]} )); then
    printf '%s\n' "${files[@]}"
  elif (( ${#modules[@]} )); then
    for m in "${modules[@]}"; do
      m="$(module_dir . "$m")"
      local root="$m/src/main"; [[ "$m" == "." ]] && root="src/main"
      find "$root" -type f \( -name '*.java' -o -name '*.groovy' -o -name '*.kt' \) 2>/dev/null
    done
  else
    git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { echo "Błąd: brak repozytorium git; podaj pliki albo -m" >&2; exit 64; }
    local prefix
    prefix="$(git rev-parse --show-prefix)"
    { git status --porcelain -uall | grep -v '^ *D' | cut -c4- | sed 's/.* -> //'
      [[ -n "$since" ]] && git diff --name-only --diff-filter=d "$since...HEAD"
    } | sed "s|^$prefix||"
  fi
}

mapfile_compat() { # wczytuje stdin do tablicy "prod" (bash 3.2 nie ma mapfile)
  prod=()
  while IFS= read -r line; do [[ -n "$line" ]] && prod+=("$line"); done
}
mapfile_compat < <(list_files | grep -E '(^|/)src/main/.*\.(java|groovy|kt)$' | grep -vE '/package-info\.java$|/module-info\.java$' | sort -u)

if (( ${#prod[@]} == 0 )); then
  echo "Brak plików produkcyjnych (src/main/**/*.java|groovy|kt) do sprawdzenia."
  exit 2
fi

kind_of() { # rodzaj pierwszej deklaracji typu w pliku
  local k
  k="$(grep -m1 -oE '^[[:space:]]*(public[[:space:]]+|protected[[:space:]]+|private[[:space:]]+)?((abstract|final|sealed|non-sealed|static|strictfp)[[:space:]]+)*(class|interface|record|enum|@interface|trait)[[:space:]]' "$1" 2>/dev/null \
      | grep -oE '(abstract|sealed)?[[:space:]]*(class|interface|record|enum|@interface|trait)' | tr -s ' ' | sed 's/^ //')"
  [[ "$k" == "@interface" ]] && k="annotation"
  echo "${k:-?}"
}

missing=0; shown=0
printf '%-16s %s\n' "TYP" "PLIK → TESTY"
for f in "${prod[@]}"; do
  [[ -f "$f" ]] || continue
  module="${f%%/src/main/*}"; [[ "$module" == "$f" ]] && module="."
  name="$(basename "$f")"; name="${name%.*}"
  test_root="$module/src/test"; [[ "$module" == "." ]] && test_root="src/test"
  tests="$(find "$test_root" -type f \( -name "${name}Spec.groovy" -o -name "${name}Test.groovy" -o -name "${name}Test.java" \
            -o -name "${name}Tests.java" -o -name "${name}IT.java" -o -name "${name}IT.groovy" -o -name "${name}IntegrationSpec.groovy" \) 2>/dev/null | sort | tr '\n' ' ')"
  kind="$(kind_of "$f")"
  if [[ -z "$tests" ]]; then
    missing=$((missing + 1))
    printf '%-16s %s → BRAK\n' "$kind" "$f"; shown=$((shown + 1))
  elif ! $missing_only; then
    printf '%-16s %s → %s\n' "$kind" "$f" "${tests% }"; shown=$((shown + 1))
  fi
done
echo "Klas: ${#prod[@]}, bez testów: $missing"
(( missing > 0 )) && exit 1
exit 0
