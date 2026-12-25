package com.fongmi.android.tv.bean;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BackupScopeTest {

    @Test
    public void legacyManifestWithoutScopeIsTreatedAsFull() {
        assertEquals(BackupScope.FULL, BackupScope.fromKey(null));
        assertEquals(BackupScope.FULL, BackupScope.fromKey(""));
        assertEquals(BackupScope.FULL, BackupScope.fromKey("unknown"));
    }

    @Test
    public void scopeKeysRoundTrip() {
        assertEquals(BackupScope.FULL, BackupScope.fromKey("full"));
        assertEquals(BackupScope.LIGHT, BackupScope.fromKey("light"));
        assertEquals(BackupScope.LIGHT, BackupScope.fromKey("LIGHT"));
        assertEquals(BackupScope.KEEP_AND_PROGRESS, BackupScope.fromKey("keep_progress"));
        assertEquals(BackupScope.KEEP_AND_PROGRESS, BackupScope.fromKey("KEEP_PROGRESS"));
        assertEquals("full", BackupScope.FULL.getKey());
        assertEquals("light", BackupScope.LIGHT.getKey());
        assertEquals("keep_progress", BackupScope.KEEP_AND_PROGRESS.getKey());
    }

    @Test
    public void onlyFullScopeIsFull() {
        assertTrue(BackupScope.FULL.isFull());
        assertFalse(BackupScope.LIGHT.isFull());
        assertTrue(BackupScope.LIGHT.isLight());
        assertFalse(BackupScope.KEEP_AND_PROGRESS.isFull());
        assertFalse(BackupScope.KEEP_AND_PROGRESS.isLight());
    }
}
