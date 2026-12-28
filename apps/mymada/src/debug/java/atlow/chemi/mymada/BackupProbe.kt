package atlow.chemi.mymada

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import android.util.Log

class BackupProbe : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput, newState: ParcelFileDescriptor) = error("Expected full backup")
    override fun onRestore(data: BackupDataInput, version: Int, newState: ParcelFileDescriptor?) = error("Expected full restore")

    override fun onFullBackup(data: FullBackupDataOutput) {
        val flags = data.transportFlags
        Log.i("BackupProbe", "flags=0x${Integer.toHexString(flags)} encrypted=${(flags and FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED) != 0}")
        super.onFullBackup(data)
    }
}
