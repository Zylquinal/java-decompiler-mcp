package com.zylquinal.decompiler.host;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassFileInspectorTest {
    @Test
    void readsMethodsAndFieldsFromStandaloneClassFiles() throws Exception {
        Path classFile = copyFixture(Files.createTempDirectory("class-inspector-"));

        ClassFileInspector.ClassInfo info = new ClassFileInspector().inspect(classFile, null, null, 10).getFirst();

        assertEquals("com.zylquinal.decompiler.host.MemberFixture", info.qualifiedName());
        assertTrue(info.methods().stream().anyMatch(method -> method.name().equals("alpha")));
        assertTrue(info.methods().stream().anyMatch(method -> method.name().equals("<init>") && method.constructor()));
        assertEquals(List.of("CONSTANT", "count"), info.fields().stream().map(ClassFileInspector.FieldInfo::name).toList());
    }

    @Test
    void searchesPackageEntriesInArchives() throws Exception {
        Path root = Files.createTempDirectory("class-inspector-archive-");
        Path classFile = copyFixture(root);
        Path archive = root.resolve("fixture.jar");
        try (var output = new java.util.jar.JarOutputStream(Files.newOutputStream(archive))) {
            output.putNextEntry(new java.util.jar.JarEntry("com/zylquinal/decompiler/host/MemberFixture.class"));
            output.write(Files.readAllBytes(classFile));
            output.closeEntry();
        }

        List<ClassFileInspector.ClassInfo> classes = new ClassFileInspector().inspect(
                archive, null, "com/zylquinal/decompiler/host", 10);

        assertEquals(1, classes.size());
        assertEquals("com.zylquinal.decompiler.host.MemberFixture", classes.getFirst().qualifiedName());
    }

    private static Path copyFixture(Path root) throws Exception {
        Path classFile = root.resolve("MemberFixture.class");
        try (InputStream input = MemberFixture.class.getResourceAsStream("MemberFixture.class")) {
            Files.copy(input, classFile);
        }
        return classFile;
    }
}
