import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Streszcza wyniki JMH z pliku JSON (-rf json, domyślnie jmh-result.json) i opcjonalnie
 * porównuje je z poprzednim plikiem.
 *
 * Tylko JDK (własny mały parser JSON), bez zależności, uruchamiane jako plik źródłowy:
 * java JmhReport.java [opcje]. Pisane pod Java 25, działa od Java 21.
 *
 * Kody wyjścia: 0 = OK, 1 = istotna regresja względem --baseline, 2 = brak/zły plik, 64 = błędne opcje.
 */
public class JmhReport {

    static final String USAGE = """
            Użycie: jmh-report.sh [WYNIK.json] [opcje]
              WYNIK.json            plik wyników JMH; domyślnie najnowszy jmh-result*.json w --dir
              --dir KATALOG         gdzie szukać wyniku, gdy nie podano pliku (domyślnie: bieżący)
              --baseline PLIK       poprzednie wyniki do porównania
              --max-error-pct N     próg błędu względnego, powyżej którego pomiar jest niestabilny
                                    (domyślnie: 10)
              -h, --help            ta pomoc
            """;

    // ---------------------------------------------------------------- model

    sealed interface Json permits JObj, JArr, JStr, JNum, JBool, JNull {}
    record JObj(Map<String, Json> fields) implements Json {}
    record JArr(List<Json> items) implements Json {}
    record JStr(String value) implements Json {}
    record JNum(double value) implements Json {}
    record JBool(boolean value) implements Json {}
    record JNull() implements Json {}

    record Metric(double score, double error, double ciLow, double ciHigh, String unit) {
        double errorPct() {
            return score == 0 || !Double.isFinite(error) ? Double.NaN : Math.abs(error / score) * 100;
        }
    }

    record Bench(String benchmark, String mode, Map<String, String> params, int threads, int forks,
                 int warmupIterations, int measurementIterations, Metric primary, Map<String, Metric> secondary) {
        String key() { return benchmark + "|" + mode + "|" + params; }
        String shortName() {
            String[] parts = benchmark.split("\\.");
            return parts.length >= 2 ? parts[parts.length - 2] + "." + parts[parts.length - 1] : benchmark;
        }
        String paramsText() {
            return params.isEmpty() ? "-" : params.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
        }
        String config() {
            return "forks=%d, warmup=%d, iterations=%d, threads=%d"
                    .formatted(forks, warmupIterations, measurementIterations, threads);
        }
        boolean higherIsBetter() { return mode.equals("thrpt"); }
        Optional<Metric> allocNorm() {
            return secondary.entrySet().stream()
                    .filter(e -> e.getKey().endsWith("gc.alloc.rate.norm"))
                    .map(Map.Entry::getValue)
                    .findFirst();
        }
    }

    enum Verdict {
        BETTER("lepiej"), WORSE("gorzej"), SAME("bez istotnej zmiany"), NEW("nowy");
        final String label;
        Verdict(String label) { this.label = label; }
    }

    record Comparison(Bench current, Optional<Bench> previous) {
        double changePct() {
            return previous.map(p -> p.primary().score() == 0 ? Double.NaN
                    : (current.primary().score() - p.primary().score()) / Math.abs(p.primary().score()) * 100)
                    .orElse(Double.NaN);
        }
        Verdict verdict() {
            return previous.map(p -> {
                Metric now = current.primary(), before = p.primary();
                boolean overlap = !(Double.isFinite(now.ciLow()) && Double.isFinite(before.ciHigh()))
                        || (now.ciLow() <= before.ciHigh() && before.ciLow() <= now.ciHigh());
                if (overlap) return Verdict.SAME;
                boolean higher = now.score() > before.score();
                return higher == current.higherIsBetter() ? Verdict.BETTER : Verdict.WORSE;
            }).orElse(Verdict.NEW);
        }
    }

    record Options(Optional<Path> result, Path dir, Optional<Path> baseline, double maxErrorPct) {}

    // ---------------------------------------------------------------- main

    public static void main(String[] args) {
        try {
            System.exit(run(parseOptions(List.of(args))));
        } catch (IllegalArgumentException e) {
            System.err.println("Błąd: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(64);
        } catch (IOException | JsonException e) {
            System.err.println("Błąd: " + e.getMessage());
            System.exit(2);
        }
    }

    static Options parseOptions(List<String> args) {
        var o = new Options(Optional.empty(), Path.of("."), Optional.empty(), 10);
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-h") || a.equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (!a.startsWith("-")) {
                o = new Options(Optional.of(Path.of(a)), o.dir(), o.baseline(), o.maxErrorPct());
                continue;
            }
            if (!Set.of("--dir", "--baseline", "--max-error-pct").contains(a)) fail("nieznana opcja: " + a);
            String v = (i + 1 < args.size()) ? args.get(++i) : fail("opcja " + a + " wymaga wartości");
            o = switch (a) {
                case "--dir" -> new Options(o.result(), Path.of(v), o.baseline(), o.maxErrorPct());
                case "--baseline" -> new Options(o.result(), o.dir(), Optional.of(Path.of(v)), o.maxErrorPct());
                case "--max-error-pct" -> new Options(o.result(), o.dir(), o.baseline(), parsePositive(a, v));
                default -> fail("nieznana opcja: " + a);
            };
        }
        return o;
    }

    static double parsePositive(String opt, String v) {
        try {
            double d = Double.parseDouble(v);
            return d > 0 ? d : fail(opt + " musi być > 0");
        } catch (NumberFormatException e) {
            return fail(opt + " wymaga liczby, podano: " + v);
        }
    }

    static <T> T fail(String msg) { throw new IllegalArgumentException(msg); }

    static int run(Options o) throws IOException {
        Path resultFile = o.result().orElseGet(() -> findLatest(o.dir()));
        List<Bench> current = load(resultFile);
        Optional<List<Bench>> baseline = o.baseline().map(JmhReport::loadUnchecked);
        if (current.isEmpty()) {
            System.out.println("Plik " + resultFile + " nie zawiera wyników (pusta tablica). Benchmark mógł się nie uruchomić.");
            return 2;
        }

        Map<String, Bench> previousByKey = baseline.orElse(List.of()).stream()
                .collect(Collectors.toMap(Bench::key, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        List<Comparison> rows = current.stream()
                .map(b -> new Comparison(b, Optional.ofNullable(previousByKey.get(b.key()))))
                .toList();

        List<String> out = new ArrayList<>();
        out.add("Plik: " + resultFile + baseline.map(x -> "  (porównanie z: " + o.baseline().get() + ")").orElse(""));
        out.add("Konfiguracja: " + current.stream().map(Bench::config).distinct().collect(Collectors.joining(" | ")));
        out.add("");
        out.addAll(table(rows, baseline.isPresent(), current.stream().anyMatch(b -> b.allocNorm().isPresent())));
        out.addAll(warnings(current, rows, baseline, previousByKey, o.maxErrorPct()));
        out.forEach(System.out::println);

        boolean regression = rows.stream().anyMatch(r -> r.verdict() == Verdict.WORSE);
        return regression ? 1 : 0;
    }

    static List<String> table(List<Comparison> rows, boolean withBaseline, boolean withAlloc) {
        List<String> header = new ArrayList<>(List.of("Benchmark", "Params", "Mode", "Score ± Error", "Units", "Err%"));
        if (withAlloc) header.add("B/op");
        if (withBaseline) header.addAll(List.of("Poprzednio", "Zmiana", "Ocena"));

        List<List<String>> body = rows.stream().map(r -> {
            Bench b = r.current();
            Metric m = b.primary();
            List<String> cells = new ArrayList<>(List.of(
                    b.shortName(), b.paramsText(), b.mode(),
                    num(m.score()) + " ± " + (Double.isFinite(m.error()) ? num(m.error()) : "?"),
                    m.unit(), pct(m.errorPct())));
            if (withAlloc) cells.add(b.allocNorm().map(a -> num(a.score())).orElse("-"));
            if (withBaseline) {
                cells.add(r.previous().map(p -> num(p.primary().score())).orElse("-"));
                cells.add(Double.isFinite(r.changePct()) ? String.format(Locale.ROOT, "%+.1f%%", r.changePct()) : "-");
                cells.add(r.verdict().label);
            }
            return cells;
        }).toList();

        return Stream.concat(
                Stream.of(row(header), row(header.stream().map(h -> "---").toList())),
                body.stream().map(JmhReport::row)).toList();
    }

    static List<String> warnings(List<Bench> current, List<Comparison> rows, Optional<List<Bench>> baseline,
                                 Map<String, Bench> previousByKey, double maxErrorPct) {
        List<String> w = new ArrayList<>();
        current.stream()
                .filter(b -> Double.isFinite(b.primary().errorPct()) && b.primary().errorPct() > maxErrorPct)
                .forEach(b -> w.add("niestabilny pomiar: %s [%s] ±%s (próg %s%%)"
                        .formatted(b.shortName(), b.paramsText(), pct(b.primary().errorPct()), num(maxErrorPct))));
        current.stream()
                .filter(b -> !Double.isFinite(b.primary().error()))
                .forEach(b -> w.add("brak przedziału błędu: %s [%s] (za mało iteracji lub forków)"
                        .formatted(b.shortName(), b.paramsText())));
        if (current.stream().anyMatch(b -> b.forks() == 0)) {
            w.add("forks=0: benchmark działał w procesie Mavena, wyniki są mało wiarygodne");
        }
        rows.stream()
                .filter(r -> r.previous().isPresent() && !r.previous().get().config().equals(r.current().config()))
                .forEach(r -> w.add("inna konfiguracja niż w porównaniu: %s (%s vs %s)"
                        .formatted(r.current().shortName(), r.current().config(), r.previous().get().config())));
        baseline.ifPresent(prev -> {
            var currentKeys = current.stream().map(Bench::key).collect(Collectors.toSet());
            previousByKey.values().stream()
                    .filter(p -> !currentKeys.contains(p.key()))
                    .forEach(p -> w.add("brak w nowych wynikach: %s [%s] %s".formatted(p.shortName(), p.paramsText(), p.mode())));
        });
        if (w.isEmpty()) return List.of();
        List<String> out = new ArrayList<>(List.of("", "Uwagi:"));
        w.forEach(s -> out.add("- " + s));
        return out;
    }

    // ---------------------------------------------------------------- wczytywanie

    static Path findLatest(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().matches("jmh-result.*\\.json"))
                    .filter(p -> !p.toString().contains("/node_modules/"))
                    .max(Comparator.comparing(p -> p.toFile().lastModified()))
                    .orElseThrow(() -> new JsonException("nie znaleziono pliku jmh-result*.json w " + dir + "; podaj ścieżkę wprost"));
        } catch (IOException e) {
            throw new JsonException("nie można przeszukać " + dir + ": " + e.getMessage());
        }
    }

    static List<Bench> loadUnchecked(Path p) {
        try {
            return load(p);
        } catch (IOException e) {
            throw new JsonException("nie można odczytać " + p + ": " + e.getMessage());
        }
    }

    static List<Bench> load(Path p) throws IOException {
        if (!Files.isRegularFile(p)) throw new JsonException("brak pliku: " + p);
        Json root = new Parser(Files.readString(p)).parseDocument();
        if (!(root instanceof JArr arr)) throw new JsonException(p + ": oczekiwano tablicy wyników JMH");
        return arr.items().stream().map(JmhReport::toBench).toList();
    }

    static Bench toBench(Json j) {
        Map<String, String> params = obj(get(j, "params")).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> text(e.getValue()), (a, b) -> a, TreeMap::new));
        Map<String, Metric> secondary = obj(get(j, "secondaryMetrics")).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> metric(e.getValue()), (a, b) -> a, TreeMap::new));
        return new Bench(
                text(get(j, "benchmark")), text(get(j, "mode")), params,
                (int) number(get(j, "threads")), (int) number(get(j, "forks")),
                (int) number(get(j, "warmupIterations")), (int) number(get(j, "measurementIterations")),
                metric(get(j, "primaryMetric")), secondary);
    }

    static Metric metric(Json j) {
        List<Json> ci = j instanceof JObj o && o.fields().get("scoreConfidence") instanceof JArr a ? a.items() : List.of();
        return new Metric(
                number(get(j, "score")), number(get(j, "scoreError")),
                ci.size() == 2 ? number(ci.get(0)) : Double.NaN,
                ci.size() == 2 ? number(ci.get(1)) : Double.NaN,
                text(get(j, "scoreUnit")));
    }

    static Json get(Json j, String key) {
        return j instanceof JObj o ? o.fields().getOrDefault(key, new JNull()) : new JNull();
    }

    static Map<String, Json> obj(Json j) {
        return j instanceof JObj o ? o.fields() : Map.of();
    }

    static String text(Json j) {
        return switch (j) {
            case JStr s -> s.value();
            case JNum n -> num(n.value());
            case JBool b -> String.valueOf(b.value());
            default -> "";
        };
    }

    /** JMH zapisuje NaN/Infinity jako tekst, np. "scoreError": "NaN". */
    static double number(Json j) {
        return switch (j) {
            case JNum n -> n.value();
            case JStr s -> {
                try {
                    yield Double.parseDouble(s.value());
                } catch (NumberFormatException e) {
                    yield Double.NaN;
                }
            }
            default -> Double.NaN;
        };
    }

    // ---------------------------------------------------------------- formatowanie

    static String row(List<String> cells) {
        return "| " + String.join(" | ", cells) + " |";
    }

    static String num(double d) {
        if (!Double.isFinite(d)) return "?";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.format(Locale.ROOT, "%.0f", d);
        double abs = Math.abs(d);
        String fmt = abs >= 100 ? "%.1f" : abs >= 1 ? "%.3f" : "%.4g";
        return String.format(Locale.ROOT, fmt, d);
    }

    static String pct(double d) {
        return Double.isFinite(d) ? String.format(Locale.ROOT, "%.1f%%", d) : "-";
    }

    // ---------------------------------------------------------------- mały parser JSON

    static final class JsonException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        JsonException(String msg) { super(msg); }
    }

    static final class Parser {
        private final String s;
        private int i;

        Parser(String s) { this.s = s; }

        Json parseDocument() {
            Json v = value();
            skipWs();
            if (i != s.length()) throw error("nadmiarowe znaki po wartości JSON");
            return v;
        }

        private Json value() {
            skipWs();
            if (i >= s.length()) throw error("nieoczekiwany koniec danych");
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> new JStr(string());
                case 't' -> literal("true", new JBool(true));
                case 'f' -> literal("false", new JBool(false));
                case 'n' -> literal("null", new JNull());
                default -> {
                    if (c == '-' || Character.isDigit(c)) yield number();
                    throw error("nieoczekiwany znak '" + c + "'");
                }
            };
        }

        private JObj object() {
            i++; // {
            Map<String, Json> fields = new LinkedHashMap<>();
            skipWs();
            if (peek() == '}') { i++; return new JObj(fields); }
            while (true) {
                skipWs();
                if (peek() != '"') throw error("oczekiwano klucza");
                String key = string();
                skipWs();
                expect(':');
                fields.put(key, value());
                skipWs();
                char c = next();
                if (c == '}') return new JObj(fields);
                if (c != ',') throw error("oczekiwano ',' lub '}'");
            }
        }

        private JArr array() {
            i++; // [
            List<Json> items = new ArrayList<>();
            skipWs();
            if (peek() == ']') { i++; return new JArr(items); }
            while (true) {
                items.add(value());
                skipWs();
                char c = next();
                if (c == ']') return new JArr(items);
                if (c != ',') throw error("oczekiwano ',' lub ']'");
            }
        }

        private String string() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return sb.toString();
                if (c != '\\') { sb.append(c); continue; }
                char e = next();
                switch (e) {
                    case '"', '\\', '/' -> sb.append(e);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw error("niepełna sekwencja \\u");
                        String hex = s.substring(i, i + 4);
                        if (!hex.matches("[0-9a-fA-F]{4}")) throw error("błędna sekwencja \\u");
                        sb.append((char) Integer.parseInt(hex, 16));
                        i += 4;
                    }
                    default -> throw error("nieznana sekwencja \\" + e);
                }
            }
        }

        private JNum number() {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            try {
                return new JNum(Double.parseDouble(s.substring(start, i)));
            } catch (NumberFormatException e) {
                throw error("niepoprawna liczba");
            }
        }

        private Json literal(String word, Json v) {
            if (!s.startsWith(word, i)) throw error("oczekiwano " + word);
            i += word.length();
            return v;
        }

        private void skipWs() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        private char peek() { return i < s.length() ? s.charAt(i) : '\0'; }
        private char next() {
            if (i >= s.length()) throw error("nieoczekiwany koniec danych");
            return s.charAt(i++);
        }
        private void expect(char c) { if (next() != c) throw error("oczekiwano '" + c + "'"); }
        private JsonException error(String msg) { return new JsonException("JSON, pozycja " + i + ": " + msg); }
    }
}
