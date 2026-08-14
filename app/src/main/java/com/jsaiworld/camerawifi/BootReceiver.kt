package com.jsaiworld.camerawifi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.jsaiworld.camerawifi.service.CameraService
import com.jsaiworld.camerawifi.utils.AppConfig

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            AppConfig.init(context)
            Log.d("BootReceiver", "Boot completed, starting camera service")
            context.startForegroundService(Intent(context, CameraService::class.java).apply {
                action = CameraService.ACTION_START
            })
        }
    }
}
