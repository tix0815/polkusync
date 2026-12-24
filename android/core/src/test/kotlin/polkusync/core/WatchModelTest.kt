package polkusync.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchModelTest {
    @Test
    fun onlyTheTestedModelIsWrittenTo() {
        for (name in listOf("Suunto 9 123456789012", "Suunto 9 Baro 123456789012", "Suunto 9 1234A6789012")) assertTrue(writesKnownFor(name), name)
        for (name in listOf(null, "", "Suunto 9", "Suunto 9 Peak 123456", "Suunto 9 Peak Pro 123456", "Suunto 5 123456", "Suunto Race 123456")) {
            assertFalse(writesKnownFor(name), "$name")
        }
    }
}
