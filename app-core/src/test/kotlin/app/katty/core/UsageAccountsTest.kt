package app.katty.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class UsageAccountsTest {
    private val base = mapOf("HOME" to "/home/romain", "CLAUDE_CONFIG_DIR" to "/home/romain/.claude", "ANTHROPIC_API_KEY" to "sk-secret")

    private fun resolved(name: String, variables: Map<String, String> = emptyMap(), unset: Set<String> = emptySet()) =
        EnvironmentResolution.Resolved(name, EnvironmentChange(variables, unset), emptyList(), emptyList())

    private val environments: Map<String, EnvironmentResolution> = mapOf(
        "koin" to resolved("koin", mapOf("CLAUDE_CONFIG_DIR" to "/home/romain/.claude-koin"), setOf("ANTHROPIC_API_KEY")),
        "kodein" to resolved("kodein", mapOf("CLAUDE_CONFIG_DIR" to "/home/romain/.claude-kodein"), setOf("ANTHROPIC_API_KEY")),
        "java" to resolved("java", mapOf("JAVA_HOME" to "/jdk")),
    )

    private val resolve: (String?) -> EnvironmentResolution = { name -> if (name == null) EnvironmentResolution.Standard else environments[name] ?: EnvironmentResolution.Missing(name) }

    private fun accounts(agent: Agent, vararg inUse: String?) = usageAccounts(agent, inUse.toList(), resolve, base).map { it.environments }

    @Test
    fun anAgentIsReadForEachAccountThatItsVariablesChooseStandardFirstThenByName() {
        assertEquals(listOf(listOf(null), listOf("kodein"), listOf("koin")), accounts(Agent.CLAUDE, "koin", "kodein", null))
    }

    @Test
    fun environmentsThatLeadToTheSameAccountAreReadOnceAndShownTogether() {
        // `java` does not touch what Claude Code chooses its account with: it is Standard's.
        assertEquals(listOf(listOf(null, "java"), listOf("koin")), accounts(Agent.CLAUDE, "java", "koin", null))
        // Codex is chosen by other variables than the ones the environments set: it has one account.
        assertEquals(listOf(listOf(null, "kodein", "koin")), accounts(Agent.CODEX, "koin", "kodein", null))
    }

    // Copilot CLI's spend is in the database of its folder: an environment that moves it (COPILOT_HOME) is read on its own.
    @Test
    fun copilotIsReadForEachOfItsFolders() {
        val copilot = mapOf("koin" to resolved("koin", mapOf("COPILOT_HOME" to "/home/romain/.copilot-koin")), "java" to resolved("java", mapOf("JAVA_HOME" to "/jdk")))
        val accounts = usageAccounts(Agent.COPILOT, listOf("java", "koin", null), { name -> if (name == null) EnvironmentResolution.Standard else copilot.getValue(name) }, base)

        assertEquals(listOf(listOf(null, "java"), listOf("koin")), accounts.map { it.environments })
    }

    @Test
    fun anAgentWhoseUsageDoesNotDependOnTheAccountIsReadOnce() {
        assertEquals(listOf(listOf(null, "kodein", "koin")), accounts(Agent.OPENCODE, null, "kodein", "koin"))
    }

    @Test
    fun anEnvironmentThatHasNoFileIsStandardAndHasNoNameOfItsOwn() {
        assertEquals(listOf(listOf(null)), accounts(Agent.CLAUDE, "ghost", null))
        assertEquals(listOf(listOf(null), listOf("koin")), accounts(Agent.CLAUDE, "koin", "ghost"), "Standard comes first even when only a missing environment leads to it")
    }

    @Test
    fun takingAVariableOutChangesTheAccountToo() {
        val withoutKey = resolved("nokey", unset = setOf("ANTHROPIC_API_KEY"))
        val keyOnly = usageAccounts(Agent.CLAUDE, listOf(null, "nokey"), { if (it == null) EnvironmentResolution.Standard else withoutKey }, base)

        assertEquals(listOf(listOf(null), listOf("nokey")), keyOnly.map { it.environments })
    }

    @Test
    fun anEmptyValueIsNotNoValue() {
        val empty = UsageAccountKey.of(setOf("ANTHROPIC_API_KEY"), EnvironmentChange(mapOf("ANTHROPIC_API_KEY" to ""), emptySet()), emptyMap())
        val none = UsageAccountKey.of(setOf("ANTHROPIC_API_KEY"), EnvironmentChange.NONE, emptyMap())

        assertNotEquals(empty, none)
    }

    @Test
    fun theAccountIsReadWithWhatItsFirstEnvironmentChanges() {
        val account = usageAccounts(Agent.CODEX, listOf("kodein", "koin"), resolve, base).single()

        assertEquals("/home/romain/.claude-kodein", account.change.variables["CLAUDE_CONFIG_DIR"])
    }

    @Test
    fun theKeyOfAnAccountSaysNothingOfTheValuesThatChooseIt() {
        val key = usageAccounts(Agent.CLAUDE, listOf(null), resolve, base).single().key

        assertFalse("sk-secret" in key.toString())
        assertEquals("UsageAccountKey", key.toString())
        assertTrue("sk-secret" !in usageAccounts(Agent.CLAUDE, listOf(null), resolve, base).single().change.toString())
    }

    private var counter = 0
    private val store = KattyStore(newId = { "id${counter++}" })
    private val state get() = store.state.value

    @Test
    fun theUsageIsReadForTheEnvironmentsOfTheWorkspacesThatTheFilterShows() {
        val api = store.addProject("/dev/api")
        store.setWorkspacesEnvironment(state.projects.single { it.id == api }.workspaces.map { it.id }.toSet(), "kodein")
        store.addWorkspace(api)
        store.setWorkspacesEnvironment(setOf(state.projects.single { it.id == api }.workspaces.last().id), "koin")
        val web = store.addProject("/dev/web")
        store.setWorkspacesEnvironment(state.projects.single { it.id == web }.workspaces.map { it.id }.toSet(), null)
        store.addWorkspace(web)

        assertEquals(listOf("kodein", "koin", null), state.environmentsInUse(EnvironmentFilter.NONE), "Each once")
        assertEquals(listOf("kodein", null), state.environmentsInUse(EnvironmentFilter().toggled("koin")))
        assertEquals(listOf("kodein", "koin"), state.environmentsInUse(EnvironmentFilter().toggled(null)))
        assertEquals(emptyList(), state.environmentsInUse(EnvironmentFilter(hidden = setOf("kodein", "koin"), standardHidden = true)), "Nothing is read when the filter hides them all")
    }

    @Test
    fun withNoWorkspaceTheUsageIsReadForStandard() {
        assertEquals(listOf(null), KattyState().environmentsInUse(EnvironmentFilter.NONE))
        assertEquals(emptyList(), KattyState().environmentsInUse(EnvironmentFilter(standardHidden = true)))
    }
}
