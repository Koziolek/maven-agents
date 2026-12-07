import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Streszcza efektywny POM (mvn help:effective-pom): moduły, profile, pluginy jakości i testów
 * z wykonaniami i kluczową konfiguracją, kluczowe zależności testowe oraz ostrzeżenia o konfiguracji.
 *
 * Tylko JDK (DOM), bez zależności: java PomInfo.java --effective-pom PLIK [--dir KATALOG] [--module NAZWA].
 * Pisane pod Java 25, działa od Java 21. Kody wyjścia: 0 = OK, 2 = zły plik, 64 = błędne opcje.
 */
public class PomInfo {

    static final String USAGE = """
            Użycie: PomInfo --effective-pom PLIK [--dir KATALOG] [--module ARTIFACT_ID]
              --effective-pom PLIK   wynik mvn help:effective-pom -Doutput=PLIK
              --dir KATALOG          katalog projektu; z jego pom.xml czytane są id profili (domyślnie: .)
              --module ARTIFACT_ID   pokaż tylko ten moduł (można powtarzać)
            """;

    /** Pluginy, które pokazujemy, i klucze konfiguracji, które z nich wyciągamy. */
    static final Map<String, Set<String>> PLUGINS = new LinkedHashMap<>();
    static {
        PLUGINS.put("maven-compiler-plugin", Set.of("release", "source", "target", "parameters", "compilerArgs"));
        PLUGINS.put("gmavenplus-plugin", Set.of("targetBytecode", "testSources"));
        PLUGINS.put("maven-surefire-plugin", Set.of("includes", "excludes", "rerunFailingTestsCount", "forkCount",
                "parallel", "groups", "excludedGroups", "skipTests", "skip"));
        PLUGINS.put("maven-failsafe-plugin", Set.of("includes", "excludes", "rerunFailingTestsCount", "forkCount",
                "groups", "excludedGroups", "skipITs", "skip"));
        PLUGINS.put("maven-checkstyle-plugin", Set.of("configLocation", "suppressionsLocation", "failOnViolation",
                "failsOnError", "violationSeverity", "consoleOutput", "includeTestSourceDirectory", "skip"));
        PLUGINS.put("maven-pmd-plugin", Set.of("rulesets", "failOnViolation", "failurePriority", "includeTests",
                "printFailingErrors", "targetJdk", "skip"));
        PLUGINS.put("spotbugs-maven-plugin", Set.of("effort", "threshold", "excludeFilterFile", "includeFilterFile",
                "failOnError", "skip"));
        PLUGINS.put("formatter-maven-plugin", Set.of("configFile", "lineEnding", "directories", "includes",
                "excludes", "skip", "skipFormatting"));
        PLUGINS.put("impsort-maven-plugin", Set.of("groups", "staticGroups", "removeUnused", "skip"));
        PLUGINS.put("spotless-maven-plugin", Set.of("java", "groovy", "pom", "ratchetFrom", "skip"));
        PLUGINS.put("codenarc-maven-plugin", Set.of("rulesetfiles", "maxPriority1Violations",
                "maxPriority2Violations", "maxPriority3Violations", "sourceDirectory", "skip"));
        PLUGINS.put("jacoco-maven-plugin", Set.of("excludes", "includes", "skip"));
        PLUGINS.put("exec-maven-plugin", Set.of("mainClass", "executable", "classpathScope"));
        PLUGINS.put("maven-shade-plugin", Set.of("finalName", "mainClass"));
    }

    /** Zależności, które interesują agentów (prefiksy groupId:artifactId). */
    static final List<String> DEPS = List.of(
            "org.spockframework:", "org.apache.groovy:groovy", "org.codehaus.groovy:groovy",
            "org.junit.jupiter:junit-jupiter", "org.junit.platform:junit-platform-launcher", "junit:junit",
            "org.mockito:", "net.bytebuddy:byte-buddy", "org.objenesis:objenesis",
            "org.testcontainers:", "io.vavr:", "org.assertj:", "org.springframework.boot:spring-boot-starter-test",
            "com.tngtech.archunit:", "org.openjdk.jmh:");

    record Execution(String id, String phase, List<String> goals, Map<String, String> config) {
        String text() {
            return "%s%s → %s%s".formatted(id, phase.isEmpty() ? "" : "@" + phase, String.join(",", goals),
                    config.isEmpty() ? "" : "  " + configText(config));
        }
    }

    record Plugin(String artifactId, String version, Map<String, String> config, List<Execution> executions) {
        String signature() {
            return artifactId + " " + version + "\n" + (config.isEmpty() ? "" : "  konfiguracja: " + configText(config) + "\n")
                    + (executions.isEmpty() ? "  wykonania: brak (tylko wywołanie z linii poleceń)\n"
                    : executions.stream().map(e -> "  wykonanie: " + e.text() + "\n").collect(Collectors.joining()));
        }
    }

    record Module(String artifactId, String packaging, String testSourceDir, List<Plugin> plugins, List<String> deps) {
        Optional<Plugin> plugin(String id) {
            return plugins.stream().filter(p -> p.artifactId().equals(id)).findFirst();
        }
        boolean hasDep(String prefix) {
            return deps.stream().anyMatch(d -> d.startsWith(prefix));
        }
    }

    public static void main(String[] args) {
        try {
            Map<String, List<String>> opts = parseOptions(List.of(args));
            Path effective = Path.of(single(opts, "--effective-pom").orElseGet(() -> fail("brak --effective-pom")));
            Path dir = Path.of(single(opts, "--dir").orElse("."));
            List<String> only = opts.getOrDefault("--module", List.of());
            List<Module> modules = load(effective).stream()
                    .filter(m -> only.isEmpty() || only.contains(m.artifactId()))
                    .toList();
            if (modules.isEmpty()) fail("brak modułów" + (only.isEmpty() ? "" : " o nazwach " + only));
            List<String> out = opts.containsKey("--quality-goals") ? qualityGoals(modules) : render(modules, rawProfiles(dir));
            out.forEach(System.out::println);
        } catch (IllegalArgumentException e) {
            System.err.println("Błąd: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(64);
        } catch (Exception e) {
            System.err.println("Błąd: nie można odczytać efektywnego POM: " + e.getMessage());
            System.exit(2);
        }
    }

    static Map<String, List<String>> parseOptions(List<String> args) {
        Set<String> known = Set.of("--effective-pom", "--dir", "--module");
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-h") || a.equals("--help")) {
                System.out.print(USAGE);
                System.exit(0);
            }
            if (a.equals("--quality-goals")) {
                out.put(a, List.of());
                continue;
            }
            if (!known.contains(a)) fail("nieznana opcja: " + a);
            if (i + 1 >= args.size()) fail("opcja " + a + " wymaga wartości");
            out.computeIfAbsent(a, k -> new ArrayList<>()).add(args.get(++i));
        }
        return out;
    }

    static Optional<String> single(Map<String, List<String>> opts, String key) {
        return Optional.ofNullable(opts.get(key)).map(List::getLast);
    }

    static <T> T fail(String msg) { throw new IllegalArgumentException(msg); }

    // ---------------------------------------------------------------- wczytywanie

    static List<Module> load(Path file) throws Exception {
        var f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document doc = f.newDocumentBuilder().parse(file.toFile());
        Element root = doc.getDocumentElement();
        List<Element> projects = root.getTagName().equals("projects") ? children(root, "project") : List.of(root);
        return projects.stream().map(PomInfo::module).toList();
    }

    static Module module(Element p) {
        Optional<Element> build = child(p, "build");
        List<Plugin> plugins = build.flatMap(b -> child(b, "plugins")).map(ps -> children(ps, "plugin")).orElse(List.of())
                .stream()
                .filter(pl -> PLUGINS.containsKey(text(pl, "artifactId")))
                .map(PomInfo::plugin)
                .toList();
        List<String> deps = child(p, "dependencies").map(ds -> children(ds, "dependency")).orElse(List.of())
                .stream()
                .map(d -> "%s:%s:%s%s".formatted(text(d, "groupId"), text(d, "artifactId"), text(d, "version"),
                        text(d, "scope").isEmpty() || text(d, "scope").equals("compile") ? "" : " (" + text(d, "scope") + ")"))
                .filter(d -> DEPS.stream().anyMatch(d::startsWith))
                .toList();
        String testSrc = build.map(b -> text(b, "testSourceDirectory")).orElse("");
        return new Module(text(p, "artifactId"), Optional.of(text(p, "packaging")).filter(s -> !s.isEmpty()).orElse("jar"),
                testSrc, plugins, deps);
    }

    static Plugin plugin(Element pl) {
        Set<String> keys = PLUGINS.get(text(pl, "artifactId"));
        List<Execution> execs = child(pl, "executions").map(es -> children(es, "execution")).orElse(List.of())
                .stream()
                .map(e -> new Execution(text(e, "id"), text(e, "phase"),
                        child(e, "goals").map(g -> children(g, "goal").stream().map(Node::getTextContent).map(String::strip).toList())
                                .orElse(List.of()),
                        child(e, "configuration").map(c -> config(c, keys)).orElse(Map.of())))
                .toList();
        return new Plugin(text(pl, "artifactId"), text(pl, "version"),
                child(pl, "configuration").map(c -> config(c, keys)).orElse(Map.of()), execs);
    }

    /** Spłaszcza konfigurację pluginu do klucz=wartość, zostawiając tylko klucze z listy. */
    static Map<String, String> config(Element conf, Set<String> keys) {
        Map<String, String> out = new TreeMap<>();
        flatten(conf, keys, out);
        return out;
    }

    static void flatten(Element el, Set<String> keys, Map<String, String> out) {
        for (Element c : children(el)) {
            String name = c.getTagName();
            List<Element> kids = children(c);
            boolean leafList = !kids.isEmpty() && kids.stream().allMatch(k -> children(k).isEmpty());
            if (keys.contains(name)) {
                String value = kids.isEmpty() ? c.getTextContent().strip()
                        : leafList ? kids.stream().map(k -> k.getTextContent().strip()).collect(Collectors.joining(", "))
                        : "(" + kids.stream().map(Element::getTagName).distinct().collect(Collectors.joining(", ")) + ")";
                out.merge(name, value, (a, b) -> a.equals(b) ? a : a + "; " + b);
            } else if (!kids.isEmpty()) {
                flatten(c, keys, out);
            }
        }
    }

    /** Id profili z pom.xml w katalogu projektu (efektywny POM pokazuje tylko aktywne). */
    static Map<String, List<String>> rawProfiles(Path dir) {
        if (!Files.isDirectory(dir)) return Map.of();
        try (Stream<Path> files = Files.walk(dir, 6)) {
            Map<String, List<String>> out = new TreeMap<>();
            files.filter(f -> f.getFileName().toString().equals("pom.xml"))
                    .filter(f -> Stream.of("target", "node_modules", ".git").noneMatch(s -> f.toString().contains("/" + s + "/")))
                    .forEach(f -> profileIds(f).forEach(id ->
                            out.computeIfAbsent(id, k -> new ArrayList<>()).add(moduleName(dir, f))));
            return out;
        } catch (IOException e) {
            return Map.of();
        }
    }

    static List<String> profileIds(Path pom) {
        try {
            var f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Element root = f.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
            return child(root, "profiles").map(ps -> children(ps, "profile")).orElse(List.of())
                    .stream().map(p -> text(p, "id")).filter(s -> !s.isEmpty()).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    static String moduleName(Path dir, Path pom) {
        Path rel = dir.toAbsolutePath().normalize().relativize(pom.toAbsolutePath().normalize()).getParent();
        return rel == null ? "." : rel.toString();
    }

    // ---------------------------------------------------------------- cele jakości (dla quality-run.sh)

    /** Plugin jakości: prefiks, cel sprawdzający, cel naprawiający (lub pusty) i grupa uruchomienia. */
    record QualityTool(String artifactId, String prefix, String checkGoal, String fixGoal, String group) {}

    /** Kolejność ma znaczenie: narzędzia, które mogą przerwać moduł (formatter, impsort, spotless), są na końcu. */
    static final List<QualityTool> QUALITY_TOOLS = List.of(
            new QualityTool("maven-checkstyle-plugin", "checkstyle", "check", "", "SRC"),
            new QualityTool("maven-pmd-plugin", "pmd", "check", "", "SRC"),
            new QualityTool("codenarc-maven-plugin", "codenarc", "codenarc", "", "SRC"),
            new QualityTool("spotless-maven-plugin", "spotless", "check", "apply", "SRC"),
            new QualityTool("impsort-maven-plugin", "impsort", "check", "sort", "SRC"),
            new QualityTool("formatter-maven-plugin", "formatter", "validate", "format", "SRC"),
            new QualityTool("spotbugs-maven-plugin", "spotbugs", "check", "", "BYTECODE"));

    /**
     * Wypisuje linie "GRUPA cel" dla pluginów jakości obecnych w którymkolwiek module:
     * SRC (działa na źródłach), BYTECODE (wymaga kompilacji), FIX (cele naprawiające, np. formatter:format).
     * Gdy plugin ma wykonanie z celem sprawdzającym, cel dostaje "@id", żeby użyć konfiguracji tego wykonania.
     * PMD z wykonaniem cpd-check dostaje dodatkowo pmd:cpd-check.
     */
    static List<String> qualityGoals(List<Module> modules) {
        List<String> out = new ArrayList<>();
        for (QualityTool t : QUALITY_TOOLS) {
            List<Plugin> found = modules.stream().flatMap(m -> m.plugin(t.artifactId()).stream()).toList();
            if (found.isEmpty()) continue;
            out.add(t.group() + " " + t.prefix() + ":" + t.checkGoal() + executionSuffix(found, t.checkGoal()));
            if (t.prefix().equals("pmd") && found.stream().anyMatch(p -> hasGoal(p, "cpd-check"))) {
                out.add("SRC pmd:cpd-check" + executionSuffix(found, "cpd-check"));
            }
            // cel naprawiający dostaje @id wykonania celu sprawdzającego, żeby formatował z tą samą konfiguracją
            if (!t.fixGoal().isEmpty()) out.add("FIX " + t.prefix() + ":" + t.fixGoal() + executionSuffix(found, t.checkGoal()));
        }
        return out;
    }

    static boolean hasGoal(Plugin p, String goal) {
        return p.executions().stream().anyMatch(e -> e.goals().contains(goal));
    }

    static String executionSuffix(List<Plugin> plugins, String goal) {
        return plugins.stream().flatMap(p -> p.executions().stream())
                .filter(e -> e.goals().contains(goal) && !e.id().isEmpty())
                .map(e -> "@" + e.id())
                .findFirst().orElse("");
    }

    // ---------------------------------------------------------------- wypisywanie

    static List<String> render(List<Module> modules, Map<String, List<String>> profiles) {
        List<String> out = new ArrayList<>();
        out.add("Moduły (%d): %s".formatted(modules.size(), modules.stream()
                .map(m -> m.artifactId() + (m.packaging().equals("jar") ? "" : " [" + m.packaging() + "]"))
                .collect(Collectors.joining(", "))));
        if (!profiles.isEmpty()) {
            out.add("Profile w pom.xml: " + profiles.entrySet().stream()
                    .map(e -> e.getKey() + " (" + String.join(", ", e.getValue()) + ")")
                    .collect(Collectors.joining("; ")));
        }
        List<String> code = modules.stream().filter(m -> !m.packaging().equals("pom")).map(Module::artifactId).toList();

        out.add("");
        out.add("== Pluginy ==");
        groupBy(modules, m -> m.plugins().stream().map(Plugin::signature).toList())
                .forEach((sig, mods) -> out.add(sig.stripTrailing() + "\n  moduły: " + modulesText(mods, code)));

        out.add("");
        out.add("== Kluczowe zależności ==");
        Map<String, List<String>> deps = groupBy(modules, Module::deps);
        if (deps.isEmpty()) out.add("(brak)");
        deps.forEach((d, mods) -> out.add(d + "  [" + modulesText(mods, code) + "]"));

        List<String> warnings = warnings(modules);
        if (!warnings.isEmpty()) {
            out.add("");
            out.add("== Uwagi ==");
            warnings.forEach(w -> out.add("- " + w));
        }
        return out;
    }

    /** Grupuje identyczne wpisy (np. ten sam plugin z tą samą konfiguracją) i zbiera moduły, w których występują. */
    static Map<String, List<String>> groupBy(List<Module> modules, java.util.function.Function<Module, List<String>> items) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        modules.forEach(m -> items.apply(m).forEach(i -> out.computeIfAbsent(i, k -> new ArrayList<>()).add(m.artifactId())));
        return out;
    }

    static String modulesText(List<String> mods, List<String> codeModules) {
        return mods.containsAll(codeModules) && codeModules.size() > 1
                ? "wszystkie moduły z kodem (" + codeModules.size() + ")"
                : String.join(", ", mods);
    }

    static List<String> warnings(List<Module> modules) {
        List<String> w = new ArrayList<>();
        Predicate<Module> spock = m -> m.hasDep("org.spockframework:spock-core");
        modules.stream().filter(spock).forEach(m -> {
            String includes = m.plugin("maven-surefire-plugin").map(p -> allConfig(p).getOrDefault("includes", "")).orElse("");
            if (!includes.contains("Spec")) {
                w.add(m.artifactId() + ": Spock jest w zależnościach, ale includes Surefire nie zawiera *Spec"
                        + " (domyślne includes to *Test, Test*, *Tests, *TestCase), więc klasy *Spec mogą się nie uruchamiać");
            }
            if (m.plugin("gmavenplus-plugin").isEmpty()) {
                w.add(m.artifactId() + ": Spock bez gmavenplus-plugin; sprawdź, czym są kompilowane testy w Groovy");
            }
            // byte-buddy przychodzi też przechodnio z mockito i spring-boot-starter-test
            if (Stream.of("net.bytebuddy:byte-buddy", "org.mockito:", "org.springframework.boot:spring-boot-starter-test")
                    .noneMatch(m::hasDep)) {
                w.add(m.artifactId() + ": brak byte-buddy (ani mockito / spring-boot-starter-test, które go dociągają);"
                        + " Mock()/Stub() zadziałają tylko dla interfejsów, nie dla klas");
            }
        });
        modules.stream().filter(spock).filter(m -> m.hasDep("org.springframework.boot:spring-boot-starter-test"))
                .filter(m -> !m.hasDep("org.spockframework:spock-spring"))
                .forEach(m -> w.add(m.artifactId() + ": Spring Boot Test bez spock-spring; @SpringBootTest w specyfikacjach nie zadziała"));
        return w;
    }

    static Map<String, String> allConfig(Plugin p) {
        Map<String, String> all = new TreeMap<>(p.config());
        p.executions().forEach(e -> e.config().forEach((k, v) -> all.merge(k, v, (a, b) -> a + "; " + b)));
        return all;
    }

    static String configText(Map<String, String> config) {
        return config.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
    }

    // ---------------------------------------------------------------- DOM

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

    static String text(Element el, String name) {
        return child(el, name).map(c -> c.getTextContent().strip()).orElse("");
    }
}
