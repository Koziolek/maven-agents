---
name: maven-quality
description: Skrypty do uruchamiania narzędzi jakości kodu w projekcie Maven (checkstyle, PMD/CPD, SpotBugs, CodeNarc, formatter, impsort, Spotless, ostrzeżenia javac) i do streszczania ich raportów; także do formatowania kodu (formatter:format, impsort:sort, spotless:apply). Używaj zamiast ręcznego wywoływania pluginów i czytania raportów XML.
---

# Skrypty jakości kodu Maven

Skrypty pluginu są w `${CLAUDE_PLUGIN_ROOT}/scripts/` i nie ma ich w `PATH`; wywołuj je pełną ścieżką, np. `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`, z katalogu głównego projektu.
Każdy skrypt ma `--help`.
Skrypty korzystają z `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`, więc wykrywają pluginy także
z parent POM-ów i `pluginManagement`.

## quality-run.sh: sprawdzenie albo formatowanie

`${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh [tryb] [opcje] [-- argumenty mvn]`

| Prośba | Wywołanie |
| :- | :- |
| sprawdź jakość całego projektu | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh` |
| sprawdź tylko to, co zmienione | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --changed` |
| sprawdź zmiany względem gałęzi | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --since origin/main` |
| jeden moduł (katalog albo `artifactId`) | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh -m order-service` |
| wybrane narzędzia | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --tools checkstyle,pmd` |
| dorzuć ostrzeżenia javac | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --compile` |
| tak jak w CI (podpięte wykonania) | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --lifecycle` |
| sformatuj kod (tylko na prośbę) | `${CLAUDE_PLUGIN_ROOT}/scripts/quality-run.sh --format` (+ `-m`, `--tools formatter`) |
| podgląd komend | `-n` |

Jak działa sprawdzenie (domyślny tryb):
1. Z efektywnego POM wybiera cele sprawdzające pluginów, które są w projekcie. Gdy plugin ma wykonanie
   z tym celem, wywołuje `cel@id`, żeby użyć konfiguracji z tego wykonania.
2. Uruchomienie „źródła”: `checkstyle:check`, `pmd:check`, `pmd:cpd-check`, `codenarc:codenarc`, `spotless:check`,
   z `-fae` i właściwościami `*.failOnViolation=false`, żeby narzędzia zapisały raporty zamiast przerywać build.
3. Uruchomienie „kod skompilowany” (gdy jest SpotBugs albo `--compile`): `test-compile spotbugs:check`,
   z pominięciem narzędzi z punktu 2.
4. Sprawdzenie formatowania (gdy jest formatter-maven-plugin albo impsort-maven-plugin): `formatter:validate`
   i `impsort:check` zatrzymują się na pierwszym pliku w module, więc zamiast nich skrypt kopiuje projekt
   (bez `target/`, `.git/`) do katalogu tymczasowego, uruchamia tam `impsort:sort` i `formatter:format`
   (z konfiguracją tego samego wykonania) i porównuje pliki. Wynik to pełna lista niesformatowanych plików,
   osobno dla impsort i formattera. Pliki w repozytorium nie są zmieniane; kopia jest usuwana.
   Spotless (`spotless:check`) sam podaje pełną listę, więc działa w punkcie 2.
5. Streszcza raporty z tego uruchomienia przez `${CLAUDE_PLUGIN_ROOT}/scripts/quality-report.sh`.

`--lifecycle` uruchamia zamiast tego `mvn verify -DskipTests -DskipITs`, czyli tylko wykonania podpięte
pod cykl życia, w kolejności i z konfiguracją jak w CI, a potem sprawdzenie formatowania na kopii z punktu 4.
Formatter podpięty pod `validate` może wtedy zatrzymać moduł, zanim ruszą pozostałe narzędzia.

`--format` uruchamia cele naprawiające (`impsort:sort`, `formatter:format`, `spotless:apply`) bez `-am`
i wypisuje pliki, które zmienił (porównanie `git status` przed i po). Zmienia pliki w repozytorium,
więc używaj go tylko na wyraźną prośbę.

Wyjście: `KOMENDA`, `LOG`, `EXIT` każdego uruchomienia, `Niesformatowane pliki` (liczba na narzędzie),
`Przerwane cele` (tylko awarie, które nie wynikają
z samych uwag, np. brak pliku konfiguracji, błąd zależności), potem raport.
Kody wyjścia: 0 = brak uwag, 1 = są uwagi albo awaria narzędzia, 2 = brak raportów, 3 = brak pluginów
jakości w projekcie (albo po filtrze `--tools`), 64 = błędne opcje.

## quality-report.sh: streszczenie raportów

`${CLAUDE_PLUGIN_ROOT}/scripts/quality-report.sh [--dir K] [--newer-than PLIK] [--log PLIK] [--files LISTA]
[--module M] [--tool T] [--min-severity INFO|WARNING|ERROR] [--max-files 25] [--max-per-file 10]`

Czyta `target/checkstyle-result.xml`, `pmd.xml`, `cpd.xml`, `spotbugsXml.xml`, `CodeNarc.xml` oraz log Mavena
(formatter, impsort, Spotless, ostrzeżenia i błędy javac, przerwane cele). Wypisuje:
- tabelę uwag na narzędzie i poziom (ERROR, WARNING, INFO)
- `Najczęstsze reguły` (reguły z co najmniej 2 uwagami)
- `Uwagi wg plików`: najpierw pliki z najpoważniejszymi uwagami; linia, poziom, narzędzie/reguła, komunikat
- `Błędy narzędzi` i `Uwagi` (np. nieczytelny raport)

Poziomy: checkstyle według `severity`; PMD priorytet 1–2 = ERROR, 3 = WARNING, 4–5 = INFO;
SpotBugs i CodeNarc priorytet 1 = ERROR, 2 = WARNING, 3 = INFO; formatery = WARNING.
Niesformatowane pliki są w logu jako linie `[QUALITY] UNFORMATTED <narzędzie> <plik>`, więc samo
`${CLAUDE_PLUGIN_ROOT}/scripts/quality-report.sh --log <LOG>` też je pokaże.

Używaj samodzielnie, żeby przejrzeć istniejące raporty z innym filtrem bez ponownego uruchamiania Mavena
(np. `--min-severity ERROR` albo `--tool spotbugs`). Bez `--newer-than` czyta wszystkie raporty w `target/`,
także stare.

Kody wyjścia: 0 = brak uwag, 1 = są uwagi, 2 = brak raportów.
