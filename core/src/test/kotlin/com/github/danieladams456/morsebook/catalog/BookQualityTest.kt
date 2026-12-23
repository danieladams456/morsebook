package com.github.danieladams456.morsebook.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import morsebook.v1.Book

class BookQualityTest {
    @Test fun legacyCoverFlagDoesNotBecomeAScore() {
        // The old Book stored KNOWN_COVER as a varint of 1 in field 9.
        val legacy = Book.parseFrom(byteArrayOf(0x48, 1))
        assertFalse(legacy.hasQuality())
        assertEquals(0, legacy.quality)
    }
}
