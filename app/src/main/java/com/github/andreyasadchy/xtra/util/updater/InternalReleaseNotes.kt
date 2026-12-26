package com.github.andreyasadchy.xtra.util.updater

/** GitHub keeps every PR. Only hide changes with evidence that they are internal. */
internal object InternalReleaseNotes {
    private val prefix = Regex(
        """^(?:\[(?:internal|ci)]\s*|(?:internal|ci|build|tests?|docs?|tooling)(?:\([^()]+\))?!?\s*:)""",
        RegexOption.IGNORE_CASE,
    )
    private val tooling = Regex(
        """\b(?:CodeQL|Gradle|GitHub Actions|pull requests?|Android lint|lint (?:baseline|warnings)|test APKs?|""" +
            """(?:unit|JVM|instrumentation|contract) tests?|emulator benchmarks?|local debug (?:builds?|tasks?)|""" +
            """debug installs?|build pipeline|release asset uploads?|automatic (?:draft )?release|""" +
            """master localization (?:hygiene )?check)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ci = Regex("""\bCI\b""")
    private val releaseAutomation = Regex(
        """^(?:chore|ci|build)?\s*[:\-]?\s*(?:release automation|automate master build releases|bump version)""",
        RegexOption.IGNORE_CASE,
    )
    private val testMaintenance = Regex("""^(?:Stabilize|Fix(?:ed)? (?:the )?flaky) .+ tests?$""", RegexOption.IGNORE_CASE)

    // Older compact histories have no PR numbers or file lists. Match ambiguous titles
    // exactly instead of treating words like "diagnostics", "chat" or "build" as noise.
    private val internalTitles = setOf(
        "Check review readiness before pushing related fixes together",
        "Select local debug tasks for compile, unit, device and final checks",
        "Wait for the chat row to consume thumbnail failures before retrying",
        "Resume investigations with revision and evidence checks",
        "Summarize long diagnostic logs and support line-range follow-up",
        "Offer bounded Kotlin heap profiles for local Windows builds",
        "Build for one emulator and skip identical debug installs",
        "Speed up Android lint and prevent timeouts",
        "Speed up Android CI with Gradle caching and parallel jobs",
        "Remove repository agent instructions",
        "Build all four GeckoView architectures in parallel and reuse verified builds",
        "Reuse the release build cache on trusted PRs",
        "Run perf APK build on demand",
        "Trim low-value tests and stabilize checkpoint CI",
        "Make the README clearer for viewers",
        "Fixed chat padding checks on master",
        "Added agent verification guardrails",
        "Fixed CI after HUD and preload merges",
        "Fixed remaining resource coverage on master",
        "Automatically publish releases from master",
        "Handle draft releases during automatic publishing",
        "Refactor releases to semantic tags",
        "Use the built-in client ID for debug builds",
        "Fixed build release publishing",
        "Stabilize playback re-arm test synchronization",
        "Remove local-only AGENTS.md",
        "Document Android emulator smoke testing",
        "Use release token for immutable publishing",
    )

    fun hasPrefix(text: String): Boolean = prefix.containsMatchIn(text)

    fun matches(text: String): Boolean {
        if (hasPrefix(text) || text in internalTitles || releaseAutomation.containsMatchIn(text)) return true
        // Keep mixed titles in either order if any part could describe an app change.
        return text.split(" and ", ", ", "; ").all { part ->
            ci.containsMatchIn(part) || tooling.containsMatchIn(part) || testMaintenance.matches(part) ||
                (part.contains("Gecko") && part.endsWith("[skip ci]"))
        }
    }
}
