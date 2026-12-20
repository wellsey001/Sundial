package com.wellsey.sundial

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import org.json.JSONObject

/** What this app adds to its link with Knock-Off. Suite.java checks who's asking. */
object SuiteHooks : SuiteBase() {
    /** Calendars are numbered differently on another phone, so choices about them can't move. */
    override fun secrets(ctx: Context): JSONObject = JSONObject().put("phone", Suite.phone(ctx))

    override fun restoreSecrets(ctx: Context, o: JSONObject) {
        if (o.optString("phone") != Suite.phone(ctx)) ctx.getSharedPreferences("sundial", Context.MODE_PRIVATE).edit().remove("hidden").remove("defaultCal").commit()
    }

    override fun searches() = true

    override fun search(ctx: Context, text: String): List<Suite.Hit> {
        val now = System.currentTimeMillis()
        val (next, past) = Cal.search(ctx, text, Prefs(ctx).hidden).partition { it.end >= now }
        // What's coming up first, and repeating events only once
        return (next + past.asReversed()).distinctBy { it.eventId }.take(20).map { e ->
            Suite.Hit(e.title, e.location, e.begin, Intent(ctx, EventActivity::class.java).putExtra("eventId", e.eventId)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.begin).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end))
        }
    }
}
