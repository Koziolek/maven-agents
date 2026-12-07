# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

`maven-agents` is a Claude Code plugin (with its own marketplace manifest in `.claude-plugin/`) providing three subagents for Maven projects (Java, Groovy, Spring Boot). There is no build: bash scripts plus single-file Java programs. The code here runs against *other* projects, not this repository.

Agent prompts, skills, script messages and code comments are written in Polish; `README.md` is in English. Keep each in its language.

## Commands

```bash
for t in tests/*-test.sh; do $t; done    # all tests, each prints pass=N fail=M; no network, mvn is faked
tests/spec-map-test.sh                   # one suite (named after the script it covers)
tests/guard-test.sh hooks/guard.sh FILE  # run a subset: FILE holds selected lines from tests/guard-cases.txt
shellcheck scripts/*.sh hooks/guard.sh tests/*.sh
claude plugin validate .
claude --plugin-dir .                    # load the plugin for one session; from a target Maven project pass this repo's path instead of "."
java lib/TestReport.java --help          # Java tools run from source, no compile step
```

Tests cover exit codes and parsing against fixtures and a fake `mvn`. For changes to how Maven is invoked, also check against a real Maven project; `mvn-run.sh -n` prints the command without running it.

## Architecture

Layers, from model-facing to mechanical:

- `agents/*.md`: decide what to run and interpret results. `maven-test-runner` (sonnet, no file changes), `maven-code-quality` (haiku, changes files only via `quality-run.sh --format`), `spock-tester` (sonnet, writes only `src/test/**`).
- `skills/*/SKILL.md`: script option reference and conventions, preloaded into agents through their `skills:` frontmatter. `maven-workflow` is for the main session: delegation order spock-tester → test-runner → code-quality, never in parallel (shared `target/`).
- `scripts/*.sh`: not on `PATH` (a plugin `bin/` directory is refused by claude.ai and Cowork). Agents and skills call them as `${CLAUDE_PLUGIN_ROOT}/scripts/<name>.sh`, and the guard hook accepts only that full path. They run Maven and keep full logs in `/tmp`.
- `lib/*.java`: parse reports, effective POM and JMH JSON into short summaries for the model. JDK only, no dependencies; written for Java 25, must work on Java 21.
- `hooks/guard.sh` (PreToolUse, `hooks/hooks.json`): enforces agent restrictions.

`-m` / `--module` accepts a module directory or an `artifactId` in every script; the resolution lives in `lib/modules.sh` (sourced, deliberately not in `scripts/`, so it needs no guard rule).

Script dependencies: `mvn-run.sh` → `test-report.sh`; `quality-run.sh` → `pom-info.sh --quality-goals` (to pick goals from the project's plugins) → `quality-report.sh`. `pom-info.sh` caches `help:effective-pom` in `/tmp`, keyed on all `pom.xml` files.

## Guard hook

- Applies only when `agent_type` is one of the three plugin agents; the main session and other agents are untouched.
- Exit 2 denies with the reason on stderr. It fails closed without `jq`.
- The Bash parser is a quadratic char-by-char loop and the hook has a 10 s timeout (a timed-out hook does not block), hence `MAX_COMMAND`. Do not raise it without timing the hook.
- Bash is an allowlist (`SCRIPTS`, `ALLOWED`, `GIT_READ`): plugin scripts and read-only commands.
- Add a case to `tests/guard-cases.txt` for every rule change (`expected|agent|tool|key|value`; agent `P` = spock-tester, `R` = test-runner, `Q` = code-quality, empty = main session).

The restrictions are also described in prose in the "Ograniczenia" section of each of the three agent files and in `README.md`. A rule change in `guard.sh` must be reflected there. A new `scripts/` script must be added to `SCRIPTS` in `guard.sh`, otherwise agents cannot run it, and to the permission rules listed in `README.md`.

## Conventions

- Never use the Maven Wrapper: scripts and agents call plain `mvn`.
- Skills have no `allowed-tools` on purpose: it would pre-approve the scripts in the main session, which the guard hook does not check.
- Exit codes are part of the interface the agents rely on (`64` = bad options everywhere; others are documented in each script's `--help` or Java class Javadoc).
- `formatter:validate` and `impsort:check` stop at the first bad file, so `quality-run.sh` formats a temporary copy of the project and compares checksums to list all of them. Check mode must not modify the target project's sources.
