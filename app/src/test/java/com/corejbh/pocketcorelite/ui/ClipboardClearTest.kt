package com.corejbh.pocketcorelite.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The timed clear of a sensitive copy: a newer copy is left alone, and on a
 * clipboard the app cannot read (Android 10-12 in the background) the clear runs
 * only when nothing has replaced the copy since - which a clipboard-change
 * listener was registered to observe.
 */
class ClipboardClearTest {

    @Test
    fun theSameTextIsCleared() {
        assertTrue(ClipboardClear.shouldClear("descriptor-wpkh-123", "descriptor-wpkh-123"))
    }

    @Test
    fun aNewerCopyIsLeftAlone() {
        assertFalse(ClipboardClear.shouldClear("something the user copied later", "descriptor-wpkh-123"))
    }

    @Test
    fun anUnreadableClipboardIsClearedWhenNothingReplacedTheCopy() {
        // getPrimaryClip() answers null to a background app on Android 10-12:
        // the comparison cannot run, and refusing to clear is what kept the
        // copy on the clipboard. Nothing was copied since, so the item can only
        // be this timer's.
        assertTrue(ClipboardClear.shouldClear(null, "descriptor-wpkh-123"))
    }

    @Test
    fun anUnreadableClipboardIsNotClearedWhenSomethingWasCopiedSince() {
        // The listener saw a copy after this one: the item on the clipboard is
        // somebody else's, and deleting it would be this app reaching outside
        // what it was asked to clear.
        assertFalse(
            ClipboardClear.shouldClear(null, "descriptor-wpkh-123", changedSinceCopy = true)
        )
    }

    @Test
    fun aReadableCopyThatChangedIsLeftAloneEvenIfItLooksTheSame() {
        // A change seen by the listener wins over the text: the user may have
        // copied the same descriptor again, and that copy is theirs to keep.
        assertFalse(
            ClipboardClear.shouldClear(
                "descriptor-wpkh-123",
                "descriptor-wpkh-123",
                changedSinceCopy = true
            )
        )
    }
}
