package com.hamkar.v2plus.bg

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * On PACKAGE_REPLACED for this app, the original wiped the whole app data
 * directory (the user re-enters the token after every update). That shipped
 * behavior is preserved deliberately — see REBUILD_NOTES.md.
 */
class UpgradeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_REPLACED) return
        if (intent.dataString != "package:" + context.packageName) return

        deleteChildren(context.cacheDir.parentFile)
        deleteChildren(context.getExternalFilesDir(null)?.parentFile)
    }

    private fun deleteChildren(dir: File?) {
        if (dir == null) return
        dir.listFiles()?.forEach { child ->
            deleteRecursively(child)
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursively(it) }
        }
        file.delete()
    }
}
