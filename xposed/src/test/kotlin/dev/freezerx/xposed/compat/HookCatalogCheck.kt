package dev.freezerx.xposed.compat

import dev.freezerx.common.log.LogLevel
import dev.freezerx.common.log.RingLog
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Developer check, not a regular unit test: resolves the whole hook table against real Android
 * system jars and writes a Markdown report.
 *
 * Run with the directories that hold `services.jar` and `framework.jar` of each version:
 *
 *   gradlew :xposed:testDebugUnitTest -Phookcheck="34=D:/android/aosp/api34;37=D:/android/aosp/api37"
 *
 * Without that property this test only checks that the table is well formed.
 */
class HookCatalogCheck {

    /**
     * Lists classes and methods of real system jars, to locate members that moved between
     * Android versions. Run with:
     *
     *   gradlew :xposed:testDebugUnitTest "-Phooksurvey=D:/android/aosp/api37~OomAdj~updateOomAdj"
     *
     * (directory ~ class-name regex ~ method-name regex; "~" is used because "|" does not
     * survive Windows command shells; an empty method regex lists classes only)
     */
    @Test
    fun `survey classes in real system jars`() {
        val query = System.getProperty("hooksurvey")?.takeIf { it.isNotBlank() } ?: return
        val parts = query.split('~')
        val lookup = DexTypeLookup(File(parts[0]).walkTopDown().filter { it.extension == "jar" }.toList())
        val classPattern = Regex(parts.getOrElse(1) { "." })
        val methodPattern = Regex(parts.getOrElse(2) { "^$" })
        val lines = ArrayList<String>()
        for (className in lookup.classNames().sorted()) {
            if (!classPattern.containsMatchIn(className)) continue
            if (methodPattern.pattern.isEmpty()) {
                lines += className
                continue
            }
            lookup.methodsOf(className).orEmpty().filter { methodPattern.containsMatchIn(it.name) }.forEach {
                lines += "$className.${it.name}(${it.paramTypes.joinToString()}): ${it.returnType}"
            }
        }
        println("--- survey of ${parts[0]}: ${lines.size} line(s) ---")
        lines.take(300).forEach(::println)
        File("build/reports/hooksurvey.txt").writeText(lines.joinToString("\n"))
    }

    @Test
    fun `hook table is well formed`() {
        val ids = HookCatalog.all.map { it.id }
        assertTrue(ids.size == ids.toSet().size, "hook ids must be unique")
        for (spec in HookCatalog.all) {
            assertTrue(spec.candidates.isNotEmpty(), "${spec.id} has no candidates")
            // Freeze primitives have had fixed shapes for years; everything else must stay flexible.
            val fixedAllowed = spec.role == HookRole.THAW || spec.role == HookRole.BACKEND
            val flexible = spec.candidates.all { c -> c.size <= 2 || c.last() == "*" || fixedAllowed }
            assertTrue(flexible, "${spec.id}: long fixed parameter lists break on the next Android version; end them with *")
        }
        assertTrue(HookCatalog.forApi(31).count { it.critical } >= 4)
        assertTrue(HookCatalog.forApi(37).count { it.critical } >= 4)
    }

    @Test
    fun `hook table resolves against real Android system jars`() {
        val targets = System.getProperty("hookcheck")?.takeIf { it.isNotBlank() } ?: return
        val report = StringBuilder("# Hook check\n\n")
        var failed = false
        for (target in targets.split(';')) {
            val api = target.substringBefore('=').toInt()
            val dir = target.substringAfter('=')
            val files = File(dir).walkTopDown().filter { it.extension == "jar" }.toList()
            assertTrue(files.isNotEmpty(), "no jars under $dir")
            val lookup = DexTypeLookup(files)
            val resolver = CompatResolver(lookup, RingLog(minLevel = LogLevel.DEBUG), api)
            report.appendLine("## Android API $api\n")
            report.appendLine("| Hook | Role | Critical | Result | Signature or reason |")
            report.appendLine("|---|---|---|---|---|")
            var missingCritical = 0
            for (spec in HookCatalog.forApi(api)) {
                when (val r = resolver.resolve(spec)) {
                    is Resolution.Found -> report.appendLine("| `${spec.id}` | ${spec.role} | ${if (spec.critical) "yes" else "no" } | FOUND (variant ${r.variant}) | `${r.signature}` |")
                    is Resolution.NotFound -> {
                        if (spec.critical) missingCritical++
                        report.appendLine("| `${spec.id}` | ${spec.role} | ${if (spec.critical) "yes" else "no"} | MISSING | ${r.why.replace("|", "/")} |")
                    }
                }
            }
            report.appendLine("\nCritical hooks missing on API $api: $missingCritical\n")
            if (missingCritical > 0) failed = true
        }
        val out = File("build/reports/hookcheck.md")
        out.parentFile.mkdirs()
        out.writeText(report.toString())
        println(report)
        assertTrue(!failed, "critical hooks are missing; see ${out.path}")
    }
}
