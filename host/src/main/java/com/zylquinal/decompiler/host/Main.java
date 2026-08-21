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
import java.util.List;
import java.util.Map;

public final class Main {
    private Main() {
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

    private static McpSyncServer buildServer(Object provider, ToolService service, ServerConfig config) {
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
                .serverInfo("java-decompiler-mcp", "0.1.0")
                .instructions("Use decompiler_inspect_input before decompiler_decompile_class. Paths refer to the server filesystem.")
                .requestTimeout(config.workerTimeout().multipliedBy(3).plusSeconds(5))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).logging().build())
                .toolCall(tool("decompiler_inspect_input", "Inspect class entries in a local class, archive, or directory.",
                                inspectSchema()), (exchange, request) -> call(service, "inspect", request.arguments()))
                .toolCall(tool("decompiler_decompile_class", "Decompile a selected local class or bounded archive/directory target with Vineflower or Fernflower.",
                                decompileSchema()), (exchange, request) -> call(service, "decompile", request.arguments()))
                .toolCall(tool("decompiler_read_result", "Read a bounded range from a cached decompilation result.",
                                readResultSchema()), (exchange, request) -> call(service, "read", request.arguments()))
                .toolCall(tool("decompiler_get_capabilities", "List configured backends, limits, and runtime capabilities.",
                                emptySchema()), (exchange, request) -> call(service, "capabilities", request.arguments()))
                .build();
    }

    private static McpSchema.Tool tool(String name, String description, Map<String, Object> schema) {
        return McpSchema.Tool.builder(name, schema).description(description).build();
    }

    private static McpSchema.CallToolResult call(ToolService service, String operation, Map<String, Object> arguments) {
        try {
            String result = switch (operation) {
                case "inspect" -> service.inspectInput(arguments == null ? Map.of() : arguments);
                case "decompile" -> service.decompile(arguments == null ? Map.of() : arguments);
                case "read" -> service.readResult(arguments == null ? Map.of() : arguments);
                case "capabilities" -> service.capabilities();
                default -> throw new IllegalArgumentException("unknown tool operation");
            };
            return McpSchema.CallToolResult.builder()
                    .content(List.of(McpSchema.TextContent.builder(result).build()))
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
        String text;
        try {
            text = JsonSupport.mapper().writeValueAsString(Map.of(
                    "errorCode", code,
                    "message", message == null ? "operation failed" : message));
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            text = "{\"errorCode\":\"INTERNAL_ERROR\",\"message\":\"operation failed\"}";
        }
        return McpSchema.CallToolResult.builder()
                .content(List.of(McpSchema.TextContent.builder(text).build()))
                .isError(true)
                .build();
    }

    private static Map<String, Object> emptySchema() {
        return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
    }

    private static Map<String, Object> inspectSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "source", Map.of("type", "string", "description", "Server-local path to a class, archive, or directory"),
                        "prefix", Map.of("type", "string"),
                        "offset", Map.of("type", "integer", "minimum", 0),
                        "limit", Map.of("type", "integer", "minimum", 1, "maximum", 100)),
                "required", List.of("source"),
                "additionalProperties", false);
    }

    private static Map<String, Object> decompileSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "backend", Map.of("type", "string", "enum", List.of("vineflower", "fernflower")),
                        "source", Map.of("type", "string"),
                        "libraries", Map.of("type", "array", "items", Map.of("type", "string")),
                        "className", Map.of("type", "string"),
                        "classPrefix", Map.of("type", "string"),
                        "method", Map.of("type", "string"),
                        "options", Map.of("type", "object"),
                        "maxOutputChars", Map.of("type", "integer", "minimum", 1_000),
                        "maxFiles", Map.of("type", "integer", "minimum", 1)),
                "required", List.of("backend", "source"),
                "additionalProperties", false);
    }

    private static Map<String, Object> readResultSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "resultId", Map.of("type", "string"),
                        "offset", Map.of("type", "integer", "minimum", 0),
                        "maxChars", Map.of("type", "integer", "minimum", 1, "maximum", 100_000)),
                "required", List.of("resultId"),
                "additionalProperties", false);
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
