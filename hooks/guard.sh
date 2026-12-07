#!/usr/bin/env bash
# guard.sh: hook PreToolUse pluginu maven-agents. Chroni projekt przed niechcianymi zmianami ze strony
# agentów pluginu (spock-tester, maven-test-runner, maven-code-quality). Inne sesje i agenci nie są dotknięci.
#
# Zasady:
#   - Write/Edit/MultiEdit: tylko spock-tester i tylko pliki w src/test/** wewnątrz projektu; NotebookEdit: nikt.
#   - Bash: tylko skrypty pluginu i polecenia tylko do odczytu (lista ALLOWED niżej). Bez podstawiania poleceń
#     ($(...), `...`) i zmiennych, bez zapisu (przekierowania, -l) poza /tmp, bez opcji uruchamiających programy.
#     quality-run.sh --format tylko dla maven-code-quality. Polecenie parsowane z uwzględnieniem cudzysłowów.
#
# Odmowa: kod wyjścia 2 i powód na stderr (Claude Code blokuje wywołanie i przekazuje powód agentowi).
# Brak decyzji: kod 0 bez wyjścia (zwykłe zasady uprawnień).

set -uo pipefail

input="$(cat)"

# szybkie wyjście, gdy wywołanie nie pochodzi od subagenta (bez uruchamiania jq, żeby nie spowalniać innych sesji)
[[ "$input" == *'"agent_type"'* ]] || exit 0
agent_type=""
if command -v jq >/dev/null 2>&1; then
  agent_type="$(printf '%s' "$input" | jq -r '.agent_type // empty' 2>/dev/null)"
else
  agent_re='"agent_type"[[:space:]]*:[[:space:]]*"([^"]*)"'   # bez jq: przybliżenie, potem i tak odmowa
  [[ "$input" =~ $agent_re ]] && agent_type="${BASH_REMATCH[1]}"
fi
agent="${agent_type##*:}"
case "$agent" in
  spock-tester|maven-test-runner|maven-code-quality) ;;
  *) exit 0 ;;
esac

deny() {
  echo "maven-agents (agent $agent): $*" >&2
  exit 2
}

command -v jq >/dev/null 2>&1 || deny "hook ochronny wymaga jq (zainstaluj jq); do tego czasu operacja jest zablokowana."

tool="$(printf '%s' "$input" | jq -r '.tool_name // empty')"
cwd="$(printf '%s' "$input" | jq -r '.cwd // empty')"

SCRIPTS=" mvn-run.sh test-report.sh jmh-report.sh pom-info.sh quality-run.sh quality-report.sh spec-map.sh "
ALLOWED=" cd pwd ls cat head tail wc grep egrep fgrep rg sort uniq cut tr diff cmp file stat du which echo printf true false sleep test [ date basename dirname realpath nproc jq "
GIT_READ=" status diff log show ls-files rev-parse blame describe shortlog grep cat-file merge-base "

MAX_COMMAND=4000

norm() { printf '%s' "${1//\\//}"; }   # ścieżki Windows: \ -> /

# ---------------------------------------------------------------- edycja plików

check_file_edit() {
  local path
  path="$(printf '%s' "$input" | jq -r '.tool_input.file_path // .tool_input.notebook_path // empty')"
  [[ "$tool" == "NotebookEdit" ]] && deny "edycja notatników jest zablokowana."
  [[ "$agent" == "spock-tester" ]] || deny "ten agent nie może zmieniać plików (próba: $tool $path)."
  [[ -n "$path" ]] || deny "brak ścieżki pliku w wywołaniu $tool."
  path="$(norm "$path")"; local root; root="$(norm "$cwd")"
  case "/$path/" in */../*|*/./*) deny "ścieżka z '..' lub '.' jest zablokowana: $path" ;; esac
  [[ -n "$root" && "$path" == "$root"/* ]] || deny "zapis poza katalogiem projektu jest zablokowany: $path"
  local rel="${path#"$root"/}"
  case "$rel" in
    src/test/*|*/src/test/*) exit 0 ;;
    *) deny "spock-tester może zapisywać tylko w src/test/** (próba: $rel). Kodu produkcyjnego i pom.xml nie zmieniaj; opisz potrzebną zmianę w raporcie." ;;
  esac
}

# ---------------------------------------------------------------- Bash

is_plugin_script() { # $1 = pierwsze słowo polecenia; tylko pełna ścieżka do scripts/ pluginu
  local w; w="$(norm "$1")"
  local base="${w##*/}"
  [[ "$SCRIPTS" == *" $base "* ]] || return 1
  # ścieżka względna zależałaby od 'cd' w poleceniu, a sama nazwa od PATH
  [[ "$w" == /* || "$w" == [A-Za-z]:/* ]] || return 1
  [[ -n "${CLAUDE_PLUGIN_ROOT:-}" ]] || return 1
  local dir
  dir="$(cd "$(dirname "$w")" 2>/dev/null && pwd -P)" || return 1
  [[ "$dir" == "$(cd "$CLAUDE_PLUGIN_ROOT/scripts" 2>/dev/null && pwd -P)" ]]
}

tmp_path() { # czy ścieżka to /dev/null albo plik w /tmp (bez '..' i wzorców)
  case "$1" in
    /dev/null) return 0 ;;
    *'/../'*|*/..|*'*'*|*'?'*|*'['*) return 1 ;;
    /tmp/*) return 0 ;;
  esac
  return 1
}

check_mvn_extra() { # argumenty przekazywane do mvn po '--': tylko opcje, bez celów
  local a value=""
  for a in "$@"; do
    case "$value" in
      log) tmp_path "$a" || deny "log Mavena można zapisać tylko w /tmp (próba: $a)."; value=""; continue ;;
      any) value=""; continue ;;
    esac
    case "$a" in
      -l|--log-file) value=log ;;
      --log-file=*) tmp_path "${a#*=}" || deny "log Mavena można zapisać tylko w /tmp (próba: ${a#*=})." ;;
      -l*) tmp_path "${a#-l}" || deny "log Mavena można zapisać tylko w /tmp (próba: ${a#-l})." ;;
      -pl|--projects|-P|--activate-profiles|-T|--threads|-rf|--resume-from|-D|--define) value=any ;;
      -*) ;;
      *) deny "dodatkowe cele Mavena po '--' są zablokowane (próba: $a)." ;;
    esac
  done
}

check_script() { # $1 = nazwa skryptu pluginu, reszta = argumenty
  local base="$1"; shift
  [[ "$base" == mvn-run.sh || "$base" == quality-run.sh ]] || return 0
  while (( $# )); do
    case "$1" in
      -l|--log) tmp_path "${2:-}" || deny "log można zapisać tylko w /tmp (próba: ${2:-})." ;;
      -g|--goal)
        case "${2:-}" in
          test|verify|package|integration-test) ;;
          *) deny "cel '${2:-}' jest zablokowany (agenci nie instalują artefaktów)." ;;
        esac ;;
      --format)
        [[ "$agent" == "maven-code-quality" ]] || deny "formatowanie (quality-run.sh --format) może uruchomić tylko maven-code-quality." ;;
      --)
        shift
        [[ "$agent" == "spock-tester" ]] && deny "spock-tester nie może przekazywać dodatkowych argumentów mvn po '--'."
        check_mvn_extra "$@"
        return 0 ;;
    esac
    shift
  done
}

check_git() {
  while (( $# )); do
    case "$1" in
      -C) shift; (( $# )) && shift ;;
      --no-pager) shift ;;
      -*) deny "opcja git '$1' jest zablokowana (dozwolone przed poleceniem: -C, --no-pager)." ;;
      *) break ;;
    esac
  done
  local sub="${1:-}"; (( $# )) && shift
  if [[ "$sub" == "branch" ]]; then
    [[ "$*" == "--show-current" ]] && return 0
    deny "git branch jest dozwolony tylko z --show-current."
  fi
  [[ -n "$sub" && "$GIT_READ" == *" $sub "* ]] || deny "git $sub jest zablokowany; dozwolone tylko polecenia git do odczytu (status, diff, log, show, ...)."
  local a
  for a in "$@"; do
    [[ "$a" == "--" ]] && break
    case "$a" in
      --out*|--ext*|--textc*|--op*) deny "opcja git '$a' zapisuje plik lub uruchamia program." ;;
    esac
    [[ "$sub" == "grep" && "$a" =~ ^-[A-Za-z]*O ]] && deny "git grep -O uruchamia program."
  done
}

check_command() { # słowa jednego polecenia, już bez cudzysłowów
  while (( $# )); do
    case "$1" in
      '{'|'}'|'!') shift ;;
      LANG=*|LC_*=*|TZ=*|COLUMNS=*) shift ;;
      [A-Za-z_]*=*) deny "ustawianie zmiennej '${1%%=*}' jest zablokowane." ;;
      *) break ;;
    esac
  done
  [[ "${1:-}" == "timeout" && "${2:-}" =~ ^[0-9]+[smhd]?$ ]] && shift 2
  (( $# )) || return 0
  local w="$1" a n=0; shift
  local base="${w##*/}"

  if is_plugin_script "$w"; then
    check_script "$base" "$@"
    return 0
  fi
  [[ "$SCRIPTS" == *" $base "* ]] && deny "skrypt $w nie jest skryptem pluginu; wywołaj ${CLAUDE_PLUGIN_ROOT:-<plugin>}/scripts/$base."

  case "$base" in
    git) check_git "$@"; return 0 ;;
    find)
      for a in "$@"; do
        case "$a" in
          -delete|-exec|-execdir|-ok|-okdir|-fprint|-fprint0|-fprintf|-fls) deny "find z -delete/-exec/-fprint jest zablokowany." ;;
        esac
      done
      return 0 ;;
    sort)
      for a in "$@"; do
        [[ "$a" =~ ^-[A-Za-z]*o || "$a" == --o* || "$a" == --co* ]] && deny "sort z '$a' zapisuje plik lub uruchamia program."
      done ;;
    uniq)
      while (( $# )); do
        case "$1" in
          -f|-s|-w) shift ;;
          -?*) ;;
          *) n=$((n + 1)) ;;
        esac
        (( $# )) && shift
      done
      (( n <= 1 )) || deny "uniq z plikiem wyjściowym jest zablokowany."
      return 0 ;;
    rg)
      for a in "$@"; do
        [[ "$a" == --pre || "$a" == --pre=* || "$a" == --hostname-bin* ]] && deny "rg $a uruchamia program."
      done ;;
    file)
      for a in "$@"; do
        [[ "$a" =~ ^-[A-Za-z]*C || "$a" == --comp* ]] && deny "file -C zapisuje plik."
      done ;;
    date)
      for a in "$@"; do
        [[ "$a" =~ ^-[A-Za-z]*s || "$a" == --s* ]] && deny "ustawianie daty jest zablokowane."
      done ;;
    printf|test|'[')
      for a in "$@"; do
        [[ "$a" == -v* ]] && deny "$base -v jest zablokowane."
      done ;;
    sed)
      [[ $# -ge 2 && $# -le 3 && "$1" == "-n" && "$2" =~ ^[0-9]+(,([0-9]+|\$))?p$ && "${3:-x}" != -* ]] && return 0
      deny "sed jest dozwolony tylko jako 'sed -n N,Mp plik'; do czytania używaj narzędzia Read." ;;
    java)
      [[ $# -eq 1 && ( "$1" == "-version" || "$1" == "--version" ) ]] && return 0
      if [[ "$agent" == "maven-test-runner" && "${1:-}" == "-jar" && "${2:-}" =~ (^|/)target/[^/]*\.jar$ \
            && "/$2/" != */../* && "$2" != *'?'* && "$2" != *'['* ]]; then
        shift 2
        while (( $# )); do
          case "$1" in
            -o|-rff) tmp_path "${2:-}" || deny "wyniki JMH można zapisać tylko w /tmp (próba: ${2:-})." ;;
          esac
          shift
        done
        return 0
      fi
      deny "java jest dozwolona tylko jako 'java -version' (i 'java -jar <moduł>/target/*.jar' dla maven-test-runner)." ;;
    mvn|mvnw)
      [[ $# -eq 1 && ( "$1" == "-v" || "$1" == "--version" ) ]] && return 0
      deny "$base wywołany bezpośrednio jest zablokowany; używaj mvn-run.sh albo quality-run.sh." ;;
  esac
  [[ "$ALLOWED" == *" $base "* ]] && return 0
  deny "polecenie '$base' jest niedozwolone. Dozwolone: skrypty pluginu (${SCRIPTS# }) oraz polecenia tylko do odczytu (ls, cat, head, tail, grep, rg, find bez -exec, git status/diff/log/show, ...). Pliki czytaj narzędziami Read, Grep i Glob."
}

# ---------------------------------------------------------------- parser polecenia

# stan parsera: słowa bieżącego polecenia, bieżące słowo i jego postać z zamaskowanymi cytatami
words=(); word=""; bare=""; has_word=false; redir=""

end_word() {
  $has_word || return 0
  local brace_re='\{[^}]*(,|\.\.)[^}]*\}'
  [[ "$bare" =~ $brace_re ]] && deny "rozwijanie nawiasów {a,b} jest zablokowane; ujmij argument w cudzysłów."
  case "$redir" in
    out) tmp_path "$word" || deny "przekierowanie do pliku '$word' jest zablokowane (dozwolone tylko /dev/null i /tmp/...)." ;;
    in) ;;
    *) words+=("$word") ;;
  esac
  word=""; bare=""; has_word=false; redir=""
}

end_command() {
  end_word
  [[ -z "$redir" ]] || deny "przekierowanie bez pliku docelowego."
  (( ${#words[@]} )) && check_command "${words[@]}"
  words=()
}

add_quoted() { word+="$1"; bare+="x"; has_word=true; }

check_expansion() { # $1 = znak po '$'; zmienne i podstawienia mogłyby przemycić opcje
  case "$1" in
    '('|'{'|[A-Za-z0-9_@*#!$-]) deny "zmienne i podstawianie poleceń (\$X, \$(...)) są zablokowane; tekst z '\$' ujmij w apostrofy." ;;
  esac
}

check_bash() {
  local cmd
  cmd="$(printf '%s' "$input" | jq -r '.tool_input.command // empty')"
  [[ -n "$cmd" ]] || exit 0
  # parser działa znak po znaku i czas rośnie kwadratowo; po przekroczeniu limitu czasu (hooks.json)
  # hook nie zablokowałby wywołania, więc długie polecenia odrzucamy od razu
  (( ${#cmd} <= MAX_COMMAND )) || deny "polecenie jest za długie (${#cmd} znaków, limit $MAX_COMMAND); podziel je na krótsze."

  local i=0 len=${#cmd} c next quote=""
  while (( i < len )); do
    c="${cmd:i:1}"; next="${cmd:i+1:1}"
    if [[ "$quote" == "'" ]]; then
      if [[ "$c" == "'" ]]; then quote=""; else add_quoted "$c"; fi
    elif [[ "$quote" == '"' ]]; then
      case "$c" in
        '"') quote="" ;;
        '`') deny "podstawianie poleceń (\`...\`) jest zablokowane." ;;
        '$') check_expansion "$next"; add_quoted "$c" ;;
        \\)
          case "$next" in
            '"'|\\|'$'|'`') add_quoted "$next"; i=$((i + 1)) ;;
            $'\n') i=$((i + 1)) ;;
            *) add_quoted "$c" ;;
          esac ;;
        *) add_quoted "$c" ;;
      esac
    else
      case "$c" in
        "'"|'"') quote="$c"; has_word=true ;;
        \\) [[ "$next" == $'\n' ]] || add_quoted "$next"; i=$((i + 1)) ;;
        '`') deny "podstawianie poleceń (\`...\`) jest zablokowane." ;;
        '$')
          [[ "$next" == "'" || "$next" == '"' ]] && deny "cytowanie \$'...' jest zablokowane."
          check_expansion "$next"; word+="$c"; bare+="$c"; has_word=true ;;
        ' '|$'\t') end_word ;;
        $'\n'|';'|'('|')'|'|') end_command ;;
        '&')
          if [[ "$next" == ">" ]]; then end_word   # &> plik: obsłuży gałąź '>'
          else end_command; fi ;;
        '<'|'>')
          [[ "$next" == "(" ]] && deny "podstawianie procesów <(...), >(...) jest zablokowane."
          [[ "$c" == "<" && "$next" == "<" ]] && deny "here-document jest zablokowany."
          if $has_word && [[ "$bare" =~ ^[0-9]+$ ]]; then word=""; bare=""; has_word=false; fi   # numer deskryptora
          end_word
          if [[ "$c" == "<" ]]; then redir="in"; else redir="out"; fi
          if [[ "$next" == ">" || "$next" == "|" ]]; then i=$((i + 1))
          elif [[ "$next" == "&" ]]; then
            i=$((i + 1))
            if [[ "${cmd:i+1:1}" == [0-9-] ]]; then i=$((i + 1)); redir=""; fi   # 2>&1
          fi ;;
        '#')
          if $has_word; then word+="$c"; bare+="$c"
          else while (( i + 1 < len )) && [[ "${cmd:i+1:1}" != $'\n' ]]; do i=$((i + 1)); done; fi ;;
        *) word+="$c"; bare+="$c"; has_word=true ;;
      esac
    fi
    i=$((i + 1))
  done
  [[ -z "$quote" ]] || deny "niedomknięty cudzysłów w poleceniu."
  end_command
  exit 0
}

case "$tool" in
  Write|Edit|MultiEdit|NotebookEdit) check_file_edit ;;
  Bash) check_bash ;;
  *) exit 0 ;;
esac
