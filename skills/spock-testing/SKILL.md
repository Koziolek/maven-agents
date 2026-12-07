---
name: spock-testing
description: Konwencje pisania specyfikacji Spock 2.x (Groovy 4) dla kodu Java/Spring Boot pisanego funkcyjnie z Vavr, oraz skrypt spec-map.sh, który pokazuje, które klasy produkcyjne (zmienione albo z modułu) nie mają testów. Używaj przy pisaniu, uzupełnianiu i poprawianiu testów Spock.
---

# Testy w Spocku

## spec-map.sh: co trzeba przetestować

Skrypty pluginu są w `${CLAUDE_PLUGIN_ROOT}/scripts/` i nie ma ich w `PATH`; wywołuj je pełną ścieżką, np. `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`.

`${CLAUDE_PLUGIN_ROOT}/scripts/spec-map.sh [PLIK...] [--since REF] [-m MODUŁ] [--missing] [-C KATALOG]`

Bez argumentów bierze pliki z `src/main` zmienione w git (niezacommitowane i nieśledzone). Dla każdego
wypisuje rodzaj typu (`class`, `record`, `sealed interface`, `enum`...) i istniejące testy
(`<Nazwa>Spec`, `Test`, `Tests`, `IT`, `IntegrationSpec` w `src/test` tego modułu) albo `BRAK`.
`-m order-service --missing` daje przegląd klas bez testów w całym module (katalog albo `artifactId`).
Kody wyjścia: 0 = wszystkie mają testy, 1 = są klasy bez testów, 2 = brak plików.

Testy uruchamiaj przez `${CLAUDE_PLUGIN_ROOT}/scripts/mvn-run.sh` (skill `maven-tests`),
a konfigurację (wersje Spock/Groovy, includes Surefire, spock-spring, byte-buddy) sprawdzaj przez
`${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh -m <moduł>` (skill `maven-pom-info`).

## Zanim napiszesz test

1. Przeczytaj 1–2 istniejące specyfikacje w tym samym module i trzymaj się ich stylu: język nazw feature'ów,
   układ bloków, sposób budowania danych testowych, klasy pomocnicze (fixtures, buildery).
   Konwencje projektu mają pierwszeństwo przed tym dokumentem.
2. Sprawdź `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`: jeśli includes Surefire nie obejmują `*Spec`, specyfikacja się nie uruchomi.
   Nazwij test tak, jak robią to inne testy w module, albo zgłoś problem z konfiguracją.
3. Testuj publiczne zachowanie klasy, nie implementację. Nie testuj metod prywatnych, getterów bez logiki,
   rekordów bez logiki, interfejsów ani konfiguracji frameworka.

## Układ specyfikacji

- Plik: `src/test/groovy/<ten sam pakiet>/<Klasa>Spec.groovy`, klasa `extends spock.lang.Specification`.
- Testowany obiekt oznacz `@Subject`. Pola współdzielone między feature'ami tylko z `@Shared`
  (np. drogi kontener), pozostałe pola są tworzone od nowa dla każdego feature'a.
- Jeden feature = jedno zachowanie. Nazwa feature'a to zdanie opisujące zachowanie, np.
  `def "odrzuca zamówienie bez pozycji"()`.
- Bloki: `given:` (przygotowanie), `when:` (jedno działanie), `then:` (warunki i interakcje),
  `expect:` (gdy działanie i sprawdzenie to jedno wyrażenie), `where:` (dane), `cleanup:`.
  Etykiety bloków mogą mieć opis: `given: "zamówienie bez pozycji"`.
- W `then:` i `expect:` każda linia jest warunkiem. Warunki w pętli lub w metodzie pomocniczej opakuj
  w `assert` albo w `verifyAll { }` (sprawdza wszystkie i zgłasza wszystkie błędy naraz).
- `with(obiekt) { ... }` zamiast powtarzania `obiekt.` w kolejnych warunkach.

## Testy sterowane danymi

```groovy
def "waliduje kod pocztowy #code"() {
    expect:
    validator.validate(code).isValid() == valid

    where:
    code   || valid
    "00-950" || true
    "00950"  || false
    ""     || false
}
```

- W Spocku 2.x każdy wiersz jest osobnym przypadkiem, `@Unroll` nie jest potrzebne. Parametry wstawiaj
  do nazwy przez `#nazwa`.
- Tabele dla kilku–kilkunastu przypadków; dla wielu danych `where: x << [...]` albo generator.

## Mocki i stuby

- `Stub()` dla zależności, które zwracają dane (zapytania); `Mock()` tylko tam, gdzie sprawdzasz,
  że wywołanie nastąpiło (polecenia, efekty uboczne). Nie sprawdzaj interakcji na stubach.
- Interakcje w `then:`: `1 * repository.save(_)`, `0 * publisher._`. Stubowanie z interakcją w jednym miejscu:
  `1 * repository.findById(42) >> Option.of(order)` (w `then:` albo w `given:` bez krotności dla stuba).
- Ograniczenia argumentów: `_`, `!null`, `{ it.status() == NEW }`, typ `_ as Order`.
- Nie mockuj obiektów wartości (rekordy, DTO, typy Vavr); twórz prawdziwe instancje.
- Mockowanie klas (nie interfejsów) wymaga byte-buddy w classpath (sprawdź `${CLAUDE_PLUGIN_ROOT}/scripts/pom-info.sh`).
- Zależności przekazuj przez konstruktor testowanego obiektu.

## Kod funkcyjny i Vavr

Kod produkcyjny zwraca wartości zamiast rzucać wyjątki, więc sprawdzaj wartości:

```groovy
then:
result.isLeft()
result.getLeft() == new ValidationError("brak pozycji")

and:
with(other.get()) {           // Either.Right / Option.Some / Try.Success
    status() == Status.ACCEPTED
    items().size() == 2
}
```

- `Either`: `isRight()`/`isLeft()`, `get()`, `getLeft()`; `Option`: `isEmpty()`/`isDefined()`, `get()`;
  `Try`: `isSuccess()`/`isFailure()`, `getCause() instanceof X`; `Validation`: `isValid()`, `getError()`.
- Kolekcje Vavr porównuj z kolekcjami Vavr (`List.of(1, 2)`) albo po konwersji `toJavaList()`; groovy'owe
  `[1, 2]` nie jest równe `io.vavr.collection.List`. Importuj Vavr z aliasem, żeby nie mylić z `java.util.List`:
  `import io.vavr.collection.List as VList`.
- `thrown(X)` tylko tam, gdzie kod naprawdę rzuca (granice systemu, `get()` na pustej wartości).
- Rekordy Javy: wywołuj akcesory jawnie (`order.id()`), porównuj całe rekordy przez `==`.
- Klasy `sealed` i dopasowanie wzorców: testuj każdy wariant osobnym feature'em albo wierszem `where:`.

## Pułapki Groovy

- `==` w Groovy wywołuje `equals` (dla `Comparable` `compareTo`), więc `BigDecimal("1.0") == BigDecimal("1.00")` jest prawdą.
- GString (`"id-${x}"`) nie jest równy `String` jako klucz mapy ani w dopasowaniu argumentu mocka;
  używaj zwykłych napisów albo `.toString()`.
- Prawda Groovy: pusta kolekcja, `0`, `""` i `null` są fałszem; w warunkach pisz wprost `list.isEmpty()`.
- Domknięcie przekazane tam, gdzie Java oczekuje interfejsu funkcyjnego, działa (koercja SAM),
  ale typ wyniku sprawdzaj w warunku, nie zakładaj.

## Spring Boot i integracja

- Domyślnie testy jednostkowe bez kontekstu Springa: zwykły `new` z mockami.
- `@SpringBootTest` lub wycinki (`@WebMvcTest`, `@DataJpaTest`) tylko dla testów integracyjnych, nazwanych
  zgodnie z includes Failsafe (np. `*IT`, `*IntegrationSpec`). Wymaga `spock-spring`; mocki w kontekście przez
  `@SpringBean`.
- Testcontainers: `@Testcontainers` na klasie i kontener w polu `@Shared`; port i host z kontenera,
  nie na sztywno. Gdy testy wymagają Dockera, napisz o tym w raporcie.
- Kod asynchroniczny (RabbitMQ, zadania w tle): `new PollingConditions(timeout: 5).eventually { ... }`,
  nigdy `Thread.sleep`.

## Czego nie robić

- Nie zmieniaj kodu produkcyjnego ani `pom.xml`. Jeśli test ujawnia błąd w kodzie produkcyjnym, zostaw test,
  oznacz go `@PendingFeature(reason = "...")` i opisz błąd w raporcie.
- Nie usuwaj ani nie osłabiaj istniejących asercji, żeby test przeszedł.
- Nie używaj `@Ignore` do ukrywania nieprzechodzących testów.
- Nie dodawaj zależności testowych; jeśli czegoś brakuje (np. spock-spring, byte-buddy), zgłoś to.
