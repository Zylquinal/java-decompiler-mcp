package com.zylquinal.decompiler.host;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PathPolicyTest {
    @Test
    void acceptsFilesInsideAllowedRoot() throws Exception {
        Path root = Files.createTempDirectory("path-policy-");
        Path input = Files.createFile(root.resolve("input.jar"));

        assertEquals(input.toRealPath(), new PathPolicy(List.of(root.toRealPath())).validateInput(input.toString()));
    }

    @Test
    void rejectsFilesOutsideAllowedRoot() throws Exception {
        Path root = Files.createTempDirectory("path-policy-root-");
        Path outside = Files.createTempFile("path-policy-outside-", ".class");

        ValidationException exception = assertThrows(ValidationException.class,
                () -> new PathPolicy(List.of(root.toRealPath())).validateInput(outside.toString()));
        assertEquals("PATH_FORBIDDEN", exception.code());
    }

    @Test
    void rejectsSymlinkThatResolvesOutsideAllowedRoot() throws Exception {
        Path root = Files.createTempDirectory("path-policy-root-");
        Path outside = Files.createTempFile("path-policy-outside-", ".class");
        Path link = root.resolve("linked.class");
        Files.createSymbolicLink(link, outside);

        ValidationException exception = assertThrows(ValidationException.class,
                () -> new PathPolicy(List.of(root.toRealPath())).validateInput(link.toString()));
        assertEquals("PATH_FORBIDDEN", exception.code());
    }
}
