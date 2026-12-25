package com.ansu.ai.data

import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.data.memory.MemoryExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryExtractorTest {

    private val nowMs = 1_760_000_000_000L
    private val dayMs = 86_400_000L

    @Test
    fun extractsRememberThatDirectiveWithInferredCategory() {
        val items = MemoryExtractor.extract(
            text = "Remember that I prefer dark mode and concise replies.",
            nowMs = nowMs
        )

        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("preference", item.category)
        assertEquals("I prefer dark mode and concise replies", item.content)
        assertTrue(item.tags.contains("preference"))
        assertTrue(item.tags.contains("dark"))
        assertTrue(item.tags.contains("mode"))
        assertEquals(nowMs, item.createdAtMs)
        assertEquals(nowMs, item.updatedAtMs)
    }

    @Test
    fun extractsNameAndCallMeAsIdentity() {
        val nameItems = MemoryExtractor.extract("My name is Aarav Sharma.", nowMs)
        assertEquals(1, nameItems.size)
        assertEquals("identity", nameItems.first().category)
        assertEquals("User's name is Aarav Sharma", nameItems.first().content)
        assertTrue(nameItems.first().tags.contains("aarav"))

        val nicknameItems = MemoryExtractor.extract("Please call me Ravi!", nowMs)
        assertEquals(1, nicknameItems.size)
        assertEquals("identity", nicknameItems.first().category)
        assertEquals("User prefers to be called Ravi", nicknameItems.first().content)
        assertTrue(nicknameItems.first().tags.contains("ravi"))
    }

    @Test
    fun ignoresNonIdentityCallMePhrases() {
        assertTrue(MemoryExtractor.extract("Call me back later").isEmpty())
        assertTrue(MemoryExtractor.extract("Call me tomorrow").isEmpty())
    }

    @Test
    fun extractsPreferenceLocationFavoriteAndDontForget() {
        val pref = MemoryExtractor.extract("I prefer concise bullet points.")
        assertEquals(1, pref.size)
        assertEquals("preference", pref.first().category)
        assertEquals("User prefers concise bullet points", pref.first().content)

        val loc = MemoryExtractor.extract("I live in Bengaluru, India.")
        assertEquals(1, loc.size)
        assertEquals("location", loc.first().category)
        assertEquals("User lives in Bengaluru, India", loc.first().content)

        val fav = MemoryExtractor.extract("My favourite language is Kotlin.")
        assertEquals(1, fav.size)
        assertEquals("preference", fav.first().category)
        assertEquals("User's favorite language is Kotlin", fav.first().content)

        val reminder = MemoryExtractor.extract("Don't forget my flight is on Friday.")
        assertEquals(1, reminder.size)
        assertEquals("reminder", reminder.first().category)
        assertEquals("my flight is on Friday", reminder.first().content)
    }

    @Test
    fun extractsMultipleFactsFromCompoundMessage() {
        val items = MemoryExtractor.extract(
            "My name is Ansh, and I live in Mumbai. Also I'm allergic to peanuts."
        )

        assertEquals(3, items.size)
        assertEquals(setOf("identity", "location", "health"), items.map { it.category }.toSet())
    }

    @Test
    fun allowsPoliteRememberQuestionButSkipsRegularQuestions() {
        assertTrue(MemoryExtractor.extract("What is my name?").isEmpty())
        assertTrue(MemoryExtractor.extract("Do you remember my favorite color?").isEmpty())
        assertTrue(MemoryExtractor.extract("Open YouTube and search for Kotlin").isEmpty())

        val polite = MemoryExtractor.extract("Can you remember that I prefer metric units?")
        assertEquals(1, polite.size)
        assertEquals("preference", polite.first().category)
        assertEquals("I prefer metric units", polite.first().content)
    }

    @Test
    fun extractsDontForgetToDirectiveCleanly() {
        val items = MemoryExtractor.extract("Hey Ansu, don't forget to buy coffee beans.")
        assertEquals(1, items.size)
        assertEquals("reminder", items.first().category)
        assertEquals("buy coffee beans", items.first().content)
    }

    @Test
    fun relevanceScoringPrioritizesDirectOverlapOverUnrelatedPinned() {
        val matching = MemoryItem(
            id = "1",
            category = "preference",
            content = "User's favorite programming language is Kotlin",
            tags = listOf("preference", "kotlin", "programming"),
            pinned = false,
            createdAtMs = nowMs - 5 * dayMs,
            updatedAtMs = nowMs - 5 * dayMs
        )
        val unrelatedPinned = MemoryItem(
            id = "2",
            category = "location",
            content = "User lives in Bengaluru",
            tags = listOf("location", "bengaluru"),
            pinned = true,
            createdAtMs = nowMs,
            updatedAtMs = nowMs
        )

        val matchScore = MemoryExtractor.scoreRelevance("kotlin", matching, nowMs)
        val unrelatedScore = MemoryExtractor.scoreRelevance("kotlin", unrelatedPinned, nowMs)

        assertTrue(
            "Expected matching ($matchScore) > unrelatedPinned ($unrelatedScore)",
            matchScore > unrelatedScore
        )
    }

    @Test
    fun relevanceScoringAppliesPinnedAndRecencyBoostsForEqualMatches() {
        val oldUnpinned = MemoryItem(
            id = "old",
            category = "preference",
            content = "User prefers dark mode",
            tags = listOf("preference", "dark", "mode"),
            pinned = false,
            createdAtMs = nowMs - 30 * dayMs,
            updatedAtMs = nowMs - 30 * dayMs
        )
        val recentUnpinned = oldUnpinned.copy(
            id = "recent",
            createdAtMs = nowMs - 1 * dayMs,
            updatedAtMs = nowMs - 1 * dayMs
        )
        val oldPinned = oldUnpinned.copy(
            id = "pinned",
            pinned = true
        )

        val scoreOld = MemoryExtractor.scoreRelevance("dark mode", oldUnpinned, nowMs)
        val scoreRecent = MemoryExtractor.scoreRelevance("dark mode", recentUnpinned, nowMs)
        val scorePinned = MemoryExtractor.scoreRelevance("dark mode", oldPinned, nowMs)

        assertTrue("Expected recent ($scoreRecent) > old ($scoreOld)", scoreRecent > scoreOld)
        assertTrue("Expected pinned ($scorePinned) > recent ($scoreRecent)", scorePinned > scoreRecent)
    }

    @Test
    fun rankRelevantSupportsNonContiguousTokensPrefixAndLimit() {
        val coffee = MemoryItem(
            id = "1",
            category = "preference",
            content = "User lives in Bengaluru and loves filter coffee",
            tags = listOf("preference", "bengaluru", "coffee"),
            pinned = false,
            updatedAtMs = nowMs - 2 * dayMs
        )
        val pref = MemoryItem(
            id = "2",
            category = "preference",
            content = "User prefers keyboard shortcuts",
            tags = listOf("preference", "keyboard"),
            pinned = false,
            updatedAtMs = nowMs
        )
        val unrelated = MemoryItem(
            id = "3",
            category = "health",
            content = "User is allergic to shellfish",
            tags = listOf("health", "shellfish"),
            pinned = true,
            updatedAtMs = nowMs
        )

        val multiWord = MemoryExtractor.rankRelevant(
            query = "coffee bengaluru",
            items = listOf(unrelated, pref, coffee),
            limit = 5,
            nowMs = nowMs
        )
        assertEquals(listOf("1"), multiWord.map { it.id })

        val prefixMatch = MemoryExtractor.rankRelevant(
            query = "pref",
            items = listOf(unrelated, coffee, pref),
            limit = 1,
            nowMs = nowMs
        )
        assertEquals(1, prefixMatch.size)
        assertTrue(MemoryExtractor.hasLexicalMatch("pref", pref))
        assertFalse(MemoryExtractor.hasLexicalMatch("coffee", unrelated))
    }

    @Test
    fun rankRelevantWithBlankQueryOrdersByPinnedThenRecency() {
        val oldPinned = MemoryItem(
            id = "old_pinned",
            category = "identity",
            content = "User's name is Ansh",
            pinned = true,
            updatedAtMs = nowMs - 60 * dayMs
        )
        val newUnpinned = MemoryItem(
            id = "new_unpinned",
            category = "preference",
            content = "User likes jazz",
            pinned = false,
            updatedAtMs = nowMs
        )
        val oldUnpinned = MemoryItem(
            id = "old_unpinned",
            category = "location",
            content = "User lives in Delhi",
            pinned = false,
            updatedAtMs = nowMs - 10 * dayMs
        )

        val ranked = MemoryExtractor.rankRelevant(
            query = "   ",
            items = listOf(oldUnpinned, newUnpinned, oldPinned),
            limit = 10,
            nowMs = nowMs
        )
        assertEquals(listOf("old_pinned", "new_unpinned", "old_unpinned"), ranked.map { it.id })
    }

    @Test
    fun formatForPromptProducesCleanBulletLines() {
        val formatted = MemoryExtractor.formatForPrompt(
            listOf(
                MemoryItem(id = "1", category = "identity", content = "User's name is Ansh", pinned = true),
                MemoryItem(id = "2", category = "location", content = "User lives in Pune", pinned = false)
            )
        )

        assertEquals(
            "- [pinned] (identity) User's name is Ansh\n- (location) User lives in Pune",
            formatted
        )
        assertEquals("", MemoryExtractor.formatForPrompt(emptyList()))
    }
}
