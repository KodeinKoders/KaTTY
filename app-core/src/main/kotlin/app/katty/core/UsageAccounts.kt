package app.katty.core

import java.security.MessageDigest

/*
 * The accounts that the usage is read for. An agent is logged in to an account, and an environment of KaTTY may change which one (Claude Code's
 * `CLAUDE_CONFIG_DIR`, an API key…): the usage is read for each account that the environments in use lead to, once, and shown with the names of
 * the environments that lead to it.
 */

/**
 * The variables of the environment of a process that tell which account [agent] is logged in to. `HOME` is in all of them: it is where the agents
 * keep what they know of the account. An agent that reads no account (what it spent is in a database, and the same for every environment) has none.
 */
public fun accountVariables(agent: Agent): Set<String> = when (agent) {
    Agent.CLAUDE -> setOf("HOME", "CLAUDE_CONFIG_DIR", "ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_BASE_URL")
    Agent.CODEX -> setOf("HOME", "CODEX_HOME", "OPENAI_API_KEY")
    // Its spend is in the database of its folder, which COPILOT_HOME moves: one reading for each folder.
    Agent.COPILOT -> setOf("HOME", "COPILOT_HOME")
    Agent.ANTIGRAVITY, Agent.OMP -> setOf("HOME")
    else -> emptySet()
}

/**
 * Which account an agent is read for, told apart from the others by what it has in the variables that choose it ([accountVariables]).
 *
 * **The values are secrets** (an API key is one): it only keeps a digest of them, and says nothing in [toString].
 */
public class UsageAccountKey private constructor(private val digest: String) {
    override fun equals(other: Any?): Boolean = other is UsageAccountKey && digest == other.digest

    override fun hashCode(): Int = digest.hashCode()

    override fun toString(): String = "UsageAccountKey"

    public companion object {
        /** The only account of an agent that has no variable that chooses it. */
        public val SINGLE: UsageAccountKey = UsageAccountKey("")

        /**
         * The account that [variables] choose when the process has [base] with [change] made to it: what each has there, or that it has nothing (which is
         * not an empty value).
         */
        public fun of(variables: Set<String>, change: EnvironmentChange, base: Map<String, String>): UsageAccountKey {
            if (variables.isEmpty()) return SINGLE
            val effective = HashMap(base)
            change.applyTo(effective)
            val text = variables.sorted().joinToString("\u0000") { name -> effective[name]?.let { "$name=$it" } ?: "$name!" }
            return UsageAccountKey(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) })
        }
    }
}

/**
 * An account to read the usage of an agent for.
 *
 * @param environments The environments in use that lead to it, `null` for Standard (no environment, or one that has no file, which starts as it does):
 * Standard first, then by name.
 * @param change What it is read with: the one of its first environment.
 */
public class UsageAccount(public val key: UsageAccountKey, public val environments: List<String?>, public val change: EnvironmentChange)

/**
 * The accounts that [agent] has for the environments [inUse] (`null` for Standard), each once, in the order of their first environment: Standard, then
 * the names.
 *
 * @param resolve What an environment is, asked now: its file may have been edited.
 * @param base The environment that KaTTY was started with.
 */
public fun usageAccounts(agent: Agent, inUse: List<String?>, resolve: (String?) -> EnvironmentResolution, base: Map<String, String>): List<UsageAccount> {
    val variables = accountVariables(agent)
    val resolved = inUse.map { name ->
        val resolution = resolve(name)
        // An environment with no file starts as a standard one: it is its account, and it says no name that is not there.
        (if (resolution is EnvironmentResolution.Resolved) name else null) to resolution.change
    }
    val groups = LinkedHashMap<UsageAccountKey, MutableList<Pair<String?, EnvironmentChange>>>()
    for (entry in resolved.sortedWith(compareBy({ it.first != null }, { it.first }))) {
        groups.getOrPut(UsageAccountKey.of(variables, entry.second, base)) { mutableListOf() } += entry
    }
    return groups.map { (key, entries) -> UsageAccount(key, entries.map { it.first }.distinct(), entries.first().second) }
}

/**
 * What was read for an account.
 *
 * @param reading `null` when it could not be: the account is not logged in, or the command failed.
 */
public data class AccountUsage(val key: UsageAccountKey, val environments: List<String?>, val reading: UsageReading?)

/** What was read for an agent: its [accounts], in order. Several of them are told apart by the names of their environments. */
public data class AgentUsage(val accounts: List<AccountUsage>) {
    /** The accounts that were read. */
    val readings: List<AccountUsage> get() = accounts.filter { it.reading != null }

    /** Whether the agent has more than one account, even if only some were read: the narrow rail then tells them apart, Standard included. */
    val severalAccounts: Boolean get() = accounts.size > 1

    public companion object {
        /** An agent with one account, for Standard. */
        public fun of(reading: UsageReading): AgentUsage = AgentUsage(listOf(AccountUsage(UsageAccountKey.SINGLE, listOf(null), reading)))
    }
}

/**
 * The environments that the usage is read for: the ones of the workspaces that the [filter] shows (Standard is `null`), each once, or Standard
 * alone when there is no workspace. None when the filter hides them all.
 */
public fun KattyState.environmentsInUse(filter: EnvironmentFilter): List<String?> {
    val workspaces = projects.flatMap { it.workspaces }
    val names = if (workspaces.isEmpty()) listOf(null) else workspaces.map { it.environment }.distinct()
    return names.filter { filter.shows(it) }
}
