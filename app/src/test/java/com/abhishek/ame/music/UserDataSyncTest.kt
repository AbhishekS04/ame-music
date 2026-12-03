package com.abhishek.ame.music

import com.abhishek.ame.music.data.stats.Backup
import com.abhishek.ame.music.data.stats.UserDataSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataSyncTest {

    @Test
    fun `shouldRestore returns true on fresh install regardless of writer package`() {
        val remote = Backup.BackupFile(
            versionName = "0.1.6-beta2",
            updatedAt = 1_000L,
            writerPackage = "com.abhishek.ame.music",
        )
        assertTrue(UserDataSync.shouldRestore(remote, localLastSyncAt = 0L, localPackage = "com.abhishek.ame.music.dev"))
        assertTrue(UserDataSync.shouldRestore(remote, localLastSyncAt = 0L, localPackage = "com.abhishek.ame.music"))
    }

    @Test
    fun `shouldRestore returns true only when another package wrote newer data`() {
        val remote = Backup.BackupFile(
            versionName = "0.1.6-beta2",
            updatedAt = 5_000L,
            writerPackage = "com.abhishek.ame.music",
        )
        assertTrue(UserDataSync.shouldRestore(remote, localLastSyncAt = 3_000L, localPackage = "com.abhishek.ame.music.dev"))
        assertFalse(UserDataSync.shouldRestore(remote, localLastSyncAt = 3_000L, localPackage = "com.abhishek.ame.music"))
        assertFalse(UserDataSync.shouldRestore(remote, localLastSyncAt = 5_000L, localPackage = "com.abhishek.ame.music.dev"))
        assertFalse(UserDataSync.shouldRestore(remote, localLastSyncAt = 9_000L, localPackage = "com.abhishek.ame.music.dev"))
    }

    @Test
    fun `backup encode and decode preserves sync metadata and local playlists`() {
        val file = Backup.BackupFile(
            versionName = "0.1.6-beta2",
            exportedAt = "2026-11-30T09:40:00Z",
            updatedAt = 123_456_789L,
            writerPackage = "com.abhishek.ame.music",
            localPlaylists = """[{"id":"sp_local_1","title":"Roadtrip","songs":[]}]""",
        )
        val encoded = Backup.encodeBackup(file)
        val decoded = Backup.decodeBackup(encoded)
        assertEquals(123_456_789L, decoded.updatedAt)
        assertEquals("com.abhishek.ame.music", decoded.writerPackage)
        assertEquals(file.localPlaylists, decoded.localPlaylists)
    }
}
