#!/usr/bin/env bash
# test-report.sh: streszcza raporty Surefire/Failsafe (TEST-*.xml).
# Opcje: test-report.sh --help
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v java >/dev/null 2>&1 || { echo "Błąd: brak polecenia java w PATH" >&2; exit 69; }
exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$SCRIPT_DIR/../lib/TestReport.java" "$@"
