package com.menpareja.traductor

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings

object Perms {
    /**
     * Settings.canDrawOverlays a veces dice que no aunque el permiso esté concedido
     * (pasa en algunos teléfonos). Consultamos también AppOps.
     */
    fun canOverlay(ctx: Context): Boolean {
        if (Settings.canDrawOverlays(ctx)) return true
        return runCatching {
            val ops = ctx.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29)
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), ctx.packageName)
            else @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), ctx.packageName)
            mode == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
    }

    fun canRecordAudio(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}
