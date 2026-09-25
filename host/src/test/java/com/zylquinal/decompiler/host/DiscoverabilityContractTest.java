package com.zylquinal.decompiler.host;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoverabilityContractTest {
    @Test
    void inputSchemasExplainTheAgentWorkflow() {
        Map<String, Object> inspect = Main.inspectSchema();
        Map<?, ?> inspectProperties = properties(inspect);
        Map<?, ?> decompileProperties = properties(Main.decompileSchema());

        assertTrue(description(inspectProperties, "source").contains("server"));
        assertTrue(description(decompileProperties, "className").contains("classPrefix"));
        assertTrue(description(decompileProperties, "method").contains("Vineflower"));
        assertEquals(false, ((Map<?, ?>) decompileProperties.get("options")).get("additionalProperties"));
        assertEquals(List.of("backend", "source"), Main.decompileSchema().get("required"));
    }

    @Test
    void outputSchemasDescribeAllStructuredResultFields() {
        assertRequired(Main.inspectOutputSchema(), List.of(
                "source", "totalClasses", "entries", "hasMore", "nextOffset"));
        assertRequired(Main.decompileOutputSchema(), List.of(
                "resultId", "backend", "version", "source", "files", "warnings", "truncated"));
        assertRequired(Main.readResultOutputSchema(), List.of(
                "resultId", "backend", "version", "offset", "content", "hasMore", "nextOffset"));
        assertRequired(Main.memberSearchOutputSchema(Main.methodMemberSchema()), List.of(
                "source", "classesScanned", "totalMatches", "matches", "hasMore", "nextOffset"));
        assertRequired(Main.methodCodeOutputSchema(), List.of(
                "resultId", "backend", "version", "source", "className", "methodName", "descriptor",
                "content", "warnings", "truncated"));
        assertEquals("object", Main.inspectOutputSchema().get("type"));
        assertEquals("object", Main.decompileOutputSchema().get("type"));
        assertEquals("object", Main.readResultOutputSchema().get("type"));
        assertEquals("object", Main.memberSearchOutputSchema(Main.methodMemberSchema()).get("type"));
        assertEquals("object", Main.methodCodeOutputSchema().get("type"));
    }

    @Test
    void memberSearchSchemasDescribeMutuallyExclusiveFiltersAndTargets() {
        Map<String, Object> schema = Main.memberSearchSchema("methods");

        assertEquals(List.of("source"), schema.get("required"));
        assertEquals(false, schema.get("additionalProperties"));
        assertTrue(((List<?>) schema.get("allOf")).getFirst() instanceof Map<?, ?>);
        assertEquals(List.of("className", "classPrefix"), ((Map<?, ?>) schema.get("not")).get("required"));
    }

    @Test
    void capabilitiesExposeBackendFeaturesAndWorkerAvailability() throws Exception {
        Path root = Files.createTempDirectory("discoverability-root-");
        Path vineflowerWorker = Files.createFile(root.resolve("vineflower-worker"));
        assertTrue(vineflowerWorker.toFile().setExecutable(true));
        Path fernflowerWorker = root.resolve("missing-fernflower-worker");
        ServerConfig config = new ServerConfig(
                List.of(root), vineflowerWorker, fernflowerWorker, Duration.ofSeconds(30),
                256, 10_000, 5, 50, "127.0.0.1", 8080, null);

        Map<String, Object> capabilities = new ToolService(config).capabilities();
        Map<?, ?> backends = (Map<?, ?>) capabilities.get("backendFeatures");
        Map<?, ?> vineflower = (Map<?, ?>) backends.get("vineflower");
        Map<?, ?> fernflower = (Map<?, ?>) backends.get("fernflower");
        Map<?, ?> workers = (Map<?, ?>) capabilities.get("workers");

        assertEquals("1.12.0", vineflower.get("version"));
        assertEquals(true, vineflower.get("supportsMethodSelection"));
        assertEquals(false, fernflower.get("supportsMethodSelection"));
        assertEquals(true, ((Map<?, ?>) workers.get("vineflower")).get("available"));
        assertEquals(false, ((Map<?, ?>) workers.get("fernflower")).get("available"));
        assertNotNull(capabilities.get("workflow"));
    }

    @Test
    void inspectionUsesTypedNullPaginationInsteadOfAnEmptyString() throws Exception {
        Path root = Files.createTempDirectory("discoverability-inspection-");
        Path classFile = Files.createFile(root.resolve("Sample.class"));
        ServerConfig config = new ServerConfig(
                List.of(root), root.resolve("vineflower"), root.resolve("fernflower"), Duration.ofSeconds(30),
                256, 10_000, 5, 50, "127.0.0.1", 8080, null);

        Map<String, Object> result = new ToolService(config).inspectInput(Map.of("source", classFile.toString()));

        assertFalse((Boolean) result.get("hasMore"));
        assertNull(result.get("nextOffset"));
    }

    @Test
    void toolCallsPublishStructuredSuccessAndErrorResults() throws Exception {
        Path root = Files.createTempDirectory("discoverability-results-");
        Path classFile = Files.createFile(root.resolve("Sample.class"));
        ServerConfig config = new ServerConfig(
                List.of(root), root.resolve("vineflower"), root.resolve("fernflower"), Duration.ofSeconds(30),
                256, 10_000, 5, 50, "127.0.0.1", 8080, null);
        ToolService service = new ToolService(config);

        var success = Main.call(service, "inspect", Map.of("source", classFile.toString()));
        var failure = Main.call(service, "decompile", Map.of());

        assertFalse(success.isError());
        assertTrue(success.structuredContent() instanceof Map<?, ?>);
        assertTrue(failure.isError());
        assertTrue(failure.structuredContent() instanceof Map<?, ?>);
    }

    private static Map<?, ?> properties(Map<String, Object> schema) {
        return (Map<?, ?>) schema.get("properties");
    }

    private static String description(Map<?, ?> properties, String name) {
        return (String) ((Map<?, ?>) properties.get(name)).get("description");
    }

    private static void assertRequired(Map<String, Object> schema, List<String> fields) {
        assertEquals(fields, schema.get("required"));
        assertNotNull(schema.get("properties"));
        assertEquals(false, schema.get("additionalProperties"));
    }
}
