package com.zylquinal.decompiler.fernflower;

import com.zylquinal.decompiler.common.BackendVersions;
import com.zylquinal.decompiler.common.WorkerFile;
import com.zylquinal.decompiler.common.WorkerIo;
import com.zylquinal.decompiler.common.WorkerRequest;
import com.zylquinal.decompiler.common.WorkerResponse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler;

public final class FernflowerWorker {
    private static final String BACKEND = "fernflower";
    private static final String VERSION = BackendVersions.FERNFLOWER;
    private static final Map<String, String> OPTION_NAMES = optionNames();

    private FernflowerWorker() {
    }

    public static void main(String[] args) {
        WorkerIo.run(BACKEND, FernflowerWorker::decompile);
    }

    private static WorkerResponse decompile(WorkerRequest request) {
        if (!"decompile".equals(request.operation())) {
            return WorkerResponse.failure(BACKEND, VERSION, "UNSUPPORTED_OPERATION",
                    "Only the decompile operation is supported");
        }

        if (request.source() == null || request.source().isBlank()) {
            return WorkerResponse.failure(BACKEND, VERSION, "INVALID_REQUEST", "A source path is required");
        }

        Path output = null;
        try {
            output = Files.createTempDirectory("fernflower-output-");
            List<String> command = new ArrayList<>();
            for (Map.Entry<String, Object> option : request.options().entrySet()) {
                String shortName = OPTION_NAMES.get(option.getKey());
                if (shortName == null) {
                    return WorkerResponse.failure(BACKEND, VERSION, "UNSUPPORTED_OPTION",
                            "Fernflower option is not supported: " + option.getKey());
                }
                command.add("-" + shortName + "=" + optionValue(option.getValue()));
            }
            if (request.className() != null && !request.className().isBlank()) {
                command.add("-only=" + request.className());
            }
            if (request.classPrefix() != null && !request.classPrefix().isBlank()) {
                command.add("-only=" + request.classPrefix());
            }
            for (String library : request.libraries()) {
                command.add("-e=" + library);
            }
            command.add(request.source());
            command.add(output.toString());

            String processOutput = invokeConsoleDecompiler(command);

            ReadSources sources = readSources(output, request.maxOutputChars(), request.maxFiles());
            List<String> warnings = new ArrayList<>();
            if (!processOutput.isBlank()) {
                warnings.add(processOutput.length() > 10_000 ? processOutput.substring(0, 10_000) : processOutput);
            }
            warnings.addAll(sources.warnings());
            return WorkerResponse.success(BACKEND, VERSION, sources.files(), warnings);
        }
        catch (Exception exception) {
            return WorkerResponse.failure(BACKEND, VERSION, "DECOMPILATION_FAILED", safeMessage(exception));
        }
        finally {
            deleteTree(output);
        }
    }

    private static String optionValue(Object value) {
        if (value instanceof Boolean booleanValue) {
            return booleanValue ? "1" : "0";
        }
        return String.valueOf(value);
    }

    private static Map<String, String> optionNames() {
        Map<String, String> names = new HashMap<>();
        names.put("decompile-generics", "dgs");
        names.put("rename-members", "ren");
        names.put("include-classpath", "iec");
        names.put("include-runtime", "jrt");
        names.put("remove-synthetic", "rsy");
        names.put("use-lvt-names", "udv");
        names.put("use-method-parameters", "ump");
        names.put("log-level", "log");
        return Map.copyOf(names);
    }

    private static String invokeConsoleDecompiler(List<String> command) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(new CappedOutputStream(output, 1_000_000), true, StandardCharsets.UTF_8);
        PrintStream previousOut = System.out;
        PrintStream previousErr = System.err;
        try {
            System.setOut(capture);
            System.setErr(capture);
            ConsoleDecompiler.main(command.toArray(String[]::new));
            return output.toString(StandardCharsets.UTF_8).trim();
        }
        finally {
            System.setOut(previousOut);
            System.setErr(previousErr);
            capture.close();
        }
    }

    private static ReadSources readSources(Path output, int requestedMaxOutputChars, int requestedMaxFiles)
            throws IOException {
        int maxChars = requestedMaxOutputChars > 0 ? Math.min(requestedMaxOutputChars, 2_000_000) : 200_000;
        int maxFiles = requestedMaxFiles > 0 ? Math.min(requestedMaxFiles, 500) : 20;
        List<WorkerFile> files = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int remaining = maxChars;
        boolean truncated = false;
        try (var paths = Files.walk(output)) {
            for (Path path : paths.sorted().toList()) {
                if (!Files.isRegularFile(path) || !path.getFileName().toString().endsWith(".java")) {
                    continue;
                }
                if (files.size() >= maxFiles || remaining <= 0) {
                    truncated = true;
                    break;
                }
                LimitedContent content = readLimited(path, remaining);
                String limited = content.text();
                String entryName = output.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
                files.add(new WorkerFile(entryName, entryName.substring(0, entryName.length() - 5), limited));
                remaining -= limited.length();
                if (content.truncated()) {
                    truncated = true;
                }
            }
        }
        if (truncated) {
            warnings.add("Output was truncated at the configured worker limit");
        }
        return new ReadSources(List.copyOf(files), List.copyOf(warnings));
    }

    private static LimitedContent readLimited(Path path, int maxChars) throws IOException {
        StringBuilder content = new StringBuilder(Math.min(maxChars, 8192));
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            char[] buffer = new char[Math.min(8192, maxChars + 1)];
            int count = reader.read(buffer);
            while (count != -1) {
                int remaining = maxChars - content.length();
                if (count > remaining) {
                    content.append(buffer, 0, Math.max(0, remaining));
                    return new LimitedContent(content.toString(), true);
                }
                content.append(buffer, 0, count);
                if (content.length() == maxChars) {
                    return new LimitedContent(content.toString(), reader.read() != -1);
                }
                count = reader.read(buffer);
            }
        }
        return new LimitedContent(content.toString(), false);
    }

    private record ReadSources(List<WorkerFile> files, List<String> warnings) {
    }

    private record LimitedContent(String text, boolean truncated) {
    }

    private static final class CappedOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate;
        private final int maximum;

        private CappedOutputStream(ByteArrayOutputStream delegate, int maximum) {
            this.delegate = delegate;
            this.maximum = maximum;
        }

        @Override
        public void write(int value) {
            if (delegate.size() < maximum) {
                delegate.write(value);
            }
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            int remaining = maximum - delegate.size();
            if (remaining > 0) {
                delegate.write(bytes, offset, Math.min(length, remaining));
            }
        }
    }

    private static void deleteTree(Path root) {
        if (root == null) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                }
                catch (IOException ignored) {
                }
            });
        }
        catch (IOException ignored) {
        }
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }
}
