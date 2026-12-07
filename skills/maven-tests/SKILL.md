---
name: maven-tests
description: Skrypty do uruchamiania testów Maven (składanie komendy mvn, log w pliku, streszczenie raportów Surefire/Failsafe) i do streszczania wyników JMH z jmh-result.json. Używaj ich zamiast ręcznego wywoływania mvn i czytania raportów XML/JSON.
---

# Skrypty testów Maven

Skrypty pluginu są w `${CLAUDE_PLUGIN_ROOT}/scripts/` i nie ma ich w `PATH`; wywołuj je pełną ścieżką, np. `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`, z katalogu głównego projektu
(inny katalog projektu podaj przez `--dir`). Każdy ma `--help`.

## mvn-run.sh: uruchomienie testów

Składa komendę `mvn -B -ntp ...` (zawsze `mvn`, nigdy `mvnw`), zapisuje pełny log do pliku
i wypisuje tylko streszczenie, a na końcu wywołuje `${CLAUDE_PLUGIN_ROOT}/scripts/test-report.sh` dla raportów z tego uruchomienia.

| Prośba | Wywołanie |
| :- | :- |
| wszystkie testy jednostkowe | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh` |
| pełna weryfikacja | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh -c -g verify` |
| jedna klasa | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh -t OrderServiceTest` |
| metoda JUnit | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh -t 'OrderServiceTest#shouldRejectEmptyOrder'` |
| feature Spocka (spacje w nazwie) | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh -t 'OrderSpec#*reject empty*'` |
| kilka testów | `-t OrderSpec -t 'Payment*Test'` |
| test integracyjny | `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh -i OrderRepositoryIT` (sam przełącza na verify i pomija unit) |
| profil(e) | `-P integration` lub `-P a,b` |
| moduł (katalog albo `artifactId`) | `-m order-service` (dodaje `-am`; `--no-am` wyłącza) |
| właściwość | `-D spring.profiles.active=test` lub `-Dspring.profiles.active=test` |
| inne argumenty mvn | po `--`, np. `-- -T 1C` |
| podgląd komendy | `-n` (`--dry-run`) |
| benchmarki / build bez testów | `--no-report`, `--skip-tests`, `-g package` |

Wyjście:
- `KOMENDA:` dokładna komenda, `LOG:` ścieżka pliku logu (wypisywana przed startem, więc przy
  uruchomieniu w tle można śledzić plik), `EXIT=` kod wyjścia mvn i czas
- `--- Reaktor ---` statusy modułów (projekty wielomodułowe)
- `--- Błędy buildu ---` linie `[ERROR]` bez szablonów i bez listy testów (kompilacja, zależności, pluginy)
- `--- Wyniki JMH ---` pliki `jmh-result*.json` zapisane w trakcie tego uruchomienia
- `--- Raporty testów ---` wynik `${CLAUDE_PLUGIN_ROOT}/scripts/test-report.sh`

Kod wyjścia skryptu = kod wyjścia mvn (64 = błędne opcje skryptu).

## test-report.sh: streszczenie raportów Surefire/Failsafe

`${CLAUDE_PLUGIN_ROOT}/scripts/test-report.sh [--dir KATALOG] [--newer-than PLIK] [--package com.example] [--frames 5] [--msg-lines 12] [--max-failures 20]`

Czyta `**/target/surefire-reports/TEST-*.xml` (UNIT) i `**/target/failsafe-reports/TEST-*.xml` (IT). Wypisuje:
- liczniki osobno dla UNIT i IT: run, passed, failed, errors, skipped, flaky
- `Wspólne przyczyny`: testy z tą samą przyczyną źródłową (`Caused by`) albo tym samym wyjątkiem
- `Niezaliczone`: dla każdego testu typ wyjątku, komunikat (przy Spocku z blokiem `Condition not satisfied`),
  przyczynę źródłową i ramki śladu z kodu projektu; kolejne testy z tą samą przyczyną tylko odsyłają do pierwszego
- `Niestabilne`: testy, które przeszły dopiero po ponowieniu (`rerunFailingTestsCount`)
- `Ostrzeżenia`: uszkodzone raporty (np. build przerwany w trakcie zapisu)

Używaj samodzielnie, gdy chcesz ponownie przejrzeć raporty bez uruchamiania testów, albo z `--package`,
gdy domyślny filtr ramek pokazuje za dużo.

Kody wyjścia: 0 = wszystko przeszło, 1 = są niezaliczone, 2 = brak raportów albo któregoś nie da się odczytać.

## jmh-report.sh: streszczenie wyników JMH

`${CLAUDE_PLUGIN_ROOT}/scripts/jmh-report.sh [WYNIK.json] [--dir KATALOG] [--baseline POPRZEDNI.json] [--max-error-pct 10]`

Bez podanego pliku bierze najnowszy `jmh-result*.json` z `--dir`. Wypisuje konfigurację (forks, warmup,
iterations, threads) i tabelę Markdown: benchmark, parametry, tryb, wynik ± błąd, jednostka, błąd względny,
alokacja B/op (gdy był profiler gc). Z `--baseline` dodaje poprzedni wynik, zmianę procentową i ocenę:
- `lepiej` / `gorzej`: przedziały ufności się nie nakładają; dla `thrpt` więcej znaczy lepiej, dla
  `avgt`, `sample`, `ss` mniej znaczy lepiej
- `bez istotnej zmiany`: przedziały się nakładają
- `nowy`: brak w poprzednich wynikach

Pod tabelą `Uwagi`: niestabilne pomiary (błąd powyżej progu), brak przedziału błędu, `forks=0`,
inna konfiguracja niż w porównaniu, benchmarki, których brakuje w nowych wynikach.

Kody wyjścia: 0 = OK, 1 = istotna regresja względem `--baseline`, 2 = brak lub błędny plik.
