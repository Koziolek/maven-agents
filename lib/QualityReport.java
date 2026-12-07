import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/**
 * Streszcza wyniki narzędzi jakości kodu z projektu Maven:
 * raporty XML (checkstyle, PMD, CPD, SpotBugs, CodeNarc) i log Mavena (formatter, impsort, Spotless,
 * ostrzeżenia i błędy javac, przerwane cele).
 *
 * Tylko JDK (DOM + regex), bez zależności: java QualityReport.java [opcje]. Pisane pod Java 25, działa od Java 21.
 * Kody wyjścia: 0 = brak uwag, 1 = są uwagi, 2 = brak raportów i informacji w logu, 64 = błędne opcje.
 */
public class QualityReport {

    static final String USAGE = """
            Użycie: quality-report.sh [opcje]
              --dir KATALOG          katalog główny projektu (domyślnie: bieżący)
              --newer-than PLIK      tylko raporty nowsze niż PLIK (znacznik z quality-run.sh)
              --log PLIK             log Mavena do przeanalizowania (formatter, impsort, Spotless, javac)
              --files PLIK           tylko uwagi dla plików z listy (jedna ścieżka w linii, np. z git status)
              --module MODUŁ         tylko uwagi z modułu (katalog albo artifactId); można powtarzać
              --tool NAZWA           tylko to narzędzie; można powtarzać
              --min-severity S       INFO | WARNING | ERROR (domyślnie: INFO)
              --max-files N          ile plików opisać szczegółowo (domyślnie: 25)
              --max-per-file N       ile uwag na plik (domyślnie: 10)
              -h, --help
            """;

    enum Severity { INFO, WARNING, ERROR }

    record Finding(String tool, String module, String file, int line, Severity severity, String rule, String message) {}

    record Options(Path dir, Optional<Path> newerThan, Optional<Path> log, Optional<Path> files, List<String> modules,
                   List<String> tools, Severity minSeverity, int maxFiles, int maxPerFile) {}

    record Report(Path path, String module, String tool) {}

    record Collected(List<Finding> findings, List<String> toolErrors, List<String> notes, Map<String, Integer> reportsByTool) {
        static Collected empty() { return new Collected(List.of(), List.of(), List.of(), Map.of()); }
        Collected plus(Collected o) {
            Map<String, Integer> merged = new LinkedHashMap<>(reportsByTool);
            o.reportsByTool.forEach((k, v) -> merged.merge(k, v, Integer::sum));
            return new Collected(concat(findings, o.findings), concat(toolErrors, o.toolErrors), concat(notes, o.notes), merged);
        }
    }

    static final Map<String, String> REPORT_FILES = Map.of(
            "checkstyle-result.xml", "checkstyle",
            "pmd.xml", "pmd",
            "cpd.xml", "cpd",
            "spotbugsXml.xml", "spotbugs",
            "CodeNarc.xml", "codenarc",
            "CodeNarcXmlReport.xml", "codenarc");

    static final Set<String> SKIP_DIRS = Set.of(".git", ".idea", ".claude", "node_modules", "src");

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
        Set<String> known = Set.of("--dir", "--newer-than", "--log", "--files", "--module", "--tool",
                "--min-severity", "--max-files", "--max-per-file");
        var o = new Options(Path.of("."), Optional.empty(), Optional.empty(), Optional.empty(), List.of(), List.of(),
                Severity.INFO, 25, 10);
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-h") || a.equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (!known.contains(a)) fail("nieznana opcja: " + a);
            String v = (i + 1 < args.size()) ? args.get(++i) : fail("opcja " + a + " wymaga wartości");
            o = switch (a) {
                case "--dir" -> new Options(Path.of(v), o.newerThan(), o.log(), o.files(), o.modules(), o.tools(), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--newer-than" -> new Options(o.dir(), Optional.of(Path.of(v)), o.log(), o.files(), o.modules(), o.tools(), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--log" -> new Options(o.dir(), o.newerThan(), Optional.of(Path.of(v)), o.files(), o.modules(), o.tools(), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--files" -> new Options(o.dir(), o.newerThan(), o.log(), Optional.of(Path.of(v)), o.modules(), o.tools(), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--module" -> new Options(o.dir(), o.newerThan(), o.log(), o.files(), concat(o.modules(), List.of(v)), o.tools(), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--tool" -> new Options(o.dir(), o.newerThan(), o.log(), o.files(), o.modules(), concat(o.tools(), List.of(v)), o.minSeverity(), o.maxFiles(), o.maxPerFile());
                case "--min-severity" -> new Options(o.dir(), o.newerThan(), o.log(), o.files(), o.modules(), o.tools(), severity(v), o.maxFiles(), o.maxPerFile());
                case "--max-files" -> new Options(o.dir(), o.newerThan(), o.log(), o.files(), o.modules(), o.tools(), o.minSeverity(), positive(a, v), o.maxPerFile());
                case "--max-per-file" -> new Options(o.dir(), o.newerThan(), o.log(), o.files(), o.modules(), o.tools(), o.minSeverity(), o.maxFiles(), positive(a, v));
                default -> fail("nieznana opcja: " + a);
            };
        }
        return o;
    }

    static Severity severity(String v) {
        try {
            return Severity.valueOf(v.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fail("--min-severity: INFO, WARNING albo ERROR, podano: " + v);
        }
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
        Path root = o.dir().toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) fail("katalog nie istnieje: " + root);

        Collected all = findReports(root, o.newerThan()).stream()
                .map(r -> parseReport(root, r))
                .reduce(Collected.empty(), Collected::plus)
                .plus(o.log().map(l -> parseLog(root, l)).orElse(Collected.empty()));

        if (all.reportsByTool().isEmpty() && all.findings().isEmpty() && all.toolErrors().isEmpty()) {
            System.out.println("Brak raportów narzędzi jakości (checkstyle-result.xml, pmd.xml, cpd.xml, spotbugsXml.xml,"
                    + " CodeNarc.xml) i brak uwag w logu. Narzędzia się nie uruchomiły albo nie są skonfigurowane.");
            return 2;
        }

        List<String> changed = o.files().map(QualityReport::readLines).orElse(List.of());
        List<Finding> findings = all.findings().stream()
                .distinct()
                .filter(f -> f.severity().compareTo(o.minSeverity()) >= 0)
                .filter(f -> o.tools().isEmpty() || o.tools().contains(f.tool()))
                .filter(f -> o.modules().isEmpty() || o.modules().stream().anyMatch(m -> sameModule(f.module(), m)))
                .filter(f -> o.files().isEmpty() || changed.stream().anyMatch(c -> samePath(f.file(), c)))
                .toList();

        List<String> out = new ArrayList<>();
        out.add("Raporty: " + (all.reportsByTool().isEmpty() ? "brak plików XML (tylko log)"
                : all.reportsByTool().entrySet().stream().map(e -> e.getKey() + " (" + e.getValue() + ")")
                .collect(Collectors.joining(", "))));
        List<String> filters = new ArrayList<>();
        if (o.files().isPresent()) filters.add("pliki z listy (" + changed.size() + ")");
        if (!o.modules().isEmpty()) filters.add("moduły " + o.modules());
        if (!o.tools().isEmpty()) filters.add("narzędzia " + o.tools());
        if (o.minSeverity() != Severity.INFO) filters.add("od " + o.minSeverity());
        if (!filters.isEmpty()) {
            out.add("Filtr: %s; pokazano %d z %d uwag".formatted(String.join(", ", filters), findings.size(), all.findings().stream().distinct().count()));
        }
        out.addAll(summary(findings));
        out.addAll(topRules(findings));
        out.addAll(byFile(findings, o));
        if (!all.toolErrors().isEmpty()) {
            out.add("");
            out.add("== Błędy narzędzi ==");
            all.toolErrors().stream().distinct().forEach(e -> out.add("- " + e));
        }
        if (!all.notes().isEmpty()) {
            out.add("");
            out.add("== Uwagi ==");
            all.notes().stream().distinct().forEach(n -> out.add("- " + n));
        }
        out.forEach(System.out::println);
        return findings.isEmpty() && all.toolErrors().isEmpty() ? 0 : 1;
    }

    static List<String> summary(List<Finding> findings) {
        List<String> out = new ArrayList<>(List.of(""));
        if (findings.isEmpty()) {
            out.add("Brak uwag.");
            return out;
        }
        out.add("== Podsumowanie (uwagi: %d, pliki: %d) ==".formatted(findings.size(),
                findings.stream().map(Finding::file).distinct().count()));
        out.add("| Narzędzie | ERROR | WARNING | INFO |");
        out.add("| --- | --- | --- | --- |");
        findings.stream().collect(Collectors.groupingBy(Finding::tool, LinkedHashMap::new,
                        Collectors.groupingBy(Finding::severity, () -> new EnumMap<>(Severity.class), Collectors.counting())))
                .forEach((tool, counts) -> out.add("| %s | %d | %d | %d |".formatted(tool,
                        counts.getOrDefault(Severity.ERROR, 0L), counts.getOrDefault(Severity.WARNING, 0L),
                        counts.getOrDefault(Severity.INFO, 0L))));
        return out;
    }

    static List<String> topRules(List<Finding> findings) {
        if (findings.size() < 5) return List.of();
        List<String> out = new ArrayList<>(List.of("", "== Najczęstsze reguły =="));
        findings.stream().collect(Collectors.groupingBy(f -> f.tool() + "/" + f.rule(), Collectors.counting()))
                .entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(8)
                .forEach(e -> out.add("- %d× %s".formatted(e.getValue(), e.getKey())));
        return out.size() > 2 ? out : List.of();
    }

    static List<String> byFile(List<Finding> findings, Options o) {
        if (findings.isEmpty()) return List.of();
        Map<String, List<Finding>> files = findings.stream().collect(Collectors.groupingBy(Finding::file));
        List<Map.Entry<String, List<Finding>>> ordered = files.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, List<Finding>>, Severity>comparing(
                                e -> e.getValue().stream().map(Finding::severity).max(Comparator.naturalOrder()).orElseThrow())
                        .reversed()
                        .thenComparing(e -> -e.getValue().size())
                        .thenComparing(Map.Entry::getKey))
                .toList();
        List<String> out = new ArrayList<>(List.of("", "== Uwagi wg plików =="));
        ordered.stream().limit(o.maxFiles()).forEach(e -> {
            out.add("%s (%d)".formatted(e.getKey(), e.getValue().size()));
            e.getValue().stream()
                    .sorted(Comparator.comparing(Finding::severity).reversed().thenComparingInt(Finding::line))
                    .limit(o.maxPerFile())
                    .forEach(f -> out.add("  %s %s %s/%s: %s".formatted(f.line() > 0 ? String.valueOf(f.line()) : "-",
                            f.severity(), f.tool(), f.rule(), clip(f.message(), 200))));
            if (e.getValue().size() > o.maxPerFile()) {
                out.add("  … i " + (e.getValue().size() - o.maxPerFile()) + " więcej w tym pliku");
            }
        });
        if (ordered.size() > o.maxFiles()) {
            out.add("… pominięto %d plików (zwiększ --max-files albo zawęź filtrem)".formatted(ordered.size() - o.maxFiles()));
        }
        return out;
    }

    // ---------------------------------------------------------------- raporty XML

    static List<Report> findReports(Path root, Optional<Path> newerThan) throws IOException {
        Optional<FileTime> threshold = newerThan.map(QualityReport::mtime);
        List<Report> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                return !d.equals(root) && SKIP_DIRS.contains(d.getFileName().toString())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                String tool = REPORT_FILES.get(f.getFileName().toString());
                Path parent = f.getParent();
                if (tool != null && parent != null && parent.getFileName().toString().equals("target")
                        && threshold.map(t -> mtime(f).compareTo(t) >= 0).orElse(true)) {
                    Path moduleDir = root.relativize(parent.getParent());
                    out.add(new Report(f, moduleDir.toString().isEmpty() ? "." : moduleDir.toString(), tool));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(Comparator.comparing(Report::path));
        return out;
    }

    static Collected parseReport(Path root, Report r) {
        try {
            var f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element doc = f.newDocumentBuilder().parse(r.path().toFile()).getDocumentElement();
            List<Finding> findings = switch (r.tool()) {
                case "checkstyle" -> checkstyle(root, r, doc);
                case "pmd" -> pmd(root, r, doc);
                case "cpd" -> cpd(root, r, doc);
                case "spotbugs" -> spotbugs(root, r, doc);
                case "codenarc" -> codenarc(root, r, doc);
                default -> List.of();
            };
            // błędy przetwarzania PMD (np. nieparsowalny plik) dotyczą konkretnych plików, więc są uwagami ERROR
            List<Finding> pmdErrors = r.tool().equals("pmd")
                    ? descendants(doc, "error").stream().map(e -> {
                        String path = rel(root, e.getAttribute("filename"));
                        return new Finding("pmd", moduleOf(path, r.module()), path, 0, Severity.ERROR, "ProcessingError",
                                e.getAttribute("msg"));
                    }).toList()
                    : List.of();
            return new Collected(concat(findings, pmdErrors), List.of(), List.of(), Map.of(r.tool(), 1));
        } catch (Exception e) {
            return new Collected(List.of(), List.of(), List.of("nie udało się odczytać " + root.relativize(r.path()) + ": "
                    + firstLine(e.getMessage())), Map.of());
        }
    }

    static List<Finding> checkstyle(Path root, Report r, Element doc) {
        return children(doc, "file").stream().flatMap(file -> {
            String path = rel(root, file.getAttribute("name"));
            return children(file, "error").stream().map(e -> new Finding("checkstyle", moduleOf(path, r.module()), path,
                    intAttr(e, "line"), switch (e.getAttribute("severity")) {
                        case "error" -> Severity.ERROR;
                        case "warning" -> Severity.WARNING;
                        default -> Severity.INFO;
                    }, shortRule(e.getAttribute("source")), e.getAttribute("message")));
        }).toList();
    }

    static List<Finding> pmd(Path root, Report r, Element doc) {
        return children(doc, "file").stream().flatMap(file -> {
            String path = rel(root, file.getAttribute("name"));
            return children(file, "violation").stream().map(v -> new Finding("pmd", moduleOf(path, r.module()), path,
                    intAttr(v, "beginline"), priority(intAttr(v, "priority"), 2, 3), v.getAttribute("rule"),
                    v.getTextContent().strip()));
        }).toList();
    }

    static List<Finding> cpd(Path root, Report r, Element doc) {
        return children(doc, "duplication").stream().flatMap(d -> {
            List<Element> files = children(d, "file");
            String others = files.stream().map(f -> rel(root, f.getAttribute("path")) + ":" + f.getAttribute("line"))
                    .collect(Collectors.joining(", "));
            return files.stream().limit(1).map(f -> {
                String path = rel(root, f.getAttribute("path"));
                return new Finding("cpd", moduleOf(path, r.module()), path, intAttr(f, "line"), Severity.WARNING,
                        "Duplication", "zduplikowane %s linii (%s tokenów): %s".formatted(d.getAttribute("lines"),
                        d.getAttribute("tokens"), others));
            });
        }).toList();
    }

    static List<Finding> spotbugs(Path root, Report r, Element doc) {
        return children(doc, "BugInstance").stream().map(b -> {
            Optional<Element> line = child(b, "SourceLine");
            String path = line.map(l -> l.getAttribute("sourcepath")).filter(s -> !s.isEmpty())
                    .orElseGet(() -> child(b, "Class").map(c -> c.getAttribute("classname").replace('.', '/') + ".java").orElse("?"));
            String message = child(b, "LongMessage").or(() -> child(b, "ShortMessage"))
                    .map(e -> e.getTextContent().strip()).orElse(b.getAttribute("type"));
            return new Finding("spotbugs", r.module(), resolve(root, r.module(), path),
                    line.map(l -> intAttr(l, "start")).orElse(0), priority(intAttr(b, "priority"), 1, 2),
                    b.getAttribute("type") + (b.getAttribute("category").isEmpty() ? "" : " [" + b.getAttribute("category") + "]"),
                    message);
        }).toList();
    }

    static List<Finding> codenarc(Path root, Report r, Element doc) {
        return descendants(doc, "Package").stream().flatMap(pkg -> {
            String dir = pkg.getAttribute("path");
            return children(pkg, "File").stream().flatMap(file -> {
                String path = resolve(root, r.module(), (dir.isEmpty() ? "" : dir + "/") + file.getAttribute("name"));
                return children(file, "Violation").stream().map(v -> new Finding("codenarc", r.module(), path,
                        intAttr(v, "lineNumber"), priority(intAttr(v, "priority"), 1, 2), v.getAttribute("ruleName"),
                        child(v, "Message").map(m -> m.getTextContent().strip()).orElse(v.getAttribute("ruleName"))));
            });
        }).toList();
    }

    /** Priorytet liczbowy (1 = najwyższy) na poziom: do errorMax ERROR, do warningMax WARNING, wyżej INFO. */
    static Severity priority(int p, int errorMax, int warningMax) {
        return p <= 0 ? Severity.WARNING : p <= errorMax ? Severity.ERROR : p <= warningMax ? Severity.WARNING : Severity.INFO;
    }

    // ---------------------------------------------------------------- log Mavena

    static final Pattern UNFORMATTED = Pattern.compile("^\\[QUALITY\\] UNFORMATTED (\\S+) (.+)$");
    static final Pattern FORMATTER = Pattern.compile("File '([^']+)' has not been previously formatted");
    static final Pattern IMPSORT = Pattern.compile("(?i)imports?\\b.*\\bnot sorted.*?(\\S+\\.(?:java|groovy))");
    static final Pattern SPOTLESS_HEADER = Pattern.compile("The following files had format violations");
    static final Pattern SPOTLESS_FILE = Pattern.compile("^\\[ERROR\\] {4,5}(\\S+\\.\\w+)\\s*$");
    static final Pattern PROJECT = Pattern.compile("on project ([^:\\s]+):");
    // linie Checkstyle z konsoli wyglądają podobnie ("... (kategoria) Reguła: komunikat"); są już w raporcie XML
    static final Pattern JAVAC = Pattern.compile("^\\[(WARNING|ERROR)\\] (\\S+\\.(?:java|groovy)):\\[(\\d+),(\\d+)\\] (?!\\([a-z]+\\) \\w+: )(.+)$");
    static final Pattern FAILED_GOAL = Pattern.compile("^\\[ERROR\\] Failed to execute goal (\\S+) (?:\\([^)]*\\) )?on project ([^:]+): (.+)$");

    static Collected parseLog(Path root, Path log) {
        List<String> lines = readLines(log);
        List<Finding> findings = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        boolean inSpotless = false;
        String spotlessModule = ".";
        for (String line : lines) {
            Matcher m;
            if ((m = UNFORMATTED.matcher(line)).find()) {
                // wynik formatowania kopii projektu przez quality-run.sh: pełna lista plików
                findings.add(formatFinding(m.group(1), m.group(2)));
            } else if ((m = FORMATTER.matcher(line)).find()) {
                findings.add(formatFinding("formatter", rel(root, m.group(1))));
            } else if ((m = IMPSORT.matcher(line)).find()) {
                findings.add(formatFinding("impsort", rel(root, m.group(1))));
            } else if (SPOTLESS_HEADER.matcher(line).find()) {
                inSpotless = true;
                Matcher pm = PROJECT.matcher(line);
                spotlessModule = pm.find() ? pm.group(1) : ".";
            } else if (inSpotless && (m = SPOTLESS_FILE.matcher(line)).find()) {
                String p = resolve(root, spotlessModule, m.group(1));
                findings.add(new Finding("spotless", moduleOf(p, spotlessModule), p, 0, Severity.WARNING, "format",
                        "plik nie jest sformatowany"));
            } else if ((m = JAVAC.matcher(line)).find()) {
                String p = rel(root, m.group(2));
                findings.add(new Finding("javac", moduleOf(p, "."), p, Integer.parseInt(m.group(3)),
                        m.group(1).equals("ERROR") ? Severity.ERROR : Severity.WARNING, "compiler", m.group(5)));
            } else if ((m = FAILED_GOAL.matcher(line)).find()) {
                String goal = m.group(1).replaceAll("^.*:(.+?):[^:]+:([^:]+)$", "$1:$2");
                if (!expectedFailure(m.group(3))) errors.add("%s w module %s: %s".formatted(goal, m.group(2), clip(m.group(3), 250)));
            }
            if (inSpotless && !line.startsWith("[ERROR]    ") && !SPOTLESS_HEADER.matcher(line).find()) inSpotless = false;
        }
        return new Collected(List.copyOf(findings), List.copyOf(errors), List.of(), Map.of());
    }

    static Finding formatFinding(String tool, String path) {
        boolean imports = tool.equals("impsort");
        return new Finding(tool, moduleOf(path, "."), path, 0, Severity.WARNING, imports ? "imports" : "format",
                imports ? "importy nieposortowane" : "plik nie jest sformatowany");
    }

    /** Przerwania, które wynikają z samych uwag (są już w raporcie), a nie z awarii narzędzia. */
    static boolean expectedFailure(String msg) {
        return Stream.of("violation", "has not been previously formatted", "not sorted", "format violations",
                        "BugInstance", "bugs found", "Compilation failure", "PMD Failure", "CPD Failure")
                .anyMatch(s -> msg.toLowerCase(Locale.ROOT).contains(s.toLowerCase(Locale.ROOT)));
    }

    // ---------------------------------------------------------------- ścieżki

    static String rel(Path root, String path) {
        if (path == null || path.isEmpty()) return "?";
        Path p = Path.of(path);
        return p.isAbsolute() && p.normalize().startsWith(root) ? root.relativize(p.normalize()).toString() : path;
    }

    /** Moduł z ścieżki względnej "modul/src/...": część przed "/src/"; w przeciwnym razie moduł raportu. */
    static String moduleOf(String relPath, String fallback) {
        int i = relPath.indexOf("/src/");
        return relPath.startsWith("src/") ? "." : i > 0 ? relPath.substring(0, i) : fallback;
    }

    static final List<String> SOURCE_ROOTS = List.of("", "src/main/java/", "src/test/java/", "src/main/groovy/",
            "src/test/groovy/", "src/main/kotlin/", "src/test/kotlin/");

    /**
     * Ścieżkę względną do katalogu źródeł (SpotBugs, CodeNarc) albo do modułu (Spotless) zamienia na ścieżkę
     * względem katalogu projektu, szukając pliku w typowych katalogach źródeł. Gdy pliku nie ma, zwraca "moduł: ścieżka".
     */
    static String resolve(Path root, String module, String path) {
        Path base = module.equals(".") ? root : root.resolve(module);
        return SOURCE_ROOTS.stream()
                .map(r -> base.resolve(r + path))
                .filter(Files::isRegularFile)
                .findFirst()
                .map(p -> root.relativize(p.normalize()).toString())
                .orElse(module.equals(".") ? path : module + ": " + path);
    }

    static boolean sameModule(String module, String wanted) {
        String w = wanted.startsWith(":") ? wanted.substring(1) : wanted;
        return module.equals(w) || module.endsWith("/" + w);
    }

    static boolean samePath(String findingPath, String changed) {
        String f = findingPath.contains(": ") ? findingPath.substring(findingPath.indexOf(": ") + 2) : findingPath;
        String c = changed.strip();
        return !c.isEmpty() && (c.endsWith(f) || f.endsWith(c) || c.endsWith("/" + f));
    }

    // ---------------------------------------------------------------- pomocnicze

    static List<String> readLines(Path p) {
        try {
            return Files.readAllLines(p);
        } catch (IOException e) {
            return fail("nie można odczytać " + p);
        }
    }

    static FileTime mtime(Path p) {
        try {
            return Files.getLastModifiedTime(p);
        } catch (IOException e) {
            return fail("nie można odczytać pliku: " + p);
        }
    }

    static List<Element> children(Element el) {
        var nodes = el.getChildNodes();
        return IntStream.range(0, nodes.getLength()).mapToObj(nodes::item)
                .filter(n -> n instanceof Element).map(n -> (Element) n).toList();
    }

    static List<Element> children(Element el, String name) {
        return children(el).stream().filter(c -> c.getTagName().equals(name)).toList();
    }

    static Optional<Element> child(Element el, String name) {
        return children(el, name).stream().findFirst();
    }

    static List<Element> descendants(Element el, String name) {
        var nodes = el.getElementsByTagName(name);
        return IntStream.range(0, nodes.getLength()).mapToObj(i -> (Element) nodes.item(i)).toList();
    }

    static int intAttr(Element e, String name) {
        try {
            return Integer.parseInt(e.getAttribute(name).strip());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static String shortRule(String source) {
        String s = source.endsWith("Check") ? source.substring(0, source.length() - 5) : source;
        return s.substring(s.lastIndexOf('.') + 1);
    }

    static String clip(String s, int max) {
        String one = s.replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("");
    }

    static <T> List<T> concat(List<T> a, List<T> b) {
        return Stream.concat(a.stream(), b.stream()).toList();
    }
}
