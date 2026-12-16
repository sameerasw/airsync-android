package com.sameerasw.airsync.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

object InlineInstall {
    private const val PLAY_PACKAGE = "com.android.vending"

    fun launch(context: Context, packageName: String): Boolean {
        val uri = Uri.Builder()
            .scheme("https")
            .authority("play.google.com")
            .path("/d")
            .appendQueryParameter("id", packageName)
            .appendQueryParameter("referrer", "utm_source=${context.packageName}")
            .build()
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setPackage(PLAY_PACKAGE)
            .putExtra("overlay", true)
            .putExtra("callerId", context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
