import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Streszcza raporty Surefire/Failsafe (TEST-*.xml) do krótkiego tekstu dla agenta.
 *
 * Tylko JDK (StAX), bez zależności, uruchamiane jako plik źródłowy: java TestReport.java [opcje].
 * Pisane pod Java 25, działa od Java 21.
 *
 * Kody wyjścia: 0 = wszystko przeszło, 1 = są niezaliczone testy, 2 = brak raportów albo któregoś nie da się odczytać, 64 = błędne opcje.
 */
public class TestReport {

    static final String USAGE = """
            Użycie: test-report.sh [opcje]
              --dir KATALOG         katalog główny projektu (domyślnie: bieżący)
              --newer-than PLIK     tylko raporty nowsze niż PLIK (np. znacznik z mvn-run.sh)
              --package PREFIKS     pakiet kodu projektu do filtrowania stack trace'ów
                                    (np. com.example); można powtarzać; domyślnie: wszystko
                                    poza znanymi frameworkami
              --frames N            ile ramek śladu pokazać (domyślnie: 5)
              --msg-lines N         ile linii komunikatu pokazać (domyślnie: 12)
              --max-failures N      ile niezaliczonych testów opisać szczegółowo (domyślnie: 20)
              -h, --help            ta pomoc
            """;

    static final List<String> FRAMEWORK_PREFIXES = List.of(
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "jakarta.",
            "org.junit.", "junit.", "org.opentest4j.", "org.assertj.", "org.hamcrest.",
            "org.spockframework.", "spock.", "org.codehaus.groovy.", "groovy.", "org.apache.groovy.",
            "org.apache.maven.", "org.springframework.", "org.mockito.", "net.bytebuddy.",
            "org.testcontainers.", "kotlin.", "io.vavr.");

    static final Set<String> VALUE_OPTIONS =
            Set.of("--dir", "--newer-than", "--package", "--frames", "--msg-lines", "--max-failures");

    static final Set<String> SKIP_DIRS = Set.of(".git", ".idea", ".claude", "node_modules", "src");

    enum Kind { UNIT, IT }

    enum Outcome { PASSED, FAILED, ERROR, SKIPPED, FLAKY }

    record Options(Path dir, Optional<Path> newerThan, List<String> packages,
                   int frames, int msgLines, int maxFailures) {}

    record ReportFile(Path path, String module, Kind kind) {}

    record Problem(String type, String message, String trace) {}

    record TestCase(String module, Kind kind, String className, String name, double time,
                    Outcome outcome, Optional<Problem> problem) {
        boolean broken() { return outcome == Outcome.FAILED || outcome == Outcome.ERROR; }
        String id() { return className + " » " + name; }
    }

    record Parsed(List<TestCase> cases, List<String> warnings) {
        static Parsed merge(Parsed a, Parsed b) {
            return new Parsed(concat(a.cases, b.cases), concat(a.warnings, b.warnings));
        }
    }

    record Found(List<ReportFile> files, int skippedAsOld) {}

    public static void main(String[] args) {
        try {
            System.exit(run(parseOptions(List.of(args))));
        } catch (IllegalArgumentException e) {
            System.err.println("Błąd: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(64);
        } catch (IOException e) {
            System.err.println("Błąd wejścia/wyjścia: " + e.getMessage());
            System.exit(2);
        }
    }

    // ---------------------------------------------------------------- opcje

    static Options parseOptions(List<String> args) {
        var opts = new Options(Path.of("."), Optional.empty(), List.of(), 5, 12, 20);
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-h") || a.equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (!VALUE_OPTIONS.contains(a)) fail("nieznana opcja: " + a);
            String v = (i + 1 < args.size()) ? args.get(++i) : fail("opcja " + a + " wymaga wartości");
            opts = switch (a) {
                case "--dir" -> new Options(Path.of(v), opts.newerThan(), opts.packages(), opts.frames(), opts.msgLines(), opts.maxFailures());
                case "--newer-than" -> new Options(opts.dir(), Optional.of(Path.of(v)), opts.packages(), opts.frames(), opts.msgLines(), opts.maxFailures());
                case "--package" -> new Options(opts.dir(), opts.newerThan(), concat(opts.packages(), List.of(v)), opts.frames(), opts.msgLines(), opts.maxFailures());
                case "--frames" -> new Options(opts.dir(), opts.newerThan(), opts.packages(), positive(a, v), opts.msgLines(), opts.maxFailures());
                case "--msg-lines" -> new Options(opts.dir(), opts.newerThan(), opts.packages(), opts.frames(), positive(a, v), opts.maxFailures());
                case "--max-failures" -> new Options(opts.dir(), opts.newerThan(), opts.packages(), opts.frames(), opts.msgLines(), positive(a, v));
                default -> fail("nieznana opcja: " + a);
            };
        }
        return opts;
    }

    static int positive(String opt, String v) {
        try {
            int n = Integer.parseInt(v);
            return n > 0 ? n : fail(opt + " musi być > 0");
        } catch (NumberFormatException e) {
            return fail(opt + " wymaga liczby, podano: " + v);
        }
    }

    static <T> T fail(String msg) { throw new IllegalArgumentException(msg); }

    // ---------------------------------------------------------------- przebieg

    static int run(Options o) throws IOException {
        if (!Files.isDirectory(o.dir())) fail("katalog nie istnieje: " + o.dir());
        Found found = findReports(o);
        if (found.files().isEmpty()) {
            System.out.println("Brak raportów TEST-*.xml w target/surefire-reports ani target/failsafe-reports"
                    + (found.skippedAsOld() > 0 ? " (pominięto " + found.skippedAsOld() + " starszych niż znacznik)" : "")
                    + ". Testy się nie uruchomiły: sprawdź błędy buildu, wzorzec -Dtest lub konfigurację includes.");
            return 2;
        }
        Parsed parsed = found.files().stream()
                .map(TestReport::parse)
                .reduce(new Parsed(List.of(), List.of()), Parsed::merge);

        List<String> out = new ArrayList<>();
        out.add("Pliki raportów: %d%s".formatted(found.files().size(),
                found.skippedAsOld() > 0 ? " (pominięto " + found.skippedAsOld() + " starszych niż to uruchomienie)" : ""));
        Arrays.stream(Kind.values())
                .map(k -> Map.entry(k, parsed.cases().stream().filter(c -> c.kind() == k).toList()))
                .filter(e -> !e.getValue().isEmpty())
                .map(e -> summaryLine(e.getKey(), e.getValue()))
                .forEach(out::add);

        List<TestCase> broken = parsed.cases().stream().filter(TestCase::broken).toList();
        out.addAll(describeBroken(broken, o));
        out.addAll(describeFlaky(parsed.cases(), o));
        if (!parsed.warnings().isEmpty()) {
            out.add("");
            out.add("== Ostrzeżenia ==");
            parsed.warnings().forEach(w -> out.add("- " + w));
        }
        out.forEach(System.out::println);
        // nieczytelny raport to wynik niepełny, więc nie wolno zgłosić sukcesu
        return !broken.isEmpty() ? 1 : parsed.warnings().isEmpty() ? 0 : 2;
    }

    static String summaryLine(Kind kind, List<TestCase> cases) {
        Map<Outcome, Long> n = cases.stream().collect(Collectors.groupingBy(
                TestCase::outcome, () -> new EnumMap<>(Outcome.class), Collectors.counting()));
        Function<Outcome, Long> get = oc -> n.getOrDefault(oc, 0L);
        long modules = cases.stream().map(TestCase::module).distinct().count();
        double seconds = cases.stream().mapToDouble(TestCase::time).sum();
        return String.format(Locale.ROOT,
                "%-4s run=%d passed=%d failed=%d errors=%d skipped=%d flaky=%d  (moduły: %d, czas testów: %.1fs)",
                kind, cases.size(), get.apply(Outcome.PASSED), get.apply(Outcome.FAILED), get.apply(Outcome.ERROR),
                get.apply(Outcome.SKIPPED), get.apply(Outcome.FLAKY), modules, seconds);
    }

    // ---------------------------------------------------------------- wyszukiwanie raportów

    static Found findReports(Options o) throws IOException {
        Path root = o.dir().toAbsolutePath().normalize();
        Optional<FileTime> threshold = o.newerThan().map(TestReport::mtime);
        List<ReportFile> all = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                return !d.equals(root) && SKIP_DIRS.contains(d.getFileName().toString())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                toReportFile(root, f).ifPresent(all::add);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        List<ReportFile> fresh = all.stream()
                .filter(rf -> threshold.map(t -> mtime(rf.path()).compareTo(t) >= 0).orElse(true))
                .sorted(Comparator.comparing(ReportFile::path))
                .toList();
        return new Found(fresh, all.size() - fresh.size());
    }

    static Optional<ReportFile> toReportFile(Path root, Path f) {
        String name = f.getFileName().toString();
        Path parent = f.getParent();
        if (!name.startsWith("TEST-") || !name.endsWith(".xml") || parent == null || parent.getParent() == null
                || !parent.getParent().getFileName().toString().equals("target")) {
            return Optional.empty();
        }
        Optional<Kind> kind = switch (parent.getFileName().toString()) {
            case "surefire-reports" -> Optional.of(Kind.UNIT);
            case "failsafe-reports" -> Optional.of(Kind.IT);
            default -> Optional.empty();
        };
        Path moduleDir = root.relativize(parent.getParent().getParent());
        String module = moduleDir.toString().isEmpty() ? "." : moduleDir.toString();
        return kind.map(k -> new ReportFile(f, module, k));
    }

    static FileTime mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p);
        } catch (IOException e) {
            return fail("nie można odczytać pliku: " + p);
        }
    }

    // ---------------------------------------------------------------- parsowanie XML (StAX)

    /**
     * Dla feature'a Spocka z where: Surefire zapisuje iteracje, a tuż po nich zaliczony wpis o nazwie samego
     * feature'a ("nazwa" po "nazwa [x: 1, #0]" albo szablon "kod #code" po "kod a"). Taki wpis nie jest testem.
     * Niezaliczony zostaje, bo niesie błąd spoza iteracji.
     */
    static List<TestCase> withoutFeatureSummaries(List<TestCase> cases) {
        List<TestCase> out = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            TestCase c = cases.get(i);
            boolean summary = i > 0 && c.outcome() == Outcome.PASSED && isIterationOf(cases.get(i - 1), c);
            if (!summary) out.add(c);
        }
        return List.copyOf(out);
    }

    static boolean isIterationOf(TestCase iteration, TestCase feature) {
        if (!iteration.className().equals(feature.className())) return false;
        String name = feature.name();
        if (iteration.name().startsWith(name + " [") && iteration.name().matches("(?s).*#\\d+\\]")) return true;
        String[] parts = name.split("#[A-Za-z_]\\w*(?:\\.\\w+(?:\\(\\))?)*", -1);
        return parts.length > 1 && iteration.name().matches(
                Arrays.stream(parts).map(s -> s.isEmpty() ? "" : Pattern.quote(s)).collect(Collectors.joining(".*")));
    }

    static Parsed parse(ReportFile rf) {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (InputStream in = Files.newInputStream(rf.path())) {
            XMLStreamReader r = factory.createXMLStreamReader(in);
            List<TestCase> cases = new ArrayList<>();
            while (r.hasNext()) {
                if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("testcase")) {
                    cases.add(readTestCase(r, rf));
                }
            }
            return new Parsed(withoutFeatureSummaries(cases), List.of());
        } catch (IOException | XMLStreamException e) {
            return new Parsed(List.of(), List.of("nie udało się odczytać " + rf.path() + ": " + firstLine(e.getMessage())
                    + " (raport mógł zostać przerwany w trakcie zapisu)"));
        }
    }

    /** Czyta element testcase; kursor stoi na jego START_ELEMENT, po wyjściu na END_ELEMENT. */
    static TestCase readTestCase(XMLStreamReader r, ReportFile rf) throws XMLStreamException {
        String className = Optional.ofNullable(r.getAttributeValue(null, "classname")).orElse("?");
        String name = Optional.ofNullable(r.getAttributeValue(null, "name")).orElse("?");
        double time = parseTime(r.getAttributeValue(null, "time"));
        Map<String, Problem> children = new HashMap<>();
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                String el = r.getLocalName();
                Problem p = readProblem(r, el);
                children.putIfAbsent(el, p);
            } else if (ev == XMLStreamConstants.END_ELEMENT && r.getLocalName().equals("testcase")) {
                break;
            }
        }
        Outcome outcome = children.containsKey("failure") ? Outcome.FAILED
                : children.containsKey("error") ? Outcome.ERROR
                : children.containsKey("skipped") ? Outcome.SKIPPED
                : children.containsKey("flakyFailure") || children.containsKey("flakyError") ? Outcome.FLAKY
                : Outcome.PASSED;
        Optional<Problem> problem = Stream.of("failure", "error", "flakyFailure", "flakyError", "skipped")
                .map(children::get)
                .filter(p -> p != null)
                .findFirst();
        return new TestCase(rf.module(), rf.kind(), className, name, time, outcome, problem);
    }

    /**
     * Czyta element z problemem (failure, error, skipped, flaky*, rerun*, system-out...).
     * Zbiera tekst bezpośredni i z elementu stackTrace; pomija system-out/system-err.
     */
    static Problem readProblem(XMLStreamReader r, String element) throws XMLStreamException {
        String type = Optional.ofNullable(r.getAttributeValue(null, "type")).orElse("");
        String message = Optional.ofNullable(r.getAttributeValue(null, "message")).orElse("");
        StringBuilder text = new StringBuilder();
        int depth = 0;
        boolean collect = true;
        while (r.hasNext()) {
            int ev = r.next();
            switch (ev) {
                case XMLStreamConstants.START_ELEMENT -> {
                    depth++;
                    collect = r.getLocalName().equals("stackTrace");
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    if (depth == 0) return new Problem(type, message, text.toString());
                    depth--;
                    collect = depth == 0;
                }
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
                    if (collect) text.append(r.getText());
                }
                default -> { }
            }
        }
        return new Problem(type, message, text.toString());
    }

    static double parseTime(String s) {
        try {
            return s == null ? 0 : Double.parseDouble(s.replace(",", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- opis niezaliczonych

    static List<String> describeBroken(List<TestCase> broken, Options o) {
        if (broken.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();

        // wspólne przyczyny: ten sam typ wyjątku i pierwsza linia komunikatu albo ta sama przyczyna źródłowa
        Map<String, List<TestCase>> groups = broken.stream().collect(Collectors.groupingBy(
                TestReport::causeKey, LinkedHashMap::new, Collectors.toList()));
        List<Map.Entry<String, List<TestCase>>> shared = groups.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .toList();
        if (!shared.isEmpty()) {
            out.add("");
            out.add("== Wspólne przyczyny ==");
            shared.forEach(e -> {
                out.add("- %d× %s".formatted(e.getValue().size(), e.getKey()));
                e.getValue().stream().limit(5).forEach(t -> out.add("    " + t.module() + " · " + t.id()));
                if (e.getValue().size() > 5) out.add("    … i " + (e.getValue().size() - 5) + " więcej");
            });
        }

        out.add("");
        out.add("== Niezaliczone (%d) ==".formatted(broken.size()));
        Map<String, Integer> firstNumberByCause = new HashMap<>();
        List<TestCase> shown = broken.stream().limit(o.maxFailures()).toList();
        for (int i = 0; i < shown.size(); i++) {
            TestCase t = shown.get(i);
            int no = i + 1;
            out.add("%d. [%s] [%s] %s · %s".formatted(no, t.outcome(), t.kind(), t.module(), t.id()));
            Integer first = firstNumberByCause.putIfAbsent(causeKey(t), no);
            if (first != null) {
                out.add("   (ta sama przyczyna co #" + first + ")");
                continue;
            }
            t.problem().ifPresent(p -> out.addAll(describeProblem(p, o)));
        }
        if (broken.size() > shown.size()) {
            out.add("… pominięto %d kolejnych (zwiększ --max-failures)".formatted(broken.size() - shown.size()));
        }
        return out;
    }

    static List<String> describeProblem(Problem p, Options o) {
        List<String> out = new ArrayList<>();
        if (!p.type().isBlank()) out.add("   Typ: " + p.type());
        List<String> msg = messageLines(p);
        if (!msg.isEmpty()) {
            out.add("   Komunikat:");
            msg.stream().limit(o.msgLines()).map(l -> "     " + clip(l, 220)).forEach(out::add);
            if (msg.size() > o.msgLines()) out.add("     … (" + (msg.size() - o.msgLines()) + " linii więcej)");
        }
        rootCause(p.trace()).ifPresent(c -> out.add("   Przyczyna źródłowa: " + clip(c, 300)));
        List<String> frames = frames(p.trace());
        List<String> project = frames.stream().filter(f -> isProjectFrame(f, o.packages())).distinct().toList();
        if (!project.isEmpty()) {
            out.add("   Ślad (kod projektu):");
            project.stream().limit(o.frames()).map(f -> "     at " + f).forEach(out::add);
        } else if (!frames.isEmpty()) {
            out.add("   Ślad (brak ramek kodu projektu, pierwsze ramki):");
            frames.stream().limit(o.frames()).map(f -> "     at " + f).forEach(out::add);
        }
        return out;
    }

    static List<String> describeFlaky(List<TestCase> cases, Options o) {
        List<TestCase> flaky = cases.stream().filter(c -> c.outcome() == Outcome.FLAKY).toList();
        if (flaky.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        out.add("");
        out.add("== Niestabilne (przeszły dopiero po ponowieniu) ==");
        flaky.forEach(t -> out.add("- [%s] %s · %s: %s".formatted(t.kind(), t.module(), t.id(),
                t.problem().map(p -> clip(messageLines(p).stream().findFirst().orElse(p.type()), 160)).orElse(""))));
        return out;
    }

    static String causeKey(TestCase t) {
        return t.problem()
                .map(p -> rootCause(p.trace()).orElseGet(() ->
                        (p.type().isBlank() ? "" : p.type() + ": ") + messageLines(p).stream().findFirst().orElse("")))
                .map(s -> clip(s, 200))
                .orElse("(brak szczegółów)");
    }

    /** Komunikat z atrybutu message, a gdy go brak, z początku śladu (linie przed pierwszym "at"). */
    static List<String> messageLines(Problem p) {
        String source = !p.message().isBlank() ? p.message()
                : p.trace().lines().takeWhile(l -> !l.strip().startsWith("at ")).collect(Collectors.joining("\n"));
        List<String> lines = source.lines().map(String::stripTrailing).toList();
        int from = 0;
        while (from < lines.size() && lines.get(from).isBlank()) from++;
        int to = lines.size();
        while (to > from && lines.get(to - 1).isBlank()) to--;
        return lines.subList(from, to);
    }

    static Optional<String> rootCause(String trace) {
        return trace.lines()
                .map(String::strip)
                .filter(l -> l.startsWith("Caused by:"))
                .reduce((a, b) -> b);
    }

    static List<String> frames(String trace) {
        return trace.lines()
                .map(String::strip)
                .filter(l -> l.startsWith("at "))
                .map(l -> l.substring(3))
                .toList();
    }

    static boolean isProjectFrame(String frame, List<String> packages) {
        String cls = frameClass(frame);
        return packages.isEmpty()
                ? FRAMEWORK_PREFIXES.stream().noneMatch(cls::startsWith) && !cls.startsWith("worker.org.gradle")
                : packages.stream().anyMatch(cls::startsWith);
    }

    /** "java.base/java.util.Foo.bar(Foo.java:1)" -> "java.util.Foo.bar" */
    static String frameClass(String frame) {
        int paren = frame.indexOf('(');
        String head = paren >= 0 ? frame.substring(0, paren) : frame;
        int slash = head.lastIndexOf('/');
        return slash >= 0 ? head.substring(slash + 1) : head;
    }

    // ---------------------------------------------------------------- pomocnicze

    static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

    static <T> List<T> concat(List<T> a, List<T> b) {
        return Stream.concat(a.stream(), b.stream()).toList();
    }
}
