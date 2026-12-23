package com.example.visuallab.data

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.visuallab.ui.discover.OrderedPhotos
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoverOrderTest {
    @Test fun displaySlotsAreIndependentOfSelectionOrderAndReplacementNeedsConfirmation() {
        val a = Uri.parse("content://test/first")
        val b = Uri.parse("content://test/second")
        val replacement = Uri.parse("content://test/new")
        val partial = OrderedPhotos().put(1, b, 2)
        assertNull(partial.confirm(2))
        val complete = partial.put(0, a, 2).confirm(2)!!
        assertTrue(complete.confirmed)
        assertEquals(a, complete.slots[0])
        assertEquals(b, complete.slots[1])
        val changed = complete.put(0, replacement, 2)
        assertFalse(changed.confirmed)
        assertEquals(replacement, changed.confirm(2)?.slots?.get(0))
    }
}
