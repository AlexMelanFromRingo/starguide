package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Test
import starguide.app.data.LocationFailure
import starguide.app.data.LocationPermissionException
import starguide.app.settings.GpsError
import starguide.app.settings.formatCoordinate
import starguide.app.settings.gpsErrorOf
import starguide.app.settings.parseCoordinate
import java.util.Locale

class LocationDialogTest {
    @Test
    fun gpsErrorsMapToTypedReasonsNotMessages() {
        assertEquals(GpsError.PERMISSION, gpsErrorOf(LocationPermissionException()))
        assertEquals(GpsError.PERMISSION, gpsErrorOf(SecurityException("raw")))
        assertEquals(GpsError.DISABLED, gpsErrorOf(LocationFailure(LocationFailure.Reason.DISABLED)))
        assertEquals(GpsError.NO_SERVICE, gpsErrorOf(LocationFailure(LocationFailure.Reason.NO_SERVICE)))
        assertEquals(GpsError.NO_SIGNAL, gpsErrorOf(LocationFailure(LocationFailure.Reason.NO_SIGNAL)))
        assertEquals(GpsError.UNKNOWN, gpsErrorOf(IllegalStateException("нечто по-русски")))
    }

    @Test
    fun coordinatePrefillUsesLocaleSeparatorAndParsesBack() {
        val ru = Locale.forLanguageTag("ru")
        assertEquals("50,45", formatCoordinate(50.4500, ru))
        assertEquals("50.45", formatCoordinate(50.4500, Locale.ENGLISH))
        assertEquals("30,5234", formatCoordinate(30.52341, Locale.forLanguageTag("uk")))
        for (l in listOf(ru, Locale.ENGLISH, Locale.forLanguageTag("uk"))) {
            assertEquals(-33.8688, parseCoordinate(formatCoordinate(-33.8688, l), 90.0)!!, 1e-9)
        }
        // обе записи принимаются
        assertEquals(50.45, parseCoordinate("50.45", 90.0)!!, 1e-9)
        assertEquals(50.45, parseCoordinate("50,45", 90.0)!!, 1e-9)
    }
}
