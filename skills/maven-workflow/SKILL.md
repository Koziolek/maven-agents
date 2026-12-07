---
name: maven-workflow
description: Kiedy i w jakiej kolejności delegować do subagentów pluginu maven-agents (spock-tester, maven-test-runner, maven-code-quality) po zmianach w kodzie Java/Groovy w projekcie Maven. Używaj po zakończeniu zmian w src/main lub src/test, przed commitem lub PR.
---

# Praca z agentami maven-agents

Plugin dostarcza trzech subagentów. Używaj ich proaktywnie, bez czekania na prośbę użytkownika:

1. **`maven-agents:spock-tester`**: po dodaniu lub zmianie kodu w `src/main`, który nie ma testów albo którego
   testy nie obejmują zmienionego zachowania. Podaj klasy i moduł.
2. **`maven-agents:maven-test-runner`**: po zakończeniu zmian w kodzie produkcyjnym lub testach, żeby sprawdzić,
   że testy modułu przechodzą. Podaj moduł; pełne `clean verify` tylko przed commitem lub PR.
3. **`maven-agents:maven-code-quality`**: po zakończeniu zmian, przed commitem lub PR, ze sprawdzeniem zmienionych
   plików. Formatowanie tylko wtedy, gdy użytkownik o nie prosi.

Zasady:
- Kolejność: spock-tester → maven-test-runner → maven-code-quality.
- Uruchamiaj ich po kolei, nigdy równolegle: wszyscy używają Mavena i katalogów `target/`.
- Nie deleguj przy zmianach tylko w dokumentacji lub w konfiguracji niezwiązanej z kodem.
- Raporty agentów to diagnoza. Poprawki w kodzie produkcyjnym robisz Ty (agenci nie mogą go zmieniać:
  blokuje to hook pluginu).
- Jeśli agent zgłosi, że hook zablokował mu potrzebne polecenie, nie próbuj obejść blokady; wykonaj krok sam
  albo zapytaj użytkownika.
