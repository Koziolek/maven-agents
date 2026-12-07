# Maven Agents

A Claude Code plugin with three proactive subagents for Maven projects (Java, Groovy, Spring Boot), backed by
scripts that do the mechanical work, and a guard hook that blocks unwanted edits.

| Agent | What it does | May change files |
| :- | :- | :- |
| `maven-agents:maven-test-runner` | Runs tests (`test`, `clean verify`, single tests, integration tests, profiles, JMH benchmarks) and analyzes Surefire, Failsafe and JMH results | no |
| `maven-agents:maven-code-quality` | Runs the quality tools configured in the project (Checkstyle, PMD/CPD, SpotBugs, CodeNarc, formatter-maven-plugin, impsort, Spotless, javac warnings) and returns a report; formats code on explicit request | only via `quality-run.sh --format` |
| `maven-agents:spock-tester` | Writes and fixes Spock 2.x specifications and runs them until they pass | only `src/test/**` |

All three are marked "use proactively", so Claude Code delegates to them on its own after code changes.
The `maven-workflow` skill tells the main session when to call them and in which order.

> The agent prompts and skills are written in Polish. Claude follows them regardless of the language you use.

## How it works

The agents decide what to run and interpret results. The scripts in `scripts/`, which the agents call by full path, do the
rest. The Java tools in `lib/` run as single-file source programs (`java File.java`):
JDK only, no dependencies.

| Script | Purpose |
| :- | :- |
| `mvn-run.sh` | Builds a `mvn -B -ntp` command from options (goal, clean, `-t`, `-i`, `-P`, `-m`, `-D`), logs to a file, prints a build summary and a test report |
| `test-report.sh` | Summarizes `TEST-*.xml`: counts for unit and integration tests, shared root causes, messages, project stack frames, flaky tests |
| `jmh-report.sh` | Table from `jmh-result.json` with relative error and B/op; compares against a baseline using confidence intervals |
| `pom-info.sh` | Summarizes the effective POM (parent POMs included): plugins with executions and configuration, Spock/Groovy/JUnit/Vavr versions, profiles, configuration warnings (e.g. `*Spec` not in Surefire includes) |
| `quality-run.sh` | Detects quality plugins and runs their check goals so that every tool writes its report, or runs the formatting goals; can limit the report to files changed in git |
| `quality-report.sh` | Summarizes Checkstyle, PMD, CPD, SpotBugs and CodeNarc reports and the Maven log |
| `spec-map.sh` | Lists changed production classes and their existing tests, or `BRAK` (missing) |

Every script has `--help`.

`formatter:validate` and `impsort:check` stop at the first unformatted file in a module. To report the full list,
`quality-run.sh` copies the project (without `target/` and `.git/`) to a temporary directory, runs `impsort:sort`
and `formatter:format` there with the project's configuration, and compares the files. Your working tree is not
touched.

## Guard hook

A `PreToolUse` hook (`hooks/guard.sh`) applies only to tool calls made by this plugin's agents. Other sessions and
agents are not affected.

- `Write`/`Edit`/`MultiEdit`: only `spock-tester`, and only for files under `src/test/**` inside the project.
  `NotebookEdit` is blocked.
- `Bash`: only the plugin's scripts (called by their full path) and read-only commands (`ls`, `cat`, `head`, `tail`,
  `grep`, `rg`, `find` without `-exec`/`-delete`, read-only `git` subcommands, `sed -n N,Mp`, `jq`, ...).
  Blocked: direct `mvn`/`mvnw`, `rm`, `mv`, `cp`, `sed -i`, `awk`, `xargs`, interpreters, command substitution,
  redirects to files outside `/tmp` and `/dev/null`, `mvn-run.sh -g install`.
  Also blocked: options that write files or run programs (`sort -o`, `rg --pre`, `git diff --output`, `git -c`,
  ...), shell variables and brace expansion, environment assignments (except `LANG`, `LC_*`, `TZ`, `COLUMNS`),
  script logs (`-l`) outside `/tmp`, extra Maven goals after `--` and commands longer than 4000 characters.
  Quoted `|`, `;`, `<`, `>` are plain text.
- `quality-run.sh --format` only for `maven-code-quality`; `java -jar <module>/target/*.jar` (benchmarks) only for
  `maven-test-runner`.

The hook needs `jq`. Without it, every Bash and edit call from the plugin's agents is blocked (fail closed).

### Limits: a safety net, not a sandbox

The hook protects the project against agent mistakes. It does not contain hostile code or a determined attempt to
get around it:

- It judges the text of a command. It does not isolate the process, the file system or the network, and a list of
  forbidden options can never be complete.
- Maven runs project code (tests, plugins, build extensions), which the hook does not inspect. `spock-tester` can
  write tests and then run them, so that code can do anything your user account can.
- Symlinks are not resolved: a link under `src/test/**` that points elsewhere passes the path check.
- It cannot tell whether you asked for formatting, so the "format only on request" rule for `maven-code-quality`
  is enforced by its prompt.

Do not use the plugin on code you do not trust. For real isolation run Claude Code in a container, a VM or with
sandboxing enabled.

## What it does on your machine

- **Runs Maven** (`mvn` from your `PATH`) in your project. Maven runs your tests and build plugins, and downloads
  dependencies and plugins from the repositories configured for your project and in your Maven settings.
- **Changes files:** Maven writes to `target/`, `spock-tester` writes under `src/test/**`, and
  `quality-run.sh --format` reformats sources.
- **Writes to `/tmp`:** build logs (`mvn-run-*.log`, `quality-run-*.log`) and the cached effective POM
  (`pom-info-*.xml`). They are not removed automatically and hold whatever your build prints and your POMs contain,
  so mind this on a shared machine. The temporary project copy used for format checks is deleted after the run.
- **Data:** the plugin has no server, telemetry or account, and sends nothing anywhere by itself. Script output and
  the files the agents read become part of your Claude conversation, handled like the rest of it.

## Requirements

- Claude Code
- Java 21 or newer on `PATH` (written for Java 25)
- Maven (`mvn`) on `PATH`; the Maven Wrapper is not used
- `git` (changed-file filters, list of formatted files, `spec-map.sh`)
- `jq` (guard hook)
- bash (Linux, macOS; on Windows Git Bash or WSL)

## Installation

From GitHub:

```text
/plugin marketplace add https://github.com/Koziolek/maven-agents
/plugin install maven-agents@maven-agents
```

From a local clone:

```text
/plugin marketplace add /path/to/maven-agents
/plugin install maven-agents@maven-agents
```

For one session without installing: `claude --plugin-dir /path/to/maven-agents`.

### Permissions

A plugin cannot ship permission rules. Add these to `~/.claude/settings.json` (or a project's
`.claude/settings.json`) so the scripts run without prompts. Replace `/home/YOU` with your home directory; the `*`
stands for the plugin version. With `--plugin-dir`, use the `scripts/` directory of your clone instead.

```json
{
  "permissions": {
    "allow": [
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/mvn-run.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/mvn-run.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/test-report.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/test-report.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/jmh-report.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/jmh-report.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/pom-info.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/pom-info.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/quality-run.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/quality-run.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/quality-report.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/quality-report.sh *)",
      "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/spec-map.sh)", "Bash(/home/YOU/.claude/plugins/cache/maven-agents/maven-agents/*/scripts/spec-map.sh *)"
    ]
  }
}
```

These rules apply to your whole session, not only to the plugin's agents, and the guard hook does not check the main
session. There the `mvn-run.sh` rules also approve `mvn-run.sh -g install` and `mvn-run.sh -- deploy`. Leave out the
`mvn-run.sh` and `quality-run.sh` rules if you want to confirm Maven runs yourself.

### Check

The scripts are not on `PATH`. From your own terminal, call them from a local clone
(`/path/to/maven-agents/scripts/...`), in a project root:

```bash
pom-info.sh                  # plugins, dependencies, warnings
quality-run.sh -n            # quality goals that would run
spec-map.sh --missing        # changed classes without tests
mvn-run.sh -n -c -g verify   # the Maven command that would run
```

`-n` only prints commands. The first `pom-info.sh` runs `mvn help:effective-pom` (a few seconds); later calls use a
cache in `/tmp` until a `pom.xml` changes.

In Claude Code:

```text
@agent-maven-agents:maven-code-quality check changed files
@agent-maven-agents:maven-code-quality format module order-service
@agent-maven-agents:spock-tester write tests for OrderService
@agent-maven-agents:maven-test-runner run tests in module order-service
```

## Troubleshooting

| Symptom | What to do |
| --- | --- |
| `mvn-run.sh: command not found` | The scripts are not on `PATH`. Call them by their full path under the plugin's `scripts/`. |
| Claude Code asks for permission on every script | Add the rules from [Permissions](#permissions). |
| The hook says it needs `jq` | Install `jq`; until then the agents' Bash and edit calls stay blocked. |
| The hook blocks a command an agent needs | This is intended for anything that writes or runs programs. Run it yourself. |
| Spock specifications do not run | Check the Surefire `includes`; `pom-info.sh` warns when they miss `*Spec`. |
| `Unsupported class file major version` | Your Groovy version is older than your JDK supports. Upgrade Groovy or use an older JDK. |
| `quality-run.sh` finds no quality plugins (exit 3) | Add a supported plugin to the POM, or check the active profile with `pom-info.sh -P`. |
| `pom-info.sh` shows outdated data | Run it with `--refresh` (the cache follows `pom.xml` files only). |

For details of a failed build, open the log named in the `LOG:` line.

## Customization

Plugin files live in the plugin cache and are replaced on update. To customize an agent, copy it from `agents/`
to `.claude/agents/` or `~/.claude/agents/` under a different name and edit the copy. Outside the plugin, the
`hooks` and `permissionMode` frontmatter fields work too.

- Models: `maven-code-quality` uses `haiku` (it mostly summarizes reports); the others use `sonnet`.
- Spock conventions: `skills/spock-testing/SKILL.md`. The agent reads existing specifications in the module first
  and follows their style.
- Stack trace filtering: `test-report.sh --package com.example` shows only frames from your packages.

## Tests

```bash
for t in tests/*-test.sh; do "$t"; done
```

Each suite prints `pass=N fail=M`. `guard-test.sh` runs the guard hook against the cases in `tests/guard-cases.txt`;
the other suites are named after the script they cover. They need `bash`, `git`, `jq` and Java 21+, but no network:
`mvn` is replaced by a fake.

## Support and security

Questions, bugs and security problems: [GitHub Issues](https://github.com/Koziolek/maven-agents/issues).
Issues are public, so for a security problem describe the impact and ask for a private channel before posting
details that let others exploit it.

This is an independent project, not affiliated with or endorsed by the Apache Software Foundation. Apache Maven and
Maven are trademarks of the Apache Software Foundation.

## License

MIT
