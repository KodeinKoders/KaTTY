package app.katty.core

import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsageTest {
    // What `claude -p /usage --output-format json` printed on the machine of the owner (the text of `result`, in JSON).
    private val claudeOutput = """{"type":"result","subtype":"success","result":"You are currently using your subscription to power your Claude Code usage\n\nCurrent session: 26% used · resets Oct 15 at 5:49am (Europe/Paris)\nCurrent week (all models): 72% used · resets Oct 16 at 10:59am (Europe/Paris)\n\nWhat's contributing to your limits usage?\nApproximate, based on local sessions on this machine\n\nLast 24h · 1211 requests · 6 sessions\n  95% of your usage came from subagent-heavy sessions"}"""

    // And `agy -p /usage --output-format json --print-timeout 20s`.
    private val antigravityOutput = """{"conversation_id":"","status":"SUCCESS","response":"Gemini Models\tWeekly Limit Remaining\t83%\t2026-10-21T16:53:27Z\n","num_turns":0,"command":{"name":"usage","data":{"groups":[{"name":"Gemini Models","buckets":[{"id":"gemini-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":0.8302823901176453,"reset_time":"2026-10-21T16:53:27Z"}]},{"name":"Claude and GPT models","buckets":[{"id":"3p-weekly","name":"Weekly Limit Remaining","window":"weekly","remaining_fraction":1,"reset_time":"2026-10-21T23:17:05Z"}]}]}}}"""

    private val now = Instant.parse("2026-10-15T01:00:00Z")

    @Test
    fun readsTheTwoAllowancesOfClaude() {
        val reading = UsageParsers.claude(claudeOutput, now)!!

        assertEquals(Agent.CLAUDE, reading.agent)
        assertEquals(listOf("Session", "Week (all models)"), reading.windows.map { it.label })
        assertEquals(listOf(26, 72), reading.windows.map { it.percentUsed })
        // 5:49 in Paris, in summer time, is 03:49 UTC.
        assertEquals(Instant.parse("2026-10-15T03:49:00Z"), reading.windows[0].resetsAt)
        assertEquals(Instant.parse("2026-10-16T08:59:00Z"), reading.windows[1].resetsAt)
        assertEquals(72, reading.primary!!.percentUsed)
    }

    @Test
    fun readsTheAllowancesThatSayHowFarTheWindowIsBetweenThePercentAndTheReset() {
        // Claude Code now puts how far the window is between the percent and the reset (`3h 55m of 5h`, `day 4 of 7`), except on the line of a model.
        val output = """{"result":"You are currently using your subscription to power your Claude Code usage\n\nCurrent session: 3% used · 3h 55m of 5h · resets Oct 15 at 5:49am (Europe/Paris)\nCurrent week (all models): 35% used · day 4 of 7 · resets Oct 16 at 10:59am (Europe/Paris)\nCurrent week (Fable): 49% used · resets Oct 16 at 10:59am (Europe/Paris)\n\nWhat's contributing to your usage?"}"""

        val reading = UsageParsers.claude(output, now)!!

        assertEquals(listOf("Session", "Week (all models)", "Week (Fable)"), reading.windows.map { it.label })
        assertEquals(listOf(3, 35, 49), reading.windows.map { it.percentUsed })
        assertEquals(Instant.parse("2026-10-15T03:49:00Z"), reading.windows[0].resetsAt)
        assertEquals(Instant.parse("2026-10-16T08:59:00Z"), reading.windows[1].resetsAt)
        assertEquals(Instant.parse("2026-10-16T08:59:00Z"), reading.windows[2].resetsAt)
    }

    @Test
    fun aResetThatHasNoDayIsTheNextTimeTheClockSaysSo() {
        // 5:49am in Paris: 03:49 UTC, which is after 01:00; and 12:00am is the next midnight.
        assertEquals(Instant.parse("2026-10-15T03:49:00Z"), UsageParsers.parseReset("5:49am (Europe/Paris)", now))
        assertEquals(Instant.parse("2026-10-15T22:00:00Z"), UsageParsers.parseReset("12am (Europe/Paris)", now))
        assertEquals(Instant.parse("2026-10-16T01:00:00Z"), UsageParsers.parseReset("1am (UTC)", now))
        assertEquals(Instant.parse("2026-10-15T13:00:00Z"), UsageParsers.parseReset("1pm (UTC)", now))
    }

    @Test
    fun aResetThatIsNotUnderstoodIsNoReset() {
        assertNull(UsageParsers.parseReset("tomorrow", now))
        assertNull(UsageParsers.parseReset("5:49am (Nowhere/Land)", now))
    }

    @Test
    fun aDateEarlierThanNowIsNextYear() {
        assertEquals(Instant.parse("2027-01-05T09:00:00Z"), UsageParsers.parseReset("Jan 5 at 9am (UTC)", Instant.parse("2026-10-15T01:00:00Z")))
    }

    @Test
    fun anAllowanceWithoutAResetIsStillAReading() {
        val reading = UsageParsers.claude("""{"result":"Current session: 5% used"}""", now)!!

        assertEquals(5, reading.windows.single().percentUsed)
        assertNull(reading.windows.single().resetsAt)
    }

    @Test
    fun anOutputThatHasNoAllowanceIsNoReading() {
        assertNull(UsageParsers.claude("""{"result":"You are using an API key: there are no limits to show."}""", now))
        assertNull(UsageParsers.claude("not json", now))
        assertNull(UsageParsers.claude("""{"result": 5}""", now))
        assertNull(UsageParsers.claude("", now))
    }

    @Test
    fun readsTheQuotaOfAntigravityAsWhatIsUsed() {
        val reading = UsageParsers.antigravity(antigravityOutput)!!

        assertEquals(Agent.ANTIGRAVITY, reading.agent)
        assertEquals(listOf("Gemini Models", "Claude and GPT models"), reading.windows.map { it.label })
        assertEquals(listOf(17, 0), reading.windows.map { it.percentUsed })
        assertEquals(Instant.parse("2026-10-21T16:53:27Z"), reading.windows[0].resetsAt)
        assertEquals("Gemini Models", reading.primary!!.label)
    }

    @Test
    fun anOutputOfAntigravityThatIsNotAQuotaIsNoReading() {
        assertNull(UsageParsers.antigravity("""{"status":"SUCCESS","response":"hello"}"""))
        assertNull(UsageParsers.antigravity("nothing"))
    }

    @Test
    fun readsTheRateLimitsOfCodex() {
        val result = Json.parseToJsonElement("""{"rateLimits":{"primary":{"usedPercent":41.4,"windowDurationMins":300,"resetsAt":1792000000},"secondary":{"usedPercent":7,"windowDurationMins":10080,"resetsAt":1792500000}}}""")

        val reading = UsageParsers.codex(result)!!

        assertEquals(Agent.CODEX, reading.agent)
        assertEquals(listOf("Session", "Week"), reading.windows.map { it.label })
        assertEquals(listOf(41, 7), reading.windows.map { it.percentUsed })
        assertEquals(Instant.ofEpochSecond(1792000000), reading.windows[0].resetsAt)
    }

    @Test
    fun aWindowOfAnotherLengthIsNamedByIt() {
        val result = Json.parseToJsonElement("""{"rateLimits":{"primary":{"usedPercent":1,"windowDurationMins":120},"secondary":{"usedPercent":2,"windowDurationMins":45}}}""")

        assertEquals(listOf("2 h", "45 min"), UsageParsers.codex(result)!!.windows.map { it.label })
    }

    @Test
    fun noRateLimitsIsNoReading() {
        assertNull(UsageParsers.codex(Json.parseToJsonElement("""{"rateLimits":null}""")))
        assertNull(UsageParsers.codex(Json.parseToJsonElement("""{}""")))
    }

    @Test
    fun theTimeToTheResetIsToldInTheTwoLargestUnits() {
        val base = Instant.parse("2026-10-15T00:00:00Z")
        assertEquals("53 minutes", resetsIn(base, base.plusSeconds(53 * 60)))
        assertEquals("1 minute", resetsIn(base, base.plusSeconds(60)))
        assertEquals("2 hours 10 minutes", resetsIn(base, base.plusSeconds((2 * 60 + 10) * 60)))
        assertEquals("5 hours", resetsIn(base, base.plusSeconds(5 * 3600)))
        assertEquals("3 days 4 hours", resetsIn(base, base.plusSeconds((3 * 24 + 4) * 3600)))
        assertEquals("11 days", resetsIn(base, base.plusSeconds(11 * 24 * 3600)))
        assertEquals("0 minutes", resetsIn(base, base.minusSeconds(100)))
        assertNull(resetsIn(base, null))
    }

    @Test
    fun theVersionOfAntigravityThatCanAnswerForFree() {
        assertTrue(AntigravityUsageSource.isAtLeast("1.3.5", AntigravityUsageSource.MINIMUM))
        assertTrue(AntigravityUsageSource.isAtLeast("agy 1.1.11\n", AntigravityUsageSource.MINIMUM))
        assertTrue(AntigravityUsageSource.isAtLeast("2.0.0", AntigravityUsageSource.MINIMUM))
        assertFalse(AntigravityUsageSource.isAtLeast("1.1.10", AntigravityUsageSource.MINIMUM))
        assertFalse(AntigravityUsageSource.isAtLeast("0.9.99", AntigravityUsageSource.MINIMUM))
        assertFalse(AntigravityUsageSource.isAtLeast("no version", AntigravityUsageSource.MINIMUM))
    }

    // What a Claude Code 2.1.333 kept in `.claude.json` (`cachedUsageUtilization`) for the answer whose text is [claudeTextOfTheSameAnswer]: the
    // limits, and some of the many other keys that it has, which are not read.
    private val claudeConfig = """
        {"oauthAccount": {"accountUuid": "acc-1", "billingType": "stripe_subscription"},
         "cachedUsageUtilization": {"fetchedAtMs": 1796225750898, "accountUuid": "acc-1", "utilization": {
           "five_hour": {"utilization": 6, "utilization_precise": 5.5, "resets_at": "2026-12-02T18:50:00.801078+00:00"},
           "seven_day_opus": null, "tangelo": null,
           "limits": [
             {"kind": "session", "group": "session", "percent": 6, "severity": "normal", "resets_at": "2026-12-02T18:50:00.947639+00:00", "scope": null, "is_active": false, "percent_precise": 6},
             {"kind": "weekly_all", "group": "weekly", "percent": 12, "severity": "normal", "resets_at": "2026-12-04T09:00:00.947661+00:00", "scope": null, "is_active": true, "percent_precise": 11.8},
             {"kind": "weekly_scoped", "group": "weekly", "percent": 0, "severity": "normal", "resets_at": "2026-12-04T09:00:00+00:00", "scope": {"model": {"id": null, "display_name": "Fable"}, "surface": null}, "is_active": false, "percent_precise": 0}
           ]}}}
    """.trimIndent()

    private val claudeTextOfTheSameAnswer = """{"result":"You are currently using your subscription to power your Claude Code usage\n\nCurrent session: 6% used · resets Dec 2 at 7:50pm (Europe/Paris)\nCurrent week (all models): 12% used · resets Dec 4 at 10am (Europe/Paris)\nCurrent week (Fable): 0% used · resets Dec 4 at 10am (Europe/Paris)\n"}"""

    // The labels are the text's, which the limits that the user hides are kept by; the resets are the instants, where the text has minutes.
    @Test
    fun claudesKeptAnswerHasTheLimitsOfTheText() {
        val kept = UsageParsers.claudeCache(claudeConfig, notBefore = 1_796_225_700_000)!!
        val text = UsageParsers.claude(claudeTextOfTheSameAnswer, Instant.parse("2026-12-02T15:00:00Z"))!!

        assertEquals(text.windows.map { it.label to it.percentUsed }, kept.windows.map { it.label to it.percentUsed })
        assertEquals(listOf("Session", "Week (all models)", "Week (Fable)"), kept.windows.map { it.label })
        assertEquals(
            listOf(Instant.parse("2026-12-02T18:50:00.947639Z"), Instant.parse("2026-12-04T09:00:00.947661Z"), Instant.parse("2026-12-04T09:00:00Z")),
            kept.windows.map { it.resetsAt },
        )
        assertEquals(text.windows.map { it.resetsAt!!.epochSecond / 60 }, kept.windows.map { it.resetsAt!!.epochSecond / 60 })
    }

    @Test
    fun claudesKeptAnswerIsNotReadWhenItIsNotThisReadingsOrNotAsExpected() {
        assertNull(UsageParsers.claudeCache(claudeConfig, notBefore = 1_796_225_750_899), "Fetched before the reading")
        assertNull(UsageParsers.claudeCache(claudeConfig.replace("\"accountUuid\": \"acc-1\", \"billingType", "\"accountUuid\": \"acc-2\", \"billingType"), 0), "Another account is logged in")
        assertNull(UsageParsers.claudeCache(claudeConfig.take(200), 0), "A file that is being written")
        assertNull(UsageParsers.claudeCache("""{"oauthAccount": {"accountUuid": "acc-1"}}""", 0), "Nothing kept")
        assertNull(UsageParsers.claudeCache("""{"oauthAccount": {"accountUuid": "acc-1"}, "cachedUsageUtilization": {"fetchedAtMs": 1, "accountUuid": "acc-1", "utilization": {"limits": []}}}""", 0), "No limit")
    }

    // A limit whose label cannot be made as the text says it is left out of what the file gives: the text has it.
    @Test
    fun aLimitOfANewKindIsLeftOutOfTheKeptAnswer() {
        val labels = { config: String -> UsageParsers.claudeCache(config, 0)!!.windows.map { it.label } }

        assertEquals(listOf("Session", "Week (Fable)"), labels(claudeConfig.replace("\"weekly_all\"", "\"weekly_new_kind\"")))
        assertEquals(listOf("Session", "Week (all models)"), labels(claudeConfig.replace("\"surface\": null", "\"surface\": {\"display_name\": \"Claude Code\"}")))
    }

    // The text says which limits there are, as it always did: a limit that Anthropic adds is shown with no change, the file only makes each exact.
    @Test
    fun theTextSaysWhichLimitsThereAreAndTheFileMakesThemExact() {
        val now = Instant.parse("2026-12-02T15:00:00Z")
        val text = UsageParsers.claude(
            claudeTextOfTheSameAnswer.replace("""\n"}""", """\nCurrent month (new): 3% used · resets Jan 1 at 1am (Europe/Paris)\n"}"""), now,
        )!!
        val kept = UsageParsers.claudeCache(claudeConfig.replace("\"weekly_scoped\"", "\"weekly_new_kind\""), 0)!!

        val reading = UsageParsers.claudeWithKept(text, kept)!!

        assertEquals(listOf("Session", "Week (all models)", "Week (Fable)", "Month (new)"), reading.windows.map { it.label })
        assertEquals(Instant.parse("2026-12-02T18:50:00.947639Z"), reading.windows[0].resetsAt, "Made exact by the file")
        assertEquals(text.windows[2], reading.windows[2], "Only in the text: as it says it")
        assertEquals(text.windows[3], reading.windows[3], "A new kind: as the text says it")
        assertEquals(kept, UsageParsers.claudeWithKept(null, kept), "The file alone when the text cannot be read")
        assertEquals(text, UsageParsers.claudeWithKept(text, null))
    }

    // A limit that only the file has is not shown: what is shown is what `/usage` says.
    @Test
    fun aLimitThatOnlyTheFileHasIsNotShown() {
        val text = UsageParsers.claude("""{"result":"Current session: 6% used · resets Dec 2 at 7:50pm (Europe/Paris)"}""", Instant.parse("2026-12-02T15:00:00Z"))
        val kept = UsageParsers.claudeCache(claudeConfig, 0)

        assertEquals(listOf("Session"), UsageParsers.claudeWithKept(text, kept)!!.windows.map { it.label })
    }
}
