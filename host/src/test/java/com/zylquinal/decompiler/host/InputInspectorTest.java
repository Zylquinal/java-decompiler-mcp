package com.zylquinal.decompiler.host;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputInspectorTest {
    @Test
    void listsSortedClassEntriesWithPagination() throws Exception {
        Path root = Files.createTempDirectory("input-inspector-");
        Files.createDirectories(root.resolve("com/example"));
        Files.createFile(root.resolve("com/example/Z.class"));
        Files.createFile(root.resolve("com/example/A.class"));
        Files.createFile(root.resolve("README.txt"));

        InputInspector.Inspection inspection = new InputInspector().inspect(root, "com/example/", 0, 1, 10);

        assertEquals(2, inspection.totalClasses());
        assertEquals(List.of("com/example/A.class"), inspection.entries());
        assertTrue(inspection.hasMore());
        assertEquals(1, inspection.nextOffset());
    }

    @Test
    void inspectsStandaloneClassFiles() throws Exception {
        Path classFile = Files.createTempFile("Sample", ".class");

        InputInspector.Inspection inspection = new InputInspector().inspect(classFile, null, 0, 20, 10);

        assertEquals(1, inspection.totalClasses());
        assertEquals(classFile.getFileName().toString(), inspection.entries().getFirst());
    }
}
