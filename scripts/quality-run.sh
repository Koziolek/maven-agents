#!/usr/bin/env bash
# quality-run.sh: uruchamia narzędzia jakości kodu skonfigurowane w projekcie Maven (checkstyle, PMD/CPD,
# SpotBugs, CodeNarc, formatter, impsort, Spotless) i streszcza ich raporty (quality-report.sh).
# Z --format uruchamia cele formatujące (formatter:format, impsort:sort, spotless:apply) i wypisuje zmienione pliki.
# Zawsze używa `mvn`, nigdy Maven Wrappera.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=/dev/null
source "$SCRIPT_DIR/../lib/modules.sh"
POM_INFO="$SCRIPT_DIR/pom-info.sh"

usage() {
  cat <<'EOF'
Użycie: quality-run.sh [opcje] [-- dodatkowe argumenty mvn]

Tryby:
  (domyślnie)             sprawdzenie: uruchamia cele sprawdzające wykrytych pluginów i streszcza raporty
      --lifecycle         sprawdzenie tak jak w CI: mvn verify -DskipTests (tylko wykonania podpięte pod cykl życia)
      --format            formatowanie: formatter:format, impsort:sort, spotless:apply (tylko na wyraźną prośbę)

Opcje:
  -C, --dir KATALOG       katalog główny projektu (domyślnie: bieżący)
  -P, --profile NAZWA     profil Mavena; można powtarzać
  -m, --module MODUŁ      moduł (-pl); można powtarzać; przy sprawdzeniu dodaje -am, raport pokazuje tylko te moduły
      --tools LISTA       tylko wybrane narzędzia, np. checkstyle,pmd (nazwy: checkstyle, pmd, codenarc,
                          spotless, impsort, formatter, spotbugs)
      --compile           skompiluj projekt także bez SpotBugs, żeby zebrać ostrzeżenia javac
      --changed           raport tylko dla plików zmienionych w git (niezacommitowane i nieśledzone)
      --since REF         jak --changed, plus pliki zmienione od REF (np. origin/main)
  -D KLUCZ=WARTOŚĆ        właściwość systemowa; można powtarzać
  -l, --log PLIK          plik logu (domyślnie: /tmp/quality-run-<data>-<czas>.log)
  -n, --dry-run           tylko wypisz komendy
  -h, --help

Kody wyjścia: 0 = brak uwag, 1 = są uwagi lub błąd narzędzia, 2 = brak raportów, 3 = brak pluginów jakości,
64 = błędne opcje.
EOF
}

die() { echo "Błąd: $*" >&2; echo "Pomoc: quality-run.sh --help" >&2; exit 64; }
need_value() { [[ $# -ge 2 && -n "$2" ]] || die "opcja $1 wymaga wartości"; }
join_by_comma() { local IFS=,; echo "$*"; }
shell_quote() {
  local out=() a
  for a in "$@"; do
    if [[ "$a" =~ ^[A-Za-z0-9_./=:,@+%#-]+$ ]]; then out+=("$a"); else out+=("'${a//\'/\'\\\'\'}'"); fi
  done
  echo "${out[*]}"
}

mode=check; dir="."; log=""; dry_run=false; compile=false; changed=false; since=""; tools=""
profiles=(); modules=(); props=(); extra=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --lifecycle)  mode=lifecycle; shift ;;
    --format)     mode=format; shift ;;
    -C|--dir)     need_value "$@"; dir="$2"; shift 2 ;;
    -P|--profile) need_value "$@"; profiles+=("$2"); shift 2 ;;
    -m|--module)  need_value "$@"; modules+=("$2"); shift 2 ;;
    --tools)      need_value "$@"; tools="$2"; shift 2 ;;
    --compile)    compile=true; shift ;;
    --changed)    changed=true; shift ;;
    --since)      need_value "$@"; since="$2"; changed=true; shift 2 ;;
    -D)           need_value "$@"; props+=("-D$2"); shift 2 ;;
    -D?*)         props+=("$1"); shift ;;
    -l|--log)     need_value "$@"; log="$2"; shift 2 ;;
    -n|--dry-run) dry_run=true; shift ;;
    -h|--help)    usage; exit 0 ;;
    --)           shift; extra=("$@"); break ;;
    *)            die "nieznana opcja: $1" ;;
  esac
done

[[ -f "$dir/pom.xml" ]] || die "brak pom.xml w katalogu: $dir"
if (( ${#modules[@]} )); then
  for i in "${!modules[@]}"; do modules[i]="$(module_dir "$dir" "${modules[i]}")"; done
fi
[[ -x "$POM_INFO" ]] || die "brak skryptu $POM_INFO (niepełna instalacja pluginu)"

# --- wspólne argumenty mvn ---
common=(-B -ntp)
(( ${#profiles[@]} )) && common+=(-P "$(join_by_comma "${profiles[@]}")")

# --- cele z efektywnego POM ---
pom_args=(-C "$dir" --quality-goals)
(( ${#profiles[@]} )) && for p in "${profiles[@]}"; do pom_args+=(-P "$p"); done
if ! goals_out="$("$POM_INFO" "${pom_args[@]}" 2>&1)"; then
  echo "$goals_out" >&2
  exit 1
fi
goals_out="$(echo "$goals_out" | grep -E '^(SRC|BYTECODE|FIX) ' || true)"
if [[ -n "$tools" ]]; then
  pattern="^(SRC|BYTECODE|FIX) ($(echo "$tools" | tr ',' '|')):"
  goals_out="$(echo "$goals_out" | grep -E "$pattern" || true)"
fi
goals_of() { echo "${goals_out:-}" | awk -v g="$1" '$1 == g { print $2 }'; }

# formatter:validate i impsort:check zatrzymują się na pierwszym pliku w module, więc pełną listę
# niesformatowanych plików liczymy inaczej: cele formatujące uruchamiamy na kopii projektu i porównujemy pliki
fmt_goals=()
if [[ "$mode" != format ]]; then
  for g in $(goals_of FIX); do
    case "$g" in formatter:*|impsort:*) fmt_goals+=("$g") ;; esac
  done
fi

# właściwości, dzięki którym narzędzia zapisują raport zamiast przerywać build
# (nie działają, gdy pom ustawia te opcje wprost; wtedy -fae i tak przechodzi przez pozostałe moduły)
soft=(-Dcheckstyle.failOnViolation=false -Dcheckstyle.failsOnError=false
      -Dpmd.failOnViolation=false -Dcpd.failOnViolation=false -Dspotbugs.failOnError=false)
skip_src=(-Dcheckstyle.skip=true -Dpmd.skip=true -Dcpd.skip=true -Dcodenarc.skip=true
          -Dformatter.skip=true -Dimpsort.skip=true -Dspotless.check.skip=true)

# najwyżej dwa uruchomienia mvn: cmd1 (źródła / cykl życia / formatowanie) i cmd2 (kod skompilowany)
name1=""; name2=""; cmd1=(); cmd2=()

pl=()
if (( ${#modules[@]} )); then
  pl=(-pl "$(join_by_comma "${modules[@]}")")
  [[ "$mode" != format ]] && pl+=(-am)
fi
tail_args=()
(( ${#props[@]} )) && tail_args+=("${props[@]}")
(( ${#extra[@]} )) && tail_args+=("${extra[@]}")

case "$mode" in
  check)
    src_goals=()
    for g in $(goals_of SRC); do
      case "$g" in formatter:validate*|impsort:check*) ;; *) src_goals+=("$g") ;; esac
    done
    bc_goals=()
    while IFS= read -r g; do [[ -n "$g" ]] && bc_goals+=("$g"); done < <(goals_of BYTECODE)
    if (( ${#src_goals[@]} + ${#bc_goals[@]} + ${#fmt_goals[@]} == 0 )) && ! $compile; then
      echo "Nie wykryto pluginów jakości (checkstyle, PMD, SpotBugs, CodeNarc, formatter, impsort, Spotless)"
      echo "w efektywnym POM${tools:+ (filtr --tools: $tools)}. Sprawdź: pom-info.sh"
      exit 3
    fi
    (( ${#src_goals[@]} )) && name1="źródła" && cmd1=(mvn "${common[@]}" -fae ${pl[@]+"${pl[@]}"} "${src_goals[@]}" "${soft[@]}" ${tail_args[@]+"${tail_args[@]}"})
    if (( ${#bc_goals[@]} )) || $compile; then
      name2="kod skompilowany"
      cmd2=(mvn "${common[@]}" -fae ${pl[@]+"${pl[@]}"} test-compile ${bc_goals[@]+"${bc_goals[@]}"} \
        "${soft[@]}" "${skip_src[@]}" -DskipTests ${tail_args[@]+"${tail_args[@]}"})
    fi
    ;;
  lifecycle)
    name1="cykl życia"
    cmd1=(mvn "${common[@]}" -fae ${pl[@]+"${pl[@]}"} verify -DskipTests -DskipITs "${soft[@]}" ${tail_args[@]+"${tail_args[@]}"})
    ;;
  format)
    fix_goals=()
    while IFS= read -r g; do [[ -n "$g" ]] && fix_goals+=("$g"); done < <(goals_of FIX)
    if (( ${#fix_goals[@]} == 0 )); then
      echo "Nie wykryto pluginu formatującego (formatter-maven-plugin, impsort-maven-plugin, spotless-maven-plugin)"
      echo "w efektywnym POM${tools:+ (filtr --tools: $tools)}."
      exit 3
    fi
    name1="formatowanie"
    cmd1=(mvn "${common[@]}" ${pl[@]+"${pl[@]}"} "${fix_goals[@]}" ${tail_args[@]+"${tail_args[@]}"})
    ;;
esac

[[ -n "$name1" ]] && echo "KOMENDA ($name1): (cd $(shell_quote "$dir") && $(shell_quote "${cmd1[@]}"))"
[[ -n "$name2" ]] && echo "KOMENDA ($name2): (cd $(shell_quote "$dir") && $(shell_quote "${cmd2[@]}"))"
fmt_pl=()
(( ${#modules[@]} )) && fmt_pl=(-pl "$(join_by_comma "${modules[@]}")")
fmt_cmd() { fc=(mvn "${common[@]}" -fae ${fmt_pl[@]+"${fmt_pl[@]}"} "$1" ${tail_args[@]+"${tail_args[@]}"}); }
for g in ${fmt_goals[@]+"${fmt_goals[@]}"}; do
  fmt_cmd "$g"
  echo "KOMENDA (sprawdzenie formatowania w kopii projektu): (cd <kopia> && $(shell_quote "${fc[@]}"))"
done
$dry_run && exit 0
command -v mvn >/dev/null 2>&1 || die "brak polecenia mvn w PATH"

# --- uruchomienie ---
[[ -n "$log" ]] || log="/tmp/quality-run-$(date +%Y%m%d-%H%M%S).log"
: >"$log"
marker="$(mktemp /tmp/quality-run-marker.XXXXXX)"
changed_list="$(mktemp /tmp/quality-run-changed.XXXXXX)"
trap 'rm -f "$marker" "$changed_list"' EXIT
echo "LOG: $log"

git_dirty() { # ścieżka<TAB>suma kontrolna dla plików zmienionych i nieśledzonych
  local top
  top="$(git -C "$dir" rev-parse --show-toplevel 2>/dev/null)" || return 0
  git -C "$dir" status --porcelain -uall | cut -c4- | sed 's/.* -> //' | while IFS= read -r f; do
    [[ -f "$top/$f" ]] && printf '%s\t%s\n' "$f" "$(cksum <"$top/$f" | cut -d' ' -f1)"
  done
}

is_git=false
git -C "$dir" rev-parse --is-inside-work-tree >/dev/null 2>&1 && is_git=true
before=""
[[ "$mode" == format ]] && $is_git && before="$(git_dirty)"

run_dir="$dir"
run_mvn() { # $1 = nazwa, reszta = komenda; uruchamia w $run_dir
  local name="$1" start code; shift
  echo "===== $name: $(shell_quote "$@")" >>"$log"
  start=$(date +%s)
  (cd "$run_dir" && "$@") >>"$log" 2>&1
  code=$?
  echo "EXIT ($name)=$code  (czas: $(( $(date +%s) - start ))s)"
}
[[ -n "$name1" ]] && run_mvn "$name1" "${cmd1[@]}"
[[ -n "$name2" ]] && run_mvn "$name2" "${cmd2[@]}"

# --- pełna lista niesformatowanych plików: formatowanie kopii projektu i porównanie plików ---
if (( ${#fmt_goals[@]} )); then
  copy="$(mktemp -d /tmp/quality-format.XXXXXX)"
  trap 'rm -f "$marker" "$changed_list"; rm -rf "$copy"' EXIT
  # pliki projektu bez .git, node_modules, .idea i katalogów wynikowych (target obok pom.xml);
  # pakiet o nazwie "target" w źródłach zostaje
  project_files() {
    find . \( -name .git -o -name node_modules -o -name .idea -o \( -type d -name target -exec test -f '{}/../pom.xml' \; \) \) -prune \
      -o \( -type f -o -type l \) -print
  }
  (cd "$dir" && project_files | tar cf - -T -) | (cd "$copy" && tar xf -)
  snapshot() { # ścieżka<TAB>suma dla plików kopii
    (cd "$copy" && project_files | tr '\n' '\0' | xargs -0 cksum \
      | awk '{ c = $1; $1 = ""; $2 = ""; sub(/^ +/, ""); sub(/^\.\//, ""); print $0 "\t" c }' | sort)
  }
  prev="$(snapshot)"
  run_dir="$copy"
  summary=()
  for g in "${fmt_goals[@]}"; do
    tool="${g%%:*}"
    fmt_cmd "$g"
    run_mvn "sprawdzenie formatowania w kopii ($tool)" "${fc[@]}"
    cur="$(snapshot)"
    files="$(comm -13 <(echo "$prev") <(echo "$cur") | cut -f1 | sort -u)"
    n=0
    if [[ -n "$files" ]]; then
      while IFS= read -r f; do echo "[QUALITY] UNFORMATTED $tool $f" >>"$log"; n=$((n + 1)); done <<<"$files"
    fi
    summary+=("$tool: $n")
    prev="$cur"
  done
  run_dir="$dir"
  echo "Niesformatowane pliki (pełna lista w raporcie): $(join_by_comma "${summary[@]}" | sed 's/,/, /g')"
fi

# przerwane cele bez tych, które przerwały się z powodu samych uwag (te są w raporcie niżej)
failures="$(grep -E '^\[ERROR\] Failed to execute goal' "$log" \
  | grep -viE 'violation|previously formatted|not sorted|format violations|bugs found|PMD Failure|CPD Failure|Compilation failure' \
  | sed -E 's/^\[ERROR\] //' | cut -c1-300 | awk '!seen[$0]++' | head -n 15)"
status=0
if [[ -n "$failures" ]]; then
  status=1
  echo "--- Przerwane cele, nie z powodu uwag (max 15) ---"
  echo "$failures"
fi

if [[ "$mode" == format ]]; then
  if ! $is_git; then
    echo "--- Zmienione pliki ---"
    echo "(katalog nie jest repozytorium git; nie da się wskazać zmienionych plików)"
    exit "$status"
  fi
  after="$(git_dirty)"
  echo "--- Pliki zmienione przez formatowanie ---"
  diff_out="$(comm -13 <(echo "$before" | sort) <(echo "$after" | sort) | cut -f1 | sort -u)"
  if [[ -n "$diff_out" ]]; then
    echo "$diff_out"
    echo "(razem: $(echo "$diff_out" | wc -l | tr -d ' '))"
  else
    echo "(brak; kod był już sformatowany)"
  fi
  exit "$status"
fi

# --- raport ---
report_args=(--dir "$dir" --newer-than "$marker" --log "$log")
if $changed; then
  if ! $is_git; then
    echo "UWAGA: --changed wymaga repozytorium git; raport obejmie wszystkie pliki"
  else
    { git -C "$dir" status --porcelain -uall | cut -c4- | sed 's/.* -> //'
      [[ -n "$since" ]] && git -C "$dir" diff --name-only "$since...HEAD"
    } | sort -u >"$changed_list"
    report_args+=(--files "$changed_list")
    echo "Raport ograniczony do plików zmienionych w git: $(wc -l <"$changed_list" | tr -d ' ')${since:+ (od $since)}"
  fi
fi
(( ${#modules[@]} )) && for m in "${modules[@]}"; do report_args+=(--module "$m"); done

echo "--- Raport ---"
"$SCRIPT_DIR/quality-report.sh" "${report_args[@]}"
report_code=$?
(( report_code != 0 )) && exit "$report_code"
exit "$status"
