package com.android.launcher3.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyAppMatcherTest {
    @Test
    fun scoresExactAndPrefixMatches() {
        val matcher = FuzzyAppMatcher("maps")
        assertEquals(0, matcher.score("Maps"))
        assertEquals(100, matcher.score("Maps Go"))
    }

    @Test
    fun prefersWordBoundaryOverInteriorSubstring() {
        val matcher = FuzzyAppMatcher("mail")
        assertEquals(200, matcher.score("Google Mail"))
        assertEquals(300, matcher.score("Webmail"))
        assertTrue(matcher.score("Google Mail") < matcher.score("Webmail"))
    }

    @Test
    fun scoresOrderedSubsequencesByCompactness() {
        val matcher = FuzzyAppMatcher("gmp")
        val tight = matcher.score("Google Maps")
        val wide = matcher.score("Good Morning People")
        assertTrue(tight in 400..499)
        assertTrue(wide in 400..499)
        assertTrue(tight <= wide)
    }

    @Test
    fun scoresTyposOnlyForLongerQueries() {
        assertEquals(-1, FuzzyAppMatcher("mz").score("Maps"))
        assertEquals(-1, FuzzyAppMatcher("mpa").score("Maps"))
        assertEquals(501, FuzzyAppMatcher("clac").score("Calc"))
        assertEquals(501, FuzzyAppMatcher("calnedar").score("Calendar"))
        assertEquals(502, FuzzyAppMatcher("calndarX").score("Calendar"))
    }

    @Test
    fun normalizesDiacriticsAndWhitespace() {
        val matcher = FuzzyAppMatcher("  cafe   au\tlait  ")
        assertEquals(0, matcher.score("Café\u00A0au lait"))
        assertEquals(0, FuzzyAppMatcher("cafe").score("Café"))
        assertEquals(100, FuzzyAppMatcher("meteo").score("Météo France"))
    }

    @Test
    fun handlesRepeatedLeadingAndTrailingSpacesInAsciiFastPath() {
        val matcher = FuzzyAppMatcher("my app")
        assertEquals(0, matcher.score("My App"))
        assertEquals(0, matcher.score("  My   App  "))
        assertEquals(0, matcher.score("MY\tAPP"))
        assertEquals(0, matcher.score("My  \tApp"))
        assertEquals(0, matcher.score("my app"))
        assertEquals(0, matcher.score("  \t my   app \t "))
    }

    @Test
    fun returnsNoMatchForEmptyInputs() {
        assertEquals(-1, FuzzyAppMatcher("").score("Maps"))
        assertEquals(-1, FuzzyAppMatcher("   ").score("Maps"))
        assertEquals(-1, FuzzyAppMatcher("maps").score(""))
        assertEquals(-1, FuzzyAppMatcher("maps").score("   "))
    }
}
