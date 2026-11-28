package com.mephilia.gallery.ui

import android.system.ErrnoException
import android.system.OsConstants
import com.mephilia.gallery.ui.components.FailureCause
import com.mephilia.gallery.ui.components.failureCause
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.FileNotFoundException
import java.io.IOException

/** Errors are shown in plain words: the cause must be recognized, even when it's wrapped in another error. */
@RunWith(RobolectricTestRunner::class)
class FailuresTest {
    @Test
    fun aFullStorageIsRecognized() {
        assertEquals(FailureCause.NoSpace, ErrnoException("write", OsConstants.ENOSPC).failureCause())
        assertEquals(FailureCause.NoSpace, IOException("write failed: ENOSPC (No space left on device)").failureCause())
        assertEquals(FailureCause.NoSpace, IllegalStateException("export", IOException("No space left on device")).failureCause())
    }

    @Test
    fun aMissingFileIsRecognized() {
        assertEquals(FailureCause.FileMissing, FileNotFoundException("/x/edit_1.gif: open failed: ENOENT (No such file or directory)").failureCause())
        assertEquals(FailureCause.FileMissing, ErrnoException("open", OsConstants.ENOENT).failureCause())
    }

    @Test
    fun aRefusalIsRecognized() {
        assertEquals(FailureCause.NotAllowed, SecurityException("no access").failureCause())
        assertEquals(FailureCause.NotAllowed, FileNotFoundException("/x: open failed: EACCES (Permission denied)").failureCause())
        assertEquals("as Java words it", FailureCause.NotAllowed, java.io.IOException("Permission denied").failureCause())
    }

    @Test
    fun anythingElseIsUnknown() {
        assertEquals(FailureCause.Unknown, IllegalStateException("Launcher not registered").failureCause())
        assertEquals(FailureCause.Unknown, RuntimeException().failureCause())
    }
}
