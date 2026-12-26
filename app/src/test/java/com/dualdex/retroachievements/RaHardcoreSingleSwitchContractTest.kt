package com.dualdex.retroachievements

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Hardcore must be one switch. These checks are structural, so a new assist that forgets the policy,
 * gains its own flag, or is missing from the companion's locked list fails here. They do not prove that
 * every call site is guarded; the coordinator, rewind, and save tests cover the actual refusals.
 */
class RaHardcoreSingleSwitchContractTest {

    /** Every `may*` capability on the policy, found by reflection so new ones are covered too. */
    private val capabilities: Map<String, (RaHardcorePolicy) -> Boolean> =
        RaHardcorePolicy::class.java.methods
            .filter { it.name.startsWith("getMay") && it.parameterCount == 0 }
            .associate { method ->
                method.name.removePrefix("get").replaceFirstChar(Char::lowercase) to
                    { policy: RaHardcorePolicy -> method.invoke(policy) as Boolean }
            }

    @Test
    fun everyCapabilityFlipsWithTheSingleSwitch() {
        assertEquals(
            setOf(
                "mayUseCheats", "mayLoadSaveState", "mayAutoResumeState", "mayUseRewind",
                "mayUseInteractiveBattleControls", "mayUseTouchTurbo"
            ),
            capabilities.keys
        )
        for ((name, read) in capabilities) {
            assertTrue("$name must be allowed in Softcore", read(RaHardcorePolicy(isHardcoreActive = false)))
            assertFalse("$name must be locked in Hardcore", read(RaHardcorePolicy(isHardcoreActive = true)))
        }
    }

    @Test
    fun policyStoresNothingButTheSwitch() {
        val fields = RaHardcorePolicy::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
            .map { it.name }
        assertEquals(listOf("isHardcoreActive"), fields)
    }

    @Test
    fun companionListsExactlyTheCapabilitiesThePolicyLocks() {
        // By property name, not value: all capabilities flip together, so equal results prove nothing.
        val listed = RaHardcoreAssist.values().map { it.capability.name }
        assertEquals("two assists share a capability: $listed", listed.size, listed.toSet().size)
        assertEquals(capabilities.keys, listed.toSet())
        assertEquals(RaHardcoreAssist.values().toList(), RaHardcorePolicy(true).lockedAssists)
        assertEquals(emptyList<RaHardcoreAssist>(), RaHardcorePolicy(false).lockedAssists)
    }

    @Test
    fun productionCodeUsesThePolicyInsteadOfItsOwnHardcoreFlag() {
        val root = mainSourceRoot()
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it.readText().replace(COMMENTS, "") }
            .filterNot { (path, _) -> path.startsWith("retroachievements/") }
            .toList()
        assertTrue("source scan found too few files", files.size > 50)

        // Only the coordinator publishes policies; everything else reads the published one.
        assertEquals(
            listOf("emulator/LibretroCoreCoordinator.kt"),
            files.filter { (_, code) -> Regex("""\bRaHardcorePolicy\(""").containsMatchIn(code) }.map { it.first }
        )
        // The raw switch is for publishing and wording. A gate reads a may* capability.
        assertEquals(
            listOf(
                "companion/ui/AchievementsScreenView.kt",
                "companion/ui/DiagnosticsInspectorModel.kt",
                "emulator/LibretroCoreCoordinator.kt"
            ),
            files.filter { (_, code) -> "isHardcoreActive" in code }.map { it.first }.sorted()
        )
        for (name in capabilities.keys) {
            assertTrue(
                "$name is never read outside the companion UI",
                files.any { (path, code) -> !path.startsWith("companion/ui/") && ".$name" in code }
            )
        }
    }

    private companion object {
        /** A mention in a comment is not a use. */
        val COMMENTS = Regex("""/\*[\s\S]*?\*/|(?<!:)//.*""")
    }

    private fun mainSourceRoot(): File =
        listOf("src/main/java/com/dualdex", "app/src/main/java/com/dualdex").map(::File)
            .firstOrNull { it.isDirectory } ?: throw AssertionError("cannot locate main sources")
}
