package com.zylquinal.decompiler.vineflower;

import com.zylquinal.decompiler.common.BackendVersions;
import com.zylquinal.decompiler.common.WorkerFile;
import com.zylquinal.decompiler.common.WorkerIo;
import com.zylquinal.decompiler.common.WorkerRequest;
import com.zylquinal.decompiler.common.WorkerResponse;
import org.jetbrains.java.decompiler.api.Decompiler;
import org.jetbrains.java.decompiler.main.extern.IResultSaver;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.Manifest;

public final class VineflowerWorker {
    private static final String BACKEND = "vineflower";
    private static final String VERSION = BackendVersions.VINEFLOWER;

    private VineflowerWorker() {
    }

    public static void main(String[] args) {
        WorkerIo.run(BACKEND, VineflowerWorker::decompile);
    }

    private static WorkerResponse decompile(WorkerRequest request) {
        if (!"decompile".equals(request.operation())) {
            return WorkerResponse.failure(BACKEND, VERSION, "UNSUPPORTED_OPERATION",
                    "Only the decompile operation is supported");
        }
        if (request.source() == null || request.source().isBlank()) {
            return WorkerResponse.failure(BACKEND, VERSION, "INVALID_REQUEST", "A source path is required");
        }

        CapturingResultSaver saver = new CapturingResultSaver(request.maxOutputChars(), request.maxFiles());
        try {
            Decompiler.Builder builder = Decompiler.builder()
                    .inputs(new File(request.source()))
                    .output(saver);

            if (!request.libraries().isEmpty()) {
                builder.libraries(request.libraries().stream().map(File::new).toArray(File[]::new));
            }
            if (request.className() != null && !request.className().isBlank()) {
                builder.allowedPrefixes(request.className());
            }
            if (request.classPrefix() != null && !request.classPrefix().isBlank()) {
                builder.allowedPrefixes(request.classPrefix());
            }
            if (request.method() != null && !request.method().isBlank()) {
                builder.option("method-to-decompile", request.method());
            }
            for (Map.Entry<String, Object> option : request.options().entrySet()) {
                builder.option(option.getKey(), option.getValue());
            }

            builder.build().decompile();
            return WorkerResponse.success(BACKEND, VERSION, saver.files(), saver.warnings());
        }
        catch (Exception exception) {
            return WorkerResponse.failure(BACKEND, VERSION, "DECOMPILATION_FAILED", safeMessage(exception));
        }
        finally {
            try {
                saver.close();
            }
            catch (Exception ignored) {
                // There are no external resources in the in-memory saver.
            }
        }
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private static final class CapturingResultSaver implements IResultSaver {
        private final int maxOutputChars;
        private final int maxFiles;
        private final List<WorkerFile> files = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private int outputChars;

        private CapturingResultSaver(int requestedMaxOutputChars, int requestedMaxFiles) {
            maxOutputChars = requestedMaxOutputChars > 0 ? Math.min(requestedMaxOutputChars, 2_000_000) : 200_000;
            maxFiles = requestedMaxFiles > 0 ? Math.min(requestedMaxFiles, 500) : 20;
        }

        private void add(String entryName, String qualifiedName, String content) {
            if (content == null || files.size() >= maxFiles) {
                if (files.size() >= maxFiles) {
                    warnings.add("Output file limit reached; additional classes were omitted");
                }
                return;
            }

            int remaining = maxOutputChars - outputChars;
            if (remaining <= 0) {
                warnings.add("Output character limit reached; additional classes were omitted");
                return;
            }

            String limited = content.length() <= remaining ? content : content.substring(0, remaining);
            outputChars += limited.length();
            files.add(new WorkerFile(entryName, qualifiedName, limited));
            if (limited.length() < content.length()) {
                warnings.add("Output was truncated at the configured character limit");
            }
        }

        private List<WorkerFile> files() {
            return List.copyOf(files);
        }

        private List<String> warnings() {
            return List.copyOf(warnings);
        }

        @Override
        public void saveFolder(String path) {
        }

        @Override
        public void copyFile(String source, String path, String entryName) {
        }

        @Override
        public void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping) {
            add(entryName, qualifiedName, content);
        }

        @Override
        public void createArchive(String path, String archiveName, Manifest manifest) {
        }

        @Override
        public void saveDirEntry(String path, String archiveName, String entryName) {
        }

        @Override
        public void copyEntry(String source, String path, String archiveName, String entry) {
        }

        @Override
        public void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName,
                                   String content) {
            add(entryName, qualifiedName, content);
        }

        @Override
        public void closeArchive(String path, String archiveName) {
        }
    }
}
