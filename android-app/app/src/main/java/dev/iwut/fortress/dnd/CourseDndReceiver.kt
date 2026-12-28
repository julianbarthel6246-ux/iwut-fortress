package dev.iwut.fortress.dnd

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class CourseDndReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            CourseDndScheduler.refresh(context)
        } catch (error: Exception) {
            Log.w(TAG, "Unable to refresh course DND after ${intent.action}", error)
        }
    }

    private companion object {
        const val TAG = "CourseDnd"
    }
}
