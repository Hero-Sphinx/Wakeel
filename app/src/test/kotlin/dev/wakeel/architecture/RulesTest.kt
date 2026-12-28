package dev.wakeel.architecture

import dev.wakeel.security.MethodPolicy
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The house rules, checked on every build. When one fails, fix the code, not the rule: each
 * message says how. Anonymous controllers are the only allowlist, and each entry has a reason.
 */
class RulesTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val main = File(root, "app/src/main/kotlin")
    private fun kotlin(dir: File = main) = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun rel(f: File) = f.relativeTo(root).invariantSeparatorsPath

    private fun check(rule: String, problems: List<String>) =
        assertTrue(problems.isEmpty(), "$rule\n" + problems.joinToString("\n") { "  - $it" })

    /** Anonymous by design. Add one only with a reason a reviewer agrees with. */
    private val anonymous = mapOf(
        "ChatController" to "customers chat without an account; rate limited",
        "PublicController" to "a business's name, services and hours are public",
        "OfferController" to "the emailed offer token is the credential",
        "HealthController" to "liveness probes and uptime pingers",
        "SpaController" to "serves the app's HTML shell, which holds no data",
    )

    @Test
    fun `every controller declares its access, and anonymous ones are on the reviewed list`() {
        val problems = mutableListOf<String>()
        kotlin().forEach { f ->
            val lines = f.readLines()
            lines.forEachIndexed { i, line ->
                if (!line.trim().startsWith("@Controller")) return@forEachIndexed
                val block = lines.drop(i).takeWhile { !Regex("""^(open )?class """).containsMatchIn(it) }
                val name = lines.drop(i).firstOrNull { Regex("""^(open )?class """).containsMatchIn(it) }?.let { Regex("""class (\w+)""").find(it)!!.groupValues[1] } ?: "?"
                val secured = block.firstOrNull { it.trim().startsWith("@Secured") }
                when {
                    secured == null -> problems += "${rel(f)}: $name has no @Secured. Add @Secured(SecurityRule.IS_AUTHENTICATED)."
                    "IS_ANONYMOUS" in secured && name !in anonymous -> problems += "${rel(f)}: $name is anonymous but not on the allowlist in RulesTest. Make it @Secured(SecurityRule.IS_AUTHENTICATED), or argue for it in review."
                }
            }
        }
        check("Controllers must be secured.", problems)
    }

    @Test
    fun `every request body is validated`() {
        val problems = kotlin().flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if ("@Body" in l && "@Valid @Body" !in l) "${rel(f)}:${i + 1}: write @Valid @Body and validate the data class's fields." else null }
        }
        check("Request bodies must be @Valid.", problems)
    }

    @Test
    fun `Gemini is reached from one file only`() {
        val allowed = setOf("app/src/main/kotlin/dev/wakeel/agent/GeminiPlanner.kt")
        val problems = kotlin().filter { rel(it) !in allowed }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l ->
                if ("generativelanguage.googleapis.com" in l || "x-goog-api-key" in l || Regex("""\bapiKey\b""").containsMatchIn(l) && "var apiKey" !in l)
                    "${rel(f)}:${i + 1}: model calls and the API key belong in agent/GeminiPlanner.kt; use the Planner interface." else null
            }
        }
        check("Gemini lives in GeminiPlanner.kt.", problems)
    }

    @Test
    fun `no SQL built from strings`() {
        val banned = listOf("DSL.sql(", "DSL.field(\"", "DSL.table(\"", "DSL.condition(\"", ".fetch(\"", "resultQuery(", ".execute(\"", "createStatement(", "prepareStatement(", "\"SELECT ", "\"INSERT ", "\"UPDATE ", "\"DELETE ")
        val problems = (kotlin() + kotlin(File(root, "db/src/main/kotlin"))).flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> banned.firstOrNull { it in l }?.let { "${rel(f)}:${i + 1}: '$it': use the jOOQ DSL with the generated tables." } }
        }
        check("SQL goes through the jOOQ DSL.", problems)
    }

    @Test
    fun `no request message names a business - it comes from the call token`() {
        val problems = File(root, "proto/src/main/proto").walkTopDown().filter { it.extension == "proto" }.flatMap { f ->
            Regex("""message (\w+) \{([^}]*)\}""").findAll(f.readText()).filter { it.groupValues[1] != "ResolvedBusiness" }
                .filter { Regex("""\bbusiness_id\b""").containsMatchIn(it.groupValues[2]) }
                .map { "${rel(f)}: ${it.groupValues[1]} has business_id. Take the business from CallIdentity.business() instead." }
        }.toList()
        check("Requests never carry a business id.", problems)
    }

    @Test
    fun `every gRPC method has an access rule`() {
        val problems = File(root, "proto/src/main/proto").walkTopDown().filter { it.extension == "proto" }.flatMap { f ->
            Regex("""service (\w+) \{([^}]*)\}""").findAll(f.readText()).flatMap { s ->
                Regex("""rpc (\w+)\(""").findAll(s.groupValues[2]).map { "wakeel.${s.groupValues[1]}/${it.groupValues[1]}" }
            }
        }.filter { it !in MethodPolicy.methods }.map { "$it has no rule, so every call is refused. Add it to MethodPolicy with its scope." }.toList()
        check("gRPC methods need a MethodPolicy rule.", problems)
    }

    @Test
    fun `the web app uses no raw HTML or eval`() {
        val web = File(root, "web/src")
        val banned = listOf("dangerouslySetInnerHTML", "eval(", "new Function(", ".innerHTML", "document.write(")
        val problems = web.walkTopDown().filter { it.isFile && it.extension in setOf("ts", "tsx", "js", "jsx") }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> banned.firstOrNull { it in l }?.let { "${rel(f)}:${i + 1}: '$it': render text through React instead." } }
        }.toList()
        check("No raw HTML in the web app.", problems)
    }

    @Test
    fun `no secrets in the repository`() {
        val files = ProcessBuilder("git", "ls-files", "--cached", "--others", "--exclude-standard").directory(root).start()
            .inputStream.bufferedReader().readLines().map { File(root, it) }.filter { it.isFile }
        val patterns = mapOf(
            "Google API key" to Regex("""AIza[0-9A-Za-z_\-]{35}"""),
            "Neon password" to Regex("""npg_[A-Za-z0-9]{10,}"""),
            "Postgres URL with a password" to Regex("""postgres(?:ql)?://[^:\s/]+:(?!\$\{)[^@\s]{6,}@(?!localhost|127\.0\.0\.1|postgres[:/])"""),
            "private key" to Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
            "Stripe secret key" to Regex("""sk_(?:live|test)_[0-9A-Za-z]{10,}"""),
            "Resend key" to Regex("""re_[A-Za-z0-9]{8,}_[A-Za-z0-9]{8,}"""),
            "Gmail app password" to Regex("""SMTP_PASS\s*[=:]\s*[a-z]{4} ?[a-z]{4} ?[a-z]{4} ?[a-z]{4}"""),
        )
        val problems = mutableListOf<String>()
        files.forEach { f ->
            val path = rel(f)
            if (Regex("""(^|/)\.env(\.|$)""").containsMatchIn(path) && !path.endsWith(".env.example")) problems += "$path: .env files must not be committed. Keep secrets in .env (ignored) or the host's settings."
            if (f.length() > 2_000_000 || f.extension in setOf("jar", "png", "jpg", "ico", "woff2")) return@forEach
            val text = runCatching { f.readText() }.getOrNull() ?: return@forEach
            patterns.forEach { (what, re) -> if (re.containsMatchIn(text)) problems += "$path: looks like a $what. Remove it and rotate the secret." }
        }
        check("No secrets in git.", problems)
    }
}
