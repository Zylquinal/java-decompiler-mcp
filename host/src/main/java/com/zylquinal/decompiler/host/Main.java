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
                .instructions("Workflow: call decompiler_get_capabilities first, then use decompiler_inspect_input for archives or directories. Use decompiler_search_methods or decompiler_search_fields to find members, decompiler_get_method_code for Vineflower method source, and decompiler_decompile_class for full source. Use decompiler_read_result when output is large. Paths refer to the server filesystem. Fernflower does not support method-only decompilation.")
                .requestTimeout(config.workerTimeout().multipliedBy(3).plusSeconds(5))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).logging().build())
                .toolCall(tool("decompiler_inspect_input",
                                "List class entries from a server-local .class file, archive, or directory. Use this before decompiling an archive or directory to discover an exact className or bounded classPrefix.",
                                inspectSchema(), inspectOutputSchema(), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "inspect", request.arguments()))
                .toolCall(tool("decompiler_search_methods",
                                "List or search declared methods in one class or a bounded package/class prefix from a server-local .class file, archive, or directory. Use name or nameRegex to filter and limit/offset to paginate.",
                                memberSearchSchema("methods"), memberSearchOutputSchema(methodMemberSchema()), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "searchMethods", request.arguments()))
                .toolCall(tool("decompiler_search_fields",
                                "List or search declared fields in one class or a bounded package/class prefix from a server-local .class file, archive, or directory. Use name or nameRegex to filter and limit/offset to paginate.",
                                memberSearchSchema("fields"), memberSearchOutputSchema(fieldMemberSchema()), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "searchFields", request.arguments()))
                .toolCall(tool("decompiler_get_method_code",
                                "Return only the decompiled Java body of one selected method. Vineflower is required; use a JVM descriptor to disambiguate overloads.",
                                methodCodeSchema(), methodCodeOutputSchema(), readOnlyAnnotations()),
                        (exchange, request) -> call(service, "methodCode", request.arguments()))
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
                case "searchMethods" -> service.searchMethods(arguments == null ? Map.of() : arguments);
                case "searchFields" -> service.searchFields(arguments == null ? Map.of() : arguments);
                case "methodCode" -> service.getMethodCode(arguments == null ? Map.of() : arguments);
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

    static Map<String, Object> memberSearchSchema(String memberKind) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("source", Map.of("type", "string", "minLength", 1,
                "description", "Absolute or working-directory-relative server-local path to a .class file, archive, or directory below an allowed root."));
        properties.put("className", Map.of("type", "string", "minLength", 1,
                "description", "Exact fully qualified class name, such as com.example.App. Use this or classPrefix, never both."));
        properties.put("classPrefix", Map.of("type", "string", "minLength", 1,
                "description", "Package or bounded class prefix, such as com.example.service. Use this or className, never both."));
        properties.put("name", Map.of("type", "string", "minLength", 1,
                "description", "Optional exact " + memberKind.substring(0, memberKind.length() - 1) + " name filter."));
        properties.put("nameRegex", Map.of("type", "string", "minLength", 1,
                "description", "Optional RE2-compatible regular expression matched with find() against " + memberKind.substring(0, memberKind.length() - 1) + " names."));
        properties.put("offset", Map.of("type", "integer", "minimum", 0,
                "description", "Zero-based result offset for pagination."));
        properties.put("limit", Map.of("type", "integer", "minimum", 1, "maximum", 500,
                "description", "Maximum " + memberKind + " to return; defaults to 100."));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.of("source"),
                "additionalProperties", false,
                "not", Map.of("required", List.of("className", "classPrefix")),
                "allOf", List.of(Map.of("not", Map.of("required", List.of("name", "nameRegex")))));
    }

    static Map<String, Object> methodCodeSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("backend", Map.of("type", "string", "enum", List.of("vineflower"),
                "description", "Vineflower is required because Fernflower does not support method-only decompilation."));
        properties.put("source", Map.of("type", "string", "minLength", 1,
                "description", "Absolute or working-directory-relative server-local path to a .class file, archive, or directory below an allowed root."));
        properties.put("libraries", Map.of("type", "array", "description", "Optional server-local dependency archives used to resolve referenced classes.",
                "items", Map.of("type", "string", "minLength", 1)));
        properties.put("className", Map.of("type", "string", "minLength", 1,
                "description", "Exact fully qualified class name. Required for archive and directory inputs."));
        properties.put("methodName", Map.of("type", "string", "minLength", 1,
                "description", "Exact JVM method name. Constructors, static initializers, abstract methods, and native methods are listed by the search tools but are not supported by this method-only tool."));
        properties.put("descriptor", Map.of("type", "string", "minLength", 1,
                "description", "Optional JVM method descriptor, such as (Ljava/lang/String;)V. Required when methodName is overloaded."));
        properties.put("options", optionsSchema());
        properties.put("maxOutputChars", Map.of("type", "integer", "minimum", 1_000, "maximum", 2_000_000,
                "description", "Maximum decompiled output characters; defaults to the server limit."));
        return Map.of("type", "object", "properties", properties,
                "required", List.of("backend", "source", "methodName"), "additionalProperties", false);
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

    static Map<String, Object> memberSearchOutputSchema(Map<String, Object> memberSchema) {
        return objectSchema(Map.of(
                "source", Map.of("type", "string"),
                "classesScanned", Map.of("type", "integer"),
                "totalMatches", Map.of("type", "integer"),
                "matches", Map.of("type", "array", "items", memberSchema),
                "hasMore", Map.of("type", "boolean"),
                "nextOffset", nullableIntegerSchema()),
                List.of("source", "classesScanned", "totalMatches", "matches", "hasMore", "nextOffset"));
    }

    static Map<String, Object> methodCodeOutputSchema() {
        return objectSchema(Map.of(
                "resultId", Map.of("type", "string"),
                "backend", Map.of("type", "string"),
                "version", Map.of("type", "string"),
                "source", Map.of("type", "string"),
                "className", Map.of("type", "string"),
                "methodName", Map.of("type", "string"),
                "descriptor", Map.of("type", "string"),
                "content", Map.of("type", "string"),
                "warnings", Map.of("type", "array", "items", Map.of("type", "string")),
                "truncated", Map.of("type", "boolean")),
                List.of("resultId", "backend", "version", "source", "className", "methodName", "descriptor", "content", "warnings", "truncated"));
    }

    static Map<String, Object> methodMemberSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("className", Map.of("type", "string"));
        properties.put("name", Map.of("type", "string"));
        properties.put("descriptor", Map.of("type", "string"));
        properties.put("signature", nullableStringSchema());
        properties.put("exceptions", Map.of("type", "array", "items", Map.of("type", "string")));
        properties.put("access", Map.of("type", "integer"));
        properties.put("modifiers", Map.of("type", "string"));
        properties.put("constructor", Map.of("type", "boolean"));
        properties.put("staticInitializer", Map.of("type", "boolean"));
        properties.put("synthetic", Map.of("type", "boolean"));
        properties.put("bridge", Map.of("type", "boolean"));
        return objectSchema(properties,
                List.of("className", "name", "descriptor", "signature", "exceptions", "access", "modifiers",
                        "constructor", "staticInitializer", "synthetic", "bridge"));
    }

    static Map<String, Object> fieldMemberSchema() {
        return objectSchema(Map.of(
                "className", Map.of("type", "string"),
                "name", Map.of("type", "string"),
                "descriptor", Map.of("type", "string"),
                "signature", nullableStringSchema(),
                "constantValue", Map.of("type", List.of("string", "number", "boolean", "null")),
                "access", Map.of("type", "integer"),
                "modifiers", Map.of("type", "string"),
                "synthetic", Map.of("type", "boolean"),
                "enumConstant", Map.of("type", "boolean")),
                List.of("className", "name", "descriptor", "signature", "constantValue", "access", "modifiers",
                        "synthetic", "enumConstant"));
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

    private static Map<String, Object> nullableStringSchema() {
        return Map.of("type", List.of("string", "null"));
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
