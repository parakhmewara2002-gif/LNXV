package com.lnxv.player.playback.pip

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi

object PipManager {

    fun isPipSupported(activity: Activity): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    const val ACTION_CONTROL = "com.lnxv.player.PIP_CONTROL"
    const val EXTRA_CONTROL = "control"
    const val CONTROL_TOGGLE = 1
    const val CONTROL_BACK = 2
    const val CONTROL_FORWARD = 3

    fun enterPipMode(activity: Activity, videoWidth: Int = 16, videoHeight: Int = 9, playing: Boolean = true) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPipSupported(activity)) {
            activity.enterPictureInPictureMode(buildParams(activity, videoWidth, videoHeight, playing))
        }
    }

    /** PiP parameters with the system-drawn controls (back 10 s, play/pause, forward 10 s) shown on the small window. */
    @RequiresApi(Build.VERSION_CODES.O)
    fun buildParams(activity: Activity, videoWidth: Int, videoHeight: Int, playing: Boolean): PictureInPictureParams {
        fun action(code: Int, icon: Int, title: String): RemoteAction {
            val intent = Intent(ACTION_CONTROL).setPackage(activity.packageName).putExtra(EXTRA_CONTROL, code)
            val pi = PendingIntent.getBroadcast(
                activity, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return RemoteAction(Icon.createWithResource(activity, icon), title, title, pi)
        }
        return PictureInPictureParams.Builder()
            .setAspectRatio(calculateAspectRatio(videoWidth, videoHeight))
            .setActions(
                listOf(
                    action(CONTROL_BACK, android.R.drawable.ic_media_rew, "Back 10 s"),
                    action(
                        CONTROL_TOGGLE,
                        if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                        if (playing) "Pause" else "Play"
                    ),
                    action(CONTROL_FORWARD, android.R.drawable.ic_media_ff, "Forward 10 s")
                )
            )
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun calculateAspectRatio(width: Int, height: Int): Rational {
        val safeWidth = if (width <= 0) 16 else width
        val safeHeight = if (height <= 0) 9 else height

        val rawRatio = safeWidth.toFloat() / safeHeight.toFloat()
        // Android PiP supports ratios between 1:2.39 (0.418) and 2.39:1 (2.39)
        return when {
            rawRatio < 0.42f -> Rational(42, 100)
            rawRatio > 2.38f -> Rational(238, 100)
            else -> Rational(safeWidth, safeHeight)
        }
    }
}
