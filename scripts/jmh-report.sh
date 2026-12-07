#!/usr/bin/env bash
# jmh-report.sh: streszcza wyniki JMH (jmh-result.json), opcjonalnie porównuje z poprzednimi.
# Opcje: jmh-report.sh --help
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
command -v java >/dev/null 2>&1 || { echo "Błąd: brak polecenia java w PATH" >&2; exit 69; }
exec java -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$SCRIPT_DIR/../lib/JmhReport.java" "$@"
