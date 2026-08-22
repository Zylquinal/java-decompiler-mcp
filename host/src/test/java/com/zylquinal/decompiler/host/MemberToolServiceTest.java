package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.JsonSupport;
import com.zylquinal.decompiler.common.WorkerFile;
import com.zylquinal.decompiler.common.WorkerResponse;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemberToolServiceTest {
    @Test
    void searchesMembersByRegexAndPaginatesResults() throws Exception {
        Path root = Files.createTempDirectory("member-tools-");
        Path classFile = copyFixture(root);
        ToolService service = new ToolService(config(root, root.resolve("vineflower-worker"), root.resolve("fernflower-worker")));

        Map<String, Object> result = service.searchMethods(Map.of(
                "source", classFile.toString(), "nameRegex", "over.*", "limit", 1));

        assertEquals(2, result.get("totalMatches"));
        assertEquals(1, ((List<?>) result.get("matches")).size());
        assertTrue((Boolean) result.get("hasMore"));
        assertEquals(1, result.get("nextOffset"));
    }

    @Test
    void searchesFieldsByExactName() throws Exception {
        Path root = Files.createTempDirectory("member-tools-fields-");
        Path classFile = copyFixture(root);
        ToolService service = new ToolService(config(root, root.resolve("vineflower-worker"), root.resolve("fernflower-worker")));

        Map<String, Object> result = service.searchFields(Map.of(
                "source", classFile.toString(), "className", "com.zylquinal.decompiler.host.MemberFixture.class",
                "name", "CONSTANT"));

        assertEquals(1, result.get("totalMatches"));
        Map<?, ?> field = (Map<?, ?>) ((List<?>) result.get("matches")).getFirst();
        assertEquals("CONSTANT", field.get("name"));
        assertFalse((Boolean) result.get("hasMore"));
    }

    @Test
    void returnsOnlyTheSelectedMethodBody() throws Exception {
        Path root = Files.createTempDirectory("member-tools-method-");
        Path classFile = copyFixture(root);
        Path worker = root.resolve("vineflower-worker");
        WorkerResponse response = WorkerResponse.success("vineflower", "1.12.0",
                List.of(new WorkerFile("MemberFixture.java", "com/zylquinal/decompiler/host/MemberFixture",
                        "class MemberFixture { public int overloaded(int value) { return value + 1; } }")), List.of());
        Files.writeString(worker, "#!/bin/sh\nread request\nprintf '%s\\n' '" + JsonSupport.mapper().writeValueAsString(response) + "'\n");
        assertTrue(worker.toFile().setExecutable(true));

        ToolService service = new ToolService(config(root, worker, root.resolve("fernflower-worker")));
        Map<String, Object> result = service.getMethodCode(Map.of(
                "backend", "vineflower", "source", classFile.toString(),
                "methodName", "overloaded", "descriptor", "(I)I"));

        assertEquals("return value + 1;", result.get("content"));
        assertTrue(((String) result.get("content")).contains("return"));
        assertFalse(((String) result.get("content")).contains("class MemberFixture"));
    }

    private static ServerConfig config(Path root, Path vineflower, Path fernflower) {
        return new ServerConfig(List.of(root), vineflower, fernflower, Duration.ofSeconds(30),
                256, 10_000, 5, 50, "127.0.0.1", 8080, null);
    }

    private static Path copyFixture(Path root) throws Exception {
        Path classFile = root.resolve("MemberFixture.class");
        try (InputStream input = MemberFixture.class.getResourceAsStream("MemberFixture.class")) {
            Files.copy(input, classFile);
        }
        return classFile;
    }
}
