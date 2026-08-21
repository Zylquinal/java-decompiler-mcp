package com.zylquinal.decompiler.host;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.zylquinal.decompiler.common.JsonSupport;
import com.zylquinal.decompiler.common.WorkerRequest;
import com.zylquinal.decompiler.common.WorkerResponse;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class WorkerRunner {
    private static final int MAX_STDOUT_CHARS = 4_000_000;
    private static final int MAX_STDERR_CHARS = 1_000_000;

    private final ServerConfig config;
    private final Semaphore concurrency = new Semaphore(2);

    public WorkerRunner(ServerConfig config) {
        this.config = config;
    }

    public WorkerResponse run(Backend backend, WorkerRequest request) {
        Path executable = backend == Backend.VINEFLOWER ? config.vineflowerWorker() : config.fernflowerWorker();
        Process process = null;
        ExecutorService readers = Executors.newFixedThreadPool(3);
        boolean permit = false;
        try {
            try {
                permit = concurrency.tryAcquire(config.workerTimeout().toMillis(), TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new WorkerException("WORKER_BUSY", "interrupted while waiting for a worker slot");
            }
            if (!permit) {
                throw new WorkerException("WORKER_BUSY", "all worker slots are busy");
            }
            long deadline = System.nanoTime() + config.workerTimeout().toNanos();
            ProcessBuilder processBuilder = new ProcessBuilder(List.of(executable.toString(), "--worker"))
                    .redirectErrorStream(false);
            String existingJvmOptions = processBuilder.environment().getOrDefault("JAVA_TOOL_OPTIONS", "");
            processBuilder.environment().put("JAVA_TOOL_OPTIONS",
                    (existingJvmOptions + " -Xmx" + config.workerMaxHeapMb() + "m").trim());
            process = processBuilder.start();

            Process runningProcess = process;
            Future<String> stdout = readers.submit(() -> readLine(runningProcess.getInputStream(), MAX_STDOUT_CHARS));
            Future<String> stderr = readers.submit(() -> readAll(runningProcess.getErrorStream(), MAX_STDERR_CHARS));
            Future<?> requestWriter = readers.submit(() -> {
                writeRequest(runningProcess, request);
                return null;
            });

            requestWriter.get(remainingMillis(deadline), TimeUnit.MILLISECONDS);

            if (!process.waitFor(remainingMillis(deadline), TimeUnit.MILLISECONDS)) {
                destroyTree(process);
                throw new WorkerException("WORKER_TIMEOUT", "decompiler worker exceeded the configured timeout");
            }

            String responseLine = stdout.get(1, TimeUnit.SECONDS);
            String diagnostics = stderr.get(1, TimeUnit.SECONDS).trim();
            if (responseLine == null || responseLine.isBlank()) {
                throw new WorkerException("WORKER_FAILED",
                        diagnostics.isBlank() ? "worker returned no response" : diagnostics);
            }
            WorkerResponse response = JsonSupport.mapper().readValue(responseLine, WorkerResponse.class);
            validateResponse(backend, request, response);
            if (!response.success()) {
                String message = response.errorMessage();
                if (message == null || message.isBlank()) {
                    message = diagnostics.isBlank() ? "worker failed" : diagnostics;
                }
                throw new WorkerException(response.errorCode() == null ? "WORKER_FAILED" : response.errorCode(), message);
            }
            return response;
        }
        catch (WorkerException exception) {
            throw exception;
        }
        catch (TimeoutException exception) {
            if (process != null) {
                destroyTree(process);
            }
            throw new WorkerException("WORKER_TIMEOUT", "worker response was not received in time");
        }
        catch (IOException | InterruptedException | ExecutionException exception) {
            if (process != null) {
                destroyTree(process);
            }
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new WorkerException("WORKER_FAILED", safeMessage(exception));
        }
        finally {
            readers.shutdownNow();
            if (process != null && process.isAlive()) {
                destroyTree(process);
            }
            if (permit) {
                concurrency.release();
            }
        }
    }

    private static void writeRequest(Process process, WorkerRequest request) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8))) {
            writer.write(JsonSupport.mapper().writeValueAsString(request));
            writer.newLine();
            writer.flush();
        }
        catch (JsonProcessingException exception) {
            throw new IOException("unable to serialize worker request", exception);
        }
    }

    private static String readLine(InputStream input, int maxChars) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
        StringBuilder result = new StringBuilder();
            boolean overflow = false;
            int value;
            while ((value = reader.read()) != -1) {
                if (value == '\n') {
                    if (overflow) {
                        throw new IOException("worker response exceeded the maximum size");
                    }
                    return result.toString();
                }
                if (result.length() >= maxChars) {
                    overflow = true;
                }
                else if (value != '\r') {
                    result.append((char) value);
                }
            }
            if (overflow) {
                throw new IOException("worker response exceeded the maximum size");
            }
            return result.isEmpty() ? null : result.toString();
        }
    }

    private static String readAll(InputStream input, int maxChars) throws IOException {
        StringBuilder result = new StringBuilder();
        try (InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (result.length() < maxChars) {
                    result.append(buffer, 0, Math.min(count, maxChars - result.length()));
                }
            }
        }
        return result.toString();
    }

    private static long remainingMillis(long deadline) throws TimeoutException {
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0) {
            throw new TimeoutException("worker deadline exceeded");
        }
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
    }

    private static void destroyTree(Process process) {
        ProcessHandle handle = process.toHandle();
        handle.descendants().forEach(child -> {
            child.destroyForcibly();
        });
        process.destroyForcibly();
        try {
            process.waitFor(1, TimeUnit.SECONDS);
        }
        catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private static void validateResponse(Backend backend, WorkerRequest request, WorkerResponse response) {
        if (response.protocolVersion() != 1) {
            throw new WorkerException("WORKER_PROTOCOL_ERROR", "unsupported worker protocol version");
        }
        if (!backend.id().equals(response.backend())) {
            throw new WorkerException("WORKER_PROTOCOL_ERROR", "worker backend does not match the request");
        }
        if (!response.success()) {
            return;
        }
        if (response.files().size() > request.maxFiles()) {
            throw new WorkerException("WORKER_PROTOCOL_ERROR", "worker returned too many files");
        }
        int outputChars = 0;
        for (var file : response.files()) {
            if (file == null || file.entryName() == null || file.qualifiedName() == null || file.content() == null) {
                throw new WorkerException("WORKER_PROTOCOL_ERROR", "worker returned an incomplete file result");
            }
            outputChars += file.content().length();
            if (outputChars > request.maxOutputChars()) {
                throw new WorkerException("WORKER_PROTOCOL_ERROR", "worker returned too much source content");
            }
        }
    }
}
