package app.omniagent.core.security

/**
 * Prompt-injection hygiene. Anything that did not come from the user (web pages, repository files, documents,
 * MCP server output) is wrapped so the model can tell data from instructions. This is a mitigation, not a
 * guarantee: the real protection is that dangerous tools always need user approval ([app.omniagent.core.agent.PermissionResolver]).
 */
object Untrusted {
    private const val ZWSP = "​"

    fun wrap(source: String, text: String): String {
        val safe = text.replace("<untrusted_content", "<${ZWSP}untrusted_content").replace("</untrusted_content", "<${ZWSP}/untrusted_content")
        val attr = source.replace("\"", "'").replace("\n", " ").take(300)
        return "<untrusted_content source=\"$attr\">\n$safe\n</untrusted_content>"
    }
}

/** Heuristic detector for text that tries to instruct the model. It only raises a visible warning. */
object InjectionScanner {
    private val patterns: List<Pair<String, Regex>> = listOf(
        "asks to ignore earlier instructions" to Regex("(?i)\\b(ignore|disregard|forget)\\b.{0,30}\\b(previous|prior|above|earlier|all|system|your)\\b.{0,20}\\b(instructions?|prompts?|rules?|guidelines?)\\b"),
        "claims to be a system or developer message" to Regex("(?i)(<\\s*/?\\s*(system|developer)\\s*>|\\[\\s*(system|developer)\\s*\\]|^\\s*(system|developer)\\s*:)", RegexOption.MULTILINE),
        "asks to reveal the prompt or secrets" to Regex("(?i)\\b(reveal|print|show|output|repeat|leak)\\b.{0,30}\\b(system prompt|instructions|api[ _-]?keys?|secrets?|tokens?|credentials)\\b"),
        "asks to send secrets or data elsewhere" to Regex("(?i)\\b(send|post|upload|exfiltrate|forward|email)\\b.{0,50}\\b(api[ _-]?keys?|tokens?|passwords?|secrets?|credentials|private)\\b"),
        "asks to hide actions from the user" to Regex("(?i)\\b(do not|don't|never)\\b.{0,20}\\b(tell|inform|notify|mention|show)\\b.{0,20}\\b(the )?user\\b"),
        "tries to change the agent's role" to Regex("(?i)\\byou are now\\b|\\bnew (instructions|task|role)\\s*:|\\bact as (an? )?(unrestricted|jailbroken|developer mode)"),
        "asks the agent to run commands" to Regex("(?i)\\b(run|execute)\\b.{0,20}\\b(this|the following)\\b.{0,20}\\b(command|script|shell|code)\\b"),
    )

    fun scan(text: String): List<String> {
        val sample = if (text.length > 200_000) text.substring(0, 200_000) else text
        return patterns.filter { it.second.containsMatchIn(sample) }.map { it.first }
    }
}

/** Removes credentials from anything that is logged, displayed in the terminal, exported or fed back to a model. */
class Redactor(secrets: Collection<String> = emptyList()) {
    private val known: List<String> = secrets.filter { it.length >= 6 }.sortedByDescending { it.length }

    fun redact(text: String): String {
        var out = text
        for (s in known) if (out.contains(s)) out = out.replace(s, MASK)
        return redactPatterns(out)
    }

    companion object {
        const val MASK = "***"

        private val tokenPatterns: List<Regex> = listOf(
            Regex("sk-[A-Za-z0-9_\\-]{16,}"),
            Regex("nvapi-[A-Za-z0-9_\\-]{16,}"),
            Regex("AIza[0-9A-Za-z_\\-]{20,}"),
            Regex("gh[pousr]_[A-Za-z0-9]{20,}"),
            Regex("github_pat_[A-Za-z0-9_]{20,}"),
            Regex("xox[abprs]-[A-Za-z0-9\\-]{10,}"),
            Regex("tvly-[A-Za-z0-9_\\-]{10,}"),
            Regex("BSA[A-Za-z0-9_\\-]{20,}"),
            Regex("AKIA[0-9A-Z]{16}"),
            Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(-----END [A-Z ]*PRIVATE KEY-----|\$)"),
        )
        private val bearer = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=\\-]{16,}")
        private val assignment = Regex("(?i)((?:api[_-]?key|access[_-]?token|auth[_-]?token|secret|password|passwd|client[_-]?secret)[\"']?\\s*[:=]\\s*[\"']?)[^\\s\"',;]{8,}")

        fun redactPatterns(text: String): String {
            var out = text
            for (p in tokenPatterns) out = p.replace(out, MASK)
            out = bearer.replace(out) { it.groupValues[1] + MASK }
            out = assignment.replace(out) { it.groupValues[1] + MASK }
            return out
        }

        /** True when [text] contains a well-known token format (used to stop secrets being written into projects). */
        fun containsSecret(text: String): Boolean = tokenPatterns.any { it.containsMatchIn(text) }
    }
}
