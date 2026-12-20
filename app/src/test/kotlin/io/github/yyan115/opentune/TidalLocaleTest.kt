package io.github.yyan115.opentune

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class TidalLocaleTest {
    @Test fun joinsLanguageAndRegionTheWayTidalExpectsIt() {
        assertEquals("de_DE", tidalLocale(Locale.GERMANY))
        assertEquals("en_GB", tidalLocale(Locale.forLanguageTag("en-GB")))
        assertEquals("pt_BR", tidalLocale(Locale.forLanguageTag("pt-BR")))
    }

    @Test fun fillsTheRegionWhenTheDeviceLeavesItOut() {
        assertEquals("fr_US", tidalLocale(Locale.FRENCH))
        assertEquals("en_US", tidalLocale(Locale.ROOT))
    }
}
