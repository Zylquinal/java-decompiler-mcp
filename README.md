# Java Decompiler MCP

An MCP server that exposes isolated Vineflower and Fernflower workers for AI-assisted Java bytecode inspection and decompilation.

## Requirements

- Java 21 or newer
- Gradle 9 or newer, or a compatible Gradle wrapper

The MCP host and both decompiler backends are separate JVM applications. Vineflower is `1.12.0`. Fernflower uses JetBrains `java-decompiler-engine` `253.31033.145`.

## Install

From a fresh checkout:

```bash
cd /path/to/java-decompiler-mcp
chmod +x gradlew
./gradlew test installAll
```

On Windows, run `gradlew.bat test installAll` instead.

The assembled MCP host is:

```text
/path/to/java-decompiler-mcp/host/build/install/host/bin/host
```

Set an allowed input directory before starting the server. The server only reads files below configured allowed roots.

```bash
export DECOMPILER_ALLOWED_ROOTS=/path/to/bytecode
```

### Allow Local Dependency Caches

If the decompiled classes depend on local Maven or Gradle artifacts, add only the relevant cache directories to the allowed roots. Do not allow the entire home directory.

On Unix-like systems:

```bash
export DECOMPILER_ALLOWED_ROOTS="/path/to/bytecode:$HOME/.m2/repository:${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
```

On Windows PowerShell:

```powershell
$env:DECOMPILER_ALLOWED_ROOTS = "$pwd\bytecode;$env:USERPROFILE\.m2\repository;$env:USERPROFILE\.gradle\caches\modules-2\files-2.1"
```

Then pass a specific cached JAR through the tool's `libraries` argument:

```json
{
  "backend": "vineflower",
  "source": "/path/to/bytecode/app.jar",
  "className": "com.example.App",
  "libraries": [
    "/home/me/.m2/repository/org/example/example-api/1.2.3/example-api-1.2.3.jar"
  ]
}
```

Every source and library path must be below one of the configured allowed roots.

### MCP Client Configuration

For a local MCP client, use the host executable with stdio:

```json
{
  "mcpServers": {
    "java-decompiler": {
      "command": "/path/to/java-decompiler-mcp/host/build/install/host/bin/host",
      "args": ["--transport=stdio"],
      "env": {
        "DECOMPILER_ALLOWED_ROOTS": "/path/to/bytecode"
      }
    }
  }
}
```

Use absolute paths in client configuration. Restart the MCP client after changing its configuration, then call `decompiler_get_capabilities` to verify installation.

## Build

```bash
./gradlew test
./gradlew installAll
```

The `installAll` task creates one host distribution containing both worker applications. When running from another directory or using separate worker installations, set `VINEFLOWER_WORKER` and `FERNFLOWER_WORKER` to the worker executable paths.

## AI Installation Prompt

Give the following prompt to an AI coding or terminal agent to install and verify this server:

```text
Install and configure the java-decompiler-mcp repository.

1. Work in the checked-out java-decompiler-mcp directory.
2. Verify that Java 21 or newer is available. If the Gradle wrapper exists, use ./gradlew on Unix-like systems or gradlew.bat on Windows; otherwise use gradle.
3. Run the platform-appropriate build command: ./gradlew test installAll or gradlew.bat test installAll.
4. Set DECOMPILER_ALLOWED_ROOTS to the absolute directory containing the .class, .jar, or .zip files I want the server to inspect. Do not grant access to the whole filesystem unless I explicitly request it.
5. Verify that this executable exists:
   host/build/install/host/bin/host
6. Configure the MCP client to launch that executable with the argument --transport=stdio and the DECOMPILER_ALLOWED_ROOTS environment variable.
7. Start the server through the MCP client and verify initialize, tools/list, and decompiler_get_capabilities.
8. Do not use HTTP unless I explicitly request remote access. If HTTP is requested, bind to 127.0.0.1 by default, set DECOMPILER_HTTP_TOKEN, and use --transport=http.
9. Report the final executable path, allowed root, selected transport, backend versions, and any failed verification step.
```

## Stdio

Stdio is the default transport for local MCP clients:

```bash
DECOMPILER_ALLOWED_ROOTS=/path/to/samples \
  ./host/build/install/host/bin/host --transport=stdio
```

The MCP client and server must share the same machine. Tool paths are resolved by the server process.

## Streamable HTTP

```bash
DECOMPILER_ALLOWED_ROOTS=/path/to/samples \
DECOMPILER_HTTP_TOKEN=change-me \
  ./host/build/install/host/bin/host --transport=http
```

The endpoint is `http://127.0.0.1:8080/mcp`. HTTP binds to loopback by default. A non-loopback bind requires `DECOMPILER_HTTP_TOKEN`. Put the server behind HTTPS for remote use.

HTTP paths refer to the server machine's filesystem, not the MCP client's filesystem. The client must make the input available to the server through a shared mount or use a local stdio deployment.

For an MCP client that supports streamable HTTP, configure the server URL as `http://127.0.0.1:8080/mcp`. When `DECOMPILER_HTTP_TOKEN` is set, send `Authorization: Bearer <token>` with MCP requests. Do not expose an unauthenticated non-loopback endpoint.

## Tools

- `decompiler_inspect_input`: list class entries in a class file, archive, or directory.
- `decompiler_search_methods`: list or search declared methods by exact name or Java regex in one class or a bounded package/class prefix.
- `decompiler_search_fields`: list or search declared fields by exact name or Java regex in one class or a bounded package/class prefix.
- `decompiler_get_method_code`: return only one Vineflower-decompiled Java method body. Use a JVM descriptor for overloaded methods.
- `decompiler_decompile_class`: decompile a class or bounded package prefix with either backend. Archives and directories require `className` or `classPrefix`.
- `decompiler_read_result`: read a bounded range from a cached result.
- `decompiler_get_capabilities`: inspect backend versions, supported features and options, worker availability, allowed roots, and limits.

Use `className` for one class or `classPrefix` for a bounded package/class prefix. Do not provide both.
Member search tools accept either an exact `name` or RE2-compatible `nameRegex` filter, plus `limit` and `offset` pagination. They report declared members, including constructors and synthetic/bridge members with flags.
The `methodName` and optional JVM `descriptor` parameters on `decompiler_get_method_code` select one exact method. It is supported by Vineflower; Fernflower's current public CLI does not expose method-level selection.

### Agent Discovery

MCP clients should use the server's protocol metadata rather than relying on this README:

1. Read the `initialize` response. Its instructions describe the recommended `capabilities -> inspect -> decompile -> read_result` workflow.
2. Read `tools/list`. Each tool includes parameter descriptions, input constraints, output schemas, and read-only annotations.
3. Call `decompiler_get_capabilities` before choosing a backend or option. Use its feature matrix instead of guessing backend support.
4. Call `decompiler_inspect_input` for archives and directories. Use an exact returned entry or a bounded prefix as the target.
5. Call `decompiler_search_methods` or `decompiler_search_fields` to locate declared members. Use `name` for exact matching or `nameRegex` for Java regular expressions, never both.
6. Call `decompiler_get_method_code` with the selected class, method name, and descriptor to retrieve only a Vineflower-decompiled method body.
7. Call `decompiler_decompile_class` when full class or package source is needed. Its structured result contains `resultId`, backend/version metadata, files, warnings, and a `truncated` flag.
8. Call `decompiler_read_result` with `nextOffset` when a paginated search or cached source text has more content. A completed page has `hasMore: false` and `nextOffset: null`.

All successful tool calls expose structured JSON content and also include JSON text content for clients that do not yet consume structured tool results. Tool errors use the structured shape `{ "errorCode": "...", "message": "..." }` and set `isError` to `true`.

## Configuration

- `DECOMPILER_ALLOWED_ROOTS`: platform-separated allowed filesystem roots. Defaults to the current directory.
- `VINEFLOWER_WORKER`: optional Vineflower worker executable path.
- `FERNFLOWER_WORKER`: optional Fernflower worker executable path.
- `DECOMPILER_WORKER_TIMEOUT_SECONDS`: worker timeout, default `120`.
- `DECOMPILER_WORKER_MAX_HEAP_MB`: maximum worker JVM heap, default `512`.
- `DECOMPILER_MAX_OUTPUT_CHARS`: maximum decompiled output, default `200000`.
- `DECOMPILER_MAX_FILES`: maximum returned source files, default `20`.
- `DECOMPILER_MAX_CLASSES`: maximum inspected classes, default `500`.
- `DECOMPILER_HTTP_HOST`: HTTP bind address, default `127.0.0.1`.
- `DECOMPILER_HTTP_PORT`: HTTP port, default `8080`.
- `DECOMPILER_HTTP_TOKEN`: bearer token for HTTP authentication.
- `DECOMPILER_HTTP_ORIGINS`: comma-separated allowed HTTP origins.

The host validates paths before starting a worker. Workers receive one JSON-lines request and return one JSON-lines response. A worker process is terminated, including descendants, when it exceeds its timeout.

## Licensing

The project integrates Apache-2.0 licensed Vineflower, Fernflower, the MCP Java SDK, and their dependencies. Preserve the upstream notices when redistributing built distributions.
