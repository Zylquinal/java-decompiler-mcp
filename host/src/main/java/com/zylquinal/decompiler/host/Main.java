package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.JsonSupport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Main {
    private static final String SERVER_NAME = "java-decompiler-mcp";
    private static final String SERVER_VERSION = System.getProperty("java-decompiler-mcp.version", packageVersion());

    private Main() {
    }

    private static String packageVersion() {
        String version = Main.class.getPackage().getImplementationVersion();
        return version == null ? "0.1.0" : version;
    }

    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.load();
        ToolService service = new ToolService(config);
        String transport = transport(args);
        switch (transport) {
            case "stdio" -> runStdio(config, service);
            case "http" -> runHttp(config, service);
            default -> throw new IllegalArgumentException("transport must be stdio or http");
        }
    }

    private static void runStdio(ServerConfig config, ToolService service) {
        StdioServerTransportProvider provider = new StdioServerTransportProvider(McpJsonDefaults.getMapper());
        buildServer(provider, service, config);
        System.err.println("java-decompiler-mcp listening on stdio");
    }

    private static void runHttp(ServerConfig config, ToolService service) throws Exception {
        if (!config.httpHost().equals("127.0.0.1") && !config.httpHost().equals("localhost")
                && (config.httpToken() == null || config.httpToken().isBlank())) {
            throw new IllegalArgumentException("DECOMPILER_HTTP_TOKEN is required for non-loopback HTTP binding");
        }

        HttpServletStreamableServerTransportProvider provider = HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(McpJsonDefaults.getMapper())
                .mcpEndpoint("/mcp")
                .maxRequestSize(2_000_000)
                .build();
        buildServer(provider, service, config);

        Path baseDirectory = Files.createTempDirectory("java-decompiler-mcp-tomcat-");
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDirectory.toString());
        tomcat.setPort(config.httpPort());
        tomcat.getConnector().setProperty("address", config.httpHost());
        Context context = tomcat.addContext("", baseDirectory.toString());
        Tomcat.addServlet(context, "mcp", provider);
        context.addServletMappingDecoded("/mcp", "mcp");

        FilterDef filter = new FilterDef();
        filter.setFilterName("mcpSecurity");
        filter.setFilter(new HttpSecurityFilter(config.httpToken()));
        context.addFilterDef(filter);
        FilterMap filterMap = new FilterMap();
        filterMap.setFilterName("mcpSecurity");
        filterMap.addURLPattern("/mcp");
        context.addFilterMap(filterMap);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                tomcat.stop();
                tomcat.destroy();
            }
            catch (Exception exception) {
                System.err.println("HTTP shutdown failed: " + exception.getMessage());
            }
            deleteTree(baseDirectory);
        }));
        tomcat.start();
        System.err.println("java-decompiler-mcp listening on http://" + config.httpHost() + ":"
                + config.httpPort() + "/mcp");
        tomcat.getServer().await();
    }

    static McpSyncServer buildServer(Object provider, ToolService service, ServerConfig config) {
        McpServer.SyncSpecification<?> builder;
        if (provider instanceof McpStreamableServerTransportProvider streamable) {
            builder = McpServer.sync(streamable);
        }
        else if (provider instanceof McpServerTransportProvider standard) {
            builder = McpServer.sync(standard);
        }
        else {
            throw new IllegalArgumentException("unsupported transport provider");
        }
        return builder
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .instructions("Workflow: call decompiler_get_capabilities first, then use decompiler_inspect_input for archives or directories, then call decompiler_decompile_class with exactly one of className or classPrefix. Paths refer to the server filesystem. Use decompiler_read_result when decompilation output is large. Vineflower supports method selection; Fernflower does not.")
                .requestTimeout(config.workerTimeout().multipliedBy(3).plusSeconds(5))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).logging().build())
                .toolCall(tool("decompiler_inspect_input",
                                "List class entries from a server-local .class file, archive, or directory. Use this before decompiling an archive or directory to discover an exact className or bounded classPrefix.",
                                inspectSchema(), inspectOutputSchema(), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "inspect", request.arguments()))
                .toolCall(tool("decompiler_decompile_class",
                                "Decompile one selected class or a bounded package/class prefix from a server-local input using Vineflower or Fernflower. For archives and directories, provide exactly one of className or classPrefix. The result includes a resultId for paginated reads.",
                                decompileSchema(), decompileOutputSchema(), decompileAnnotations()),
                        (exchange, request) -> call(service, "decompile", request.arguments()))
                .toolCall(tool("decompiler_read_result",
                                "Read a bounded character range from a cached decompilation result. Repeat with nextOffset while hasMore is true.",
                                readResultSchema(), readResultOutputSchema(), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "read", request.arguments()))
                .toolCall(tool("decompiler_get_capabilities",
                                "Return backend versions, supported features and options, worker availability, filesystem roots, and configured limits. Call this first when planning a decompilation.",
                                emptySchema(), capabilitiesOutputSchema(), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "capabilities", request.arguments()))
                .build();
    }

    private static McpSchema.Tool tool(String name, String description, Map<String, Object> inputSchema,
                                       Map<String, Object> outputSchema,
                                       McpSchema.ToolAnnotations annotations) {
        return McpSchema.Tool.builder(name, inputSchema)
                .description(description)
                .outputSchema(toolOutputSchema(outputSchema))
                .annotations(annotations)
                .build();
    }

    static McpSchema.CallToolResult call(ToolService service, String operation, Map<String, Object> arguments) {
        try {
            Object result = switch (operation) {
                case "inspect" -> service.inspectInput(arguments == null ? Map.of() : arguments);
                case "decompile" -> service.decompile(arguments == null ? Map.of() : arguments);
                case "read" -> service.readResult(arguments == null ? Map.of() : arguments);
                case "capabilities" -> service.capabilities();
                default -> throw new IllegalArgumentException("unknown tool operation");
            };
            return McpSchema.CallToolResult.builder()
                    .content(List.of(McpSchema.TextContent.builder(json(result)).build()))
                    .structuredContent(result)
                    .isError(false)
                    .build();
        }
        catch (ValidationException | WorkerException exception) {
            return error(exception instanceof ValidationException validation ? validation.code() : ((WorkerException) exception).code(),
                    exception.getMessage());
        }
        catch (RuntimeException exception) {
            return error("INTERNAL_ERROR", "The requested operation failed");
        }
    }

    private static McpSchema.CallToolResult error(String code, String message) {
        Map<String, Object> result = Map.of("errorCode", code, "message", message == null ? "operation failed" : message);
        String text;
        try {
            text = JsonSupport.mapper().writeValueAsString(result);
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            text = "{\"errorCode\":\"INTERNAL_ERROR\",\"message\":\"operation failed\"}";
        }
        return McpSchema.CallToolResult.builder()
                .content(List.of(McpSchema.TextContent.builder(text).build()))
                .structuredContent(result)
                .isError(true)
                .build();
    }

    private static Map<String, Object> emptySchema() {
        return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
    }

    static Map<String, Object> inspectSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "source", Map.of("type", "string", "minLength", 1,
                                "description", "Absolute or working-directory-relative path on the server to a .class file, archive, or directory. It must be below an allowed root."),
                        "prefix", Map.of("type", "string", "minLength", 1,
                                "description", "Optional slash- or dot-separated class/package prefix used to narrow archive or directory entries."),
                        "offset", Map.of("type", "integer", "minimum", 0,
                                "description", "Zero-based entry offset for pagination."),
                        "limit", Map.of("type", "integer", "minimum", 1, "maximum", 100,
                                "description", "Maximum class entries to return; defaults to 20.")),
                "required", List.of("source"),
                "additionalProperties", false);
    }

    static Map<String, Object> decompileSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "backend", Map.of("type", "string", "enum", List.of("vineflower", "fernflower"),
                                "description", "Decompiler backend. Vineflower supports method selection; Fernflower does not."),
                        "source", Map.of("type", "string", "minLength", 1,
                                "description", "Absolute or working-directory-relative server-local path to a .class file, archive, or directory below an allowed root."),
                        "libraries", Map.of("type", "array", "description", "Optional server-local dependency archives used to resolve referenced classes.",
                                "items", Map.of("type", "string", "minLength", 1)),
                        "className", Map.of("type", "string", "minLength", 1,
                                "description", "One fully qualified class name, such as com.example.App. Use this or classPrefix, never both. Required for archive and directory inputs."),
                        "classPrefix", Map.of("type", "string", "minLength", 1,
                                "description", "Bounded package/class prefix, such as com.example.service. Use this or className, never both. Required for archive and directory inputs."),
                        "method", Map.of("type", "string", "minLength", 1,
                                "description", "Optional method selector supported only by Vineflower."),
                        "options", optionsSchema(),
                        "maxOutputChars", Map.of("type", "integer", "minimum", 1_000, "maximum", 2_000_000,
                                "description", "Maximum total decompiled output characters; defaults to the server limit."),
                        "maxFiles", Map.of("type", "integer", "minimum", 1, "maximum", 500,
                                "description", "Maximum source files when using classPrefix; defaults to the server limit.")),
                "required", List.of("backend", "source"),
                "additionalProperties", false,
                "not", Map.of("required", List.of("className", "classPrefix")),
                "allOf", List.of(Map.of(
                        "if", Map.of("properties", Map.of("backend", Map.of("const", "fernflower"))),
                        "then", Map.of("not", Map.of("required", List.of("method"))))));
    }

    static Map<String, Object> readResultSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "resultId", Map.of("type", "string", "minLength", 1,
                                "description", "The resultId returned by decompiler_decompile_class."),
                        "offset", Map.of("type", "integer", "minimum", 0,
                                "description", "Zero-based character offset. Pass the previous response's nextOffset to continue; defaults to 0."),
                        "maxChars", Map.of("type", "integer", "minimum", 1, "maximum", 100_000,
                                "description", "Maximum characters to return; defaults to 20,000.")),
                "required", List.of("resultId"),
                "additionalProperties", false);
    }

    private static Map<String, Object> optionsSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (String option : List.of(
                "decompile-generics", "decompile-preview", "rename-members", "include-runtime",
                "include-classpath", "thread-count", "preferred-line-length", "remove-synthetic",
                "decompiler-comments", "dump-exception-on-error", "use-lvt-names", "use-method-parameters",
                "kt-enable", "variable-renaming", "log-level")) {
            properties.put(option, Map.of(
                    "type", List.of("string", "number", "boolean"),
                    "description", "Backend option. Fernflower supports only the options reported by decompiler_get_capabilities."));
        }
        return Map.of(
                "type", "object",
                "description", "Optional backend-specific decompiler options. Values must be strings, numbers, or booleans.",
                "properties", properties,
                "additionalProperties", false);
    }

    static Map<String, Object> inspectOutputSchema() {
        return objectSchema(Map.of(
                "source", Map.of("type", "string"),
                "totalClasses", Map.of("type", "integer"),
                "entries", Map.of("type", "array", "items", Map.of("type", "string")),
                "hasMore", Map.of("type", "boolean"),
                "nextOffset", nullableIntegerSchema()),
                List.of("source", "totalClasses", "entries", "hasMore", "nextOffset"));
    }

    static Map<String, Object> decompileOutputSchema() {
        Map<String, Object> fileSchema = objectSchema(Map.of(
                "entryName", Map.of("type", "string"),
                "qualifiedName", Map.of("type", "string"),
                "content", Map.of("type", "string")),
                List.of("entryName", "qualifiedName", "content"));
        return objectSchema(Map.of(
                "resultId", Map.of("type", "string"),
                "backend", Map.of("type", "string"),
                "version", Map.of("type", "string"),
                "source", Map.of("type", "string"),
                "files", Map.of("type", "array", "items", fileSchema),
                "warnings", Map.of("type", "array", "items", Map.of("type", "string")),
                "truncated", Map.of("type", "boolean")),
                List.of("resultId", "backend", "version", "source", "files", "warnings", "truncated"));
    }

    static Map<String, Object> readResultOutputSchema() {
        return objectSchema(Map.of(
                "resultId", Map.of("type", "string"),
                "backend", Map.of("type", "string"),
                "version", Map.of("type", "string"),
                "offset", Map.of("type", "integer"),
                "content", Map.of("type", "string"),
                "hasMore", Map.of("type", "boolean"),
                "nextOffset", nullableIntegerSchema()),
                List.of("resultId", "backend", "version", "offset", "content", "hasMore", "nextOffset"));
    }

    private static Map<String, Object> capabilitiesOutputSchema() {
        Map<String, Object> backendSchema = objectSchema(Map.of(
                "version", Map.of("type", "string"),
                "supportsMethodSelection", Map.of("type", "boolean"),
                "supportedOptions", Map.of("type", "array", "items", Map.of("type", "string"))),
                List.of("version", "supportsMethodSelection", "supportedOptions"));
        Map<String, Object> workerSchema = objectSchema(Map.of(
                "path", Map.of("type", "string"),
                "available", Map.of("type", "boolean")),
                List.of("path", "available"));
        Map<String, Object> limitsSchema = objectSchema(Map.of(
                "workerTimeoutSeconds", Map.of("type", "integer"),
                "workerMaxHeapMb", Map.of("type", "integer"),
                "maxOutputChars", Map.of("type", "integer"),
                "maxFiles", Map.of("type", "integer"),
                "maxClasses", Map.of("type", "integer")),
                List.of("workerTimeoutSeconds", "workerMaxHeapMb", "maxOutputChars", "maxFiles", "maxClasses"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("backends", Map.of("type", "array", "items", Map.of("type", "string")));
        properties.put("backendFeatures", Map.of("type", "object", "additionalProperties", backendSchema));
        properties.put("workers", Map.of("type", "object", "additionalProperties", workerSchema));
        properties.put("vineflowerWorker", Map.of("type", "string"));
        properties.put("fernflowerWorker", Map.of("type", "string"));
        properties.put("allowedRoots", Map.of("type", "array", "items", Map.of("type", "string")));
        properties.put("workerTimeoutSeconds", Map.of("type", "integer"));
        properties.put("maxOutputChars", Map.of("type", "integer"));
        properties.put("maxFiles", Map.of("type", "integer"));
        properties.put("maxClasses", Map.of("type", "integer"));
        properties.put("limits", limitsSchema);
        properties.put("workflow", Map.of("type", "array", "items", Map.of("type", "string")));
        return objectSchema(properties,
                List.of("backends", "backendFeatures", "workers", "allowedRoots", "limits", "workflow"));
    }

    private static Map<String, Object> toolOutputSchema(Map<String, Object> successSchema) {
        return Map.of(
                "oneOf", List.of(successSchema, errorOutputSchema()),
                "description", "Successful tool output or a structured validation/worker error.");
    }

    private static Map<String, Object> errorOutputSchema() {
        return objectSchema(Map.of(
                "errorCode", Map.of("type", "string"),
                "message", Map.of("type", "string")),
                List.of("errorCode", "message"));
    }

    private static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
    }

    private static Map<String, Object> nullableIntegerSchema() {
        return Map.of("type", List.of("integer", "null"));
    }

    private static McpSchema.ToolAnnotations readOnlyAnnotations() {
        return McpSchema.ToolAnnotations.builder()
                .readOnlyHint(true)
                .destructiveHint(false)
                .idempotentHint(true)
                .openWorldHint(false)
                .build();
    }

    private static McpSchema.ToolAnnotations decompileAnnotations() {
        return McpSchema.ToolAnnotations.builder()
                .readOnlyHint(true)
                .destructiveHint(false)
                .idempotentHint(false)
                .openWorldHint(false)
                .build();
    }

    private static String json(Object value) {
        try {
            return JsonSupport.mapper().writeValueAsString(value);
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("unable to serialize tool result", exception);
        }
    }

    private static String transport(String[] args) {
        for (String arg : args) {
            if (arg.startsWith("--transport=")) {
                return arg.substring("--transport=".length()).toLowerCase();
            }
        }
        return System.getenv().getOrDefault("DECOMPILER_TRANSPORT", "stdio").toLowerCase();
    }

    private static void deleteTree(Path root) {
        try (var paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                }
                catch (java.io.IOException ignored) {
                }
            });
        }
        catch (java.io.IOException ignored) {
        }
    }
}
