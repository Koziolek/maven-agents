---
name: maven-pom-info
description: Skrypt streszczający efektywny POM projektu Maven (moduły, profile, pluginy testów i jakości z wykonaniami i konfiguracją, wersje Spock/Groovy/JUnit/Vavr, ostrzeżenia o konfiguracji). Używaj zamiast ręcznego czytania pom.xml, gdy trzeba ustalić, jakie narzędzia i profile ma projekt.
---

# Streszczenie efektywnego POM

`${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh [-C KATALOG] [-P profil] [-m moduł] [--refresh]`

`-m` we wszystkich skryptach przyjmuje katalog modułu albo `artifactId`.

Skrypty pluginu są w `${CLAUDE_PLUGIN_ROOT}/scripts/` i nie ma ich w `PATH`; wywołuj je pełną ścieżką, np. `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`. Wywołuj z katalogu głównego projektu. Skrypt uruchamia `mvn help:effective-pom` (uwzględnia więc
parent POM-y i `pluginManagement`), zapisuje wynik w `/tmp` i używa go ponownie, dopóki nie zmieni się
żaden `pom.xml`. Pierwsze wywołanie trwa kilka–kilkanaście sekund, kolejne poniżej sekundy.

Wypisuje:
- moduły (z typem pakowania, jeśli inny niż jar) i profile zadeklarowane w `pom.xml` z modułami,
  w których występują (efektywny POM zawiera tylko profile aktywne, dlatego id profili są czytane z plików)
- `== Pluginy ==`: kompilator, gmavenplus, Surefire, Failsafe, checkstyle, PMD, SpotBugs, formatter,
  impsort, Spotless, CodeNarc, JaCoCo, exec, shade; dla każdego wersja, kluczowa konfiguracja i wykonania
  (`id@faza → cele`). Identyczne wpisy są zgrupowane, pod spodem lista modułów.
  `wykonania: brak` znaczy, że plugin nie jest podpięty pod cykl życia i działa tylko wywołany wprost
  (np. `mvn checkstyle:check`).
- `== Kluczowe zależności ==`: Spock, Groovy, JUnit, Mockito, byte-buddy, Testcontainers, Vavr, AssertJ,
  spring-boot-starter-test, ArchUnit, JMH (tylko zależności bezpośrednie)
- `== Uwagi ==`: m.in. Spock bez `*Spec` w includes Surefire, brak gmavenplus, brak spock-spring przy Spring Boot Test

Z `-P` efektywny POM liczony jest z aktywnym profilem (np. `-P benchmark`, żeby zobaczyć pluginy profilu).
Kody wyjścia: 0 = OK, 1 = `mvn help:effective-pom` się nie powiódł (wypisuje błędy), 64 = błędne opcje.
