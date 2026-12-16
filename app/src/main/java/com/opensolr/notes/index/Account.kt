package com.opensolr.notes.index

import android.content.Context
import com.opensolr.notes.data.AppPrefs
import com.opensolr.notes.data.NotesDb
import com.opensolr.notes.data.Pics

/** Whose notes are on this phone: only the signed-in account's, and what it had not sent is never lost unless it says so. */
class Account(private val context: Context) {

    private val prefs = AppPrefs(context)
    private val db = NotesDb(context)

    /** The notes on the phone put in step with who is signed in: at every start of the app and after a sign-in. */
    fun settle() = synchronized(NoteSync.gate) {
        val who = prefs.email
        val was = prefs.owner
        if (was.isNotEmpty() && was != who) clear(was)
        prefs.owner = who
        if (who.isNotEmpty()) db.takeBack(who)
    }

    /** Signed out: nothing of the account is left in the app; its unsent changes wait for it here, or go too without [keepUnsent]. */
    fun leave(keepUnsent: Boolean) = synchronized(NoteSync.gate) {
        val was = prefs.owner
        prefs.clearSession()
        clear(if (keepUnsent) was else "")
        prefs.owner = ""
    }

    private fun clear(holdFor: String) {
        NoteSync.ended()
        db.clearAll(holdFor)
        Pics.clear(context, db.heldPicIds())
        prefs.clearAccountData()
        NotesIndex(context).forget()
    }
}
