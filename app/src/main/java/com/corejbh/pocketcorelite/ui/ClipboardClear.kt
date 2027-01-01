package com.corejbh.pocketcorelite.ui

/**
 * Whether the timed clear of a sensitive copy may run.
 *
 * The clear waits a minute and then asks two things before it wipes anything:
 * whether the clipboard still holds exactly what was copied, and whether
 * anything copied since - which the listener registered beside the timer saw.
 *
 * The second question is what makes the first one safe to skip. On Android 10
 * to 12 a background app's `getPrimaryClip()` returns null, so a strict
 * comparison would always abort and the sensitive copy would stay on the
 * clipboard forever - exactly what the timer exists to prevent. Reading null as
 * "still ours" fixed that and introduced the opposite risk: a copy another app
 * put there while this one was in the background was deleted by this app's
 * timer. A clipboard change the app was told about is proof that the item is no
 * longer the one this timer made, so [changedSinceCopy] decides first and the
 * unreadable clipboard only clears what nothing has replaced.
 *
 * [currentText] null therefore means "could not be read". A readable clipboard
 * is still compared, because a listener can miss a change (a copy made while the
 * process was not listening) and the text is the better evidence when it is
 * there.
 */
internal object ClipboardClear {

    fun shouldClear(
        currentText: String?,
        copied: String,
        changedSinceCopy: Boolean = false
    ): Boolean = when {
        // Something else is on the clipboard now: it is not this app's to delete.
        changedSinceCopy -> false
        // Nothing replaced it, and it cannot be read: the copy this timer made is
        // the only candidate, so it is cleared rather than left forever.
        currentText == null -> true
        else -> currentText == copied
    }
}
