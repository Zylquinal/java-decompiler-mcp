package com.zylquinal.decompiler.common;

import com.fasterxml.jackson.core.JsonProcessingException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;

public final class WorkerIo {
    private static final int MAX_REQUEST_CHARS = 2_000_000;

    private WorkerIo() {
    }

    public static void run(String backend, Function<WorkerRequest, WorkerResponse> handler) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            if (line == null || line.length() > MAX_REQUEST_CHARS) {
                write(writer, WorkerResponse.failure(backend, "unknown", "INVALID_REQUEST",
                        "Worker request is missing or exceeds the maximum size"));
                return;
            }

            WorkerRequest request = JsonSupport.mapper().readValue(line, WorkerRequest.class);
            WorkerResponse response = handler.apply(request);
            write(writer, response);
        }
        catch (Exception exception) {
            System.err.println("Worker failed: " + exception.getMessage());
            exception.printStackTrace(System.err);
        }
    }

    private static void write(BufferedWriter writer, WorkerResponse response) throws IOException {
        try {
            writer.write(JsonSupport.mapper().writeValueAsString(response));
            writer.newLine();
            writer.flush();
        }
        catch (JsonProcessingException exception) {
            throw new IOException("Unable to serialize worker response", exception);
        }
    }
}
