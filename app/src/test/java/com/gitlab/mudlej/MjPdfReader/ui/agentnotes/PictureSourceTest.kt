// Written for Thoughts. License is GPLv3.

package com.gitlab.mudlej.MjPdfReader.ui.agentnotes

import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test

/** A phone photo for a note (6 Dec 2026): upright, as sharp as the glasses' high tier, never enlarged. */
class PictureSourceTest {
    @Test fun aPhonePhotoIsTurnedUprightAndFittedIntoTheGlassesSize() {
        // A 12.5 MP photo stored sideways (portrait): shown 3060 wide, fitted to 3264 on its longer side.
        assertEquals(2448 to 3264, PictureSource.uprightSize(4080, 3060, ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(3264 to 2448, PictureSource.uprightSize(4080, 3060, ExifInterface.ORIENTATION_NORMAL))
        // Small photos keep their size.
        assertEquals(1440 to 1088, PictureSource.uprightSize(1440, 1088, ExifInterface.ORIENTATION_NORMAL))
        assertEquals(1088 to 1440, PictureSource.uprightSize(1440, 1088, ExifInterface.ORIENTATION_ROTATE_270))
    }
}
