package eu.deersolutions.songdetector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongMatchTest {
    @Test fun matches() {
        assertTrue(SongMatch.matches("Mariah Carey · All I Want for Christmas Is You"))
        assertTrue(SongMatch.matches("ALL I WANT FOR CHRISTMAS IS YOU (Official Video)"))
        assertTrue(SongMatch.matches("Mariah Carey • All I Want For Christmas…"))
        assertTrue(SongMatch.matches("All I Want for Christmas Is You - Mariah Carey"))
    }

    @Test fun rejects() {
        assertFalse(SongMatch.matches("Last Christmas"))
        assertFalse(SongMatch.matches("All I Want for Christmas Is My Two Front Teeth"))
        assertFalse(SongMatch.matches("Mariah Carey · Fantasy"))
        assertFalse(SongMatch.matches(null))
    }
}
