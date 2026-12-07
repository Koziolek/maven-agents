#!/usr/bin/env bash
# quality-report.sh: streszcza raporty checkstyle, PMD/CPD, SpotBugs, CodeNarc i log Mavena.
# Opcje: quality-report.sh --help
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v java >/dev/null 2>&1 || { echo "Błąd: brak polecenia java w PATH" >&2; exit 69; }
# shellcheck source=/dev/null
source "$SCRIPT_DIR/../lib/modules.sh"

# --module podany jako artifactId zamieniamy na katalog modułu, po którym filtruje QualityReport
args=("$@"); dir="."
for (( i = 0; i + 1 < $#; i += 2 )); do [[ "${args[i]}" == "--dir" ]] && dir="${args[i + 1]}"; done
for (( i = 0; i + 1 < $#; i += 2 )); do
  [[ "${args[i]}" == "--module" && -d "$dir" ]] && args[i + 1]="$(module_dir "$dir" "${args[i + 1]}")"
done
exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$SCRIPT_DIR/../lib/QualityReport.java" ${args[@]+"${args[@]}"}
