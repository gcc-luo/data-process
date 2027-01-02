package com.example.governance.security;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClassificationPermissionTest {
    @Test
    void registersClassificationAndMaskPermissions() {
        assertTrue(PermissionCatalog.codes().contains("data.classification.manage"));
        assertTrue(PermissionCatalog.codes().contains("data.mask.view_plaintext"));
    }

    @Test
    void registersFieldLineagePermission() {
        assertTrue(PermissionCatalog.codes().contains("data.lineage.manage"));
    }
}
