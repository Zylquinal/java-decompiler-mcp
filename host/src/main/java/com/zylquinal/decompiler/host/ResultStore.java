package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.WorkerFile;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ResultStore {
    private static final int MAX_RESULTS = 32;
    private final Map<String, StoredResult> results = new ConcurrentHashMap<>();
    private final ArrayDeque<String> order = new ArrayDeque<>();

    public String put(String backend, String version, List<WorkerFile> files) {
        String id = UUID.randomUUID().toString();
        StoredResult result = new StoredResult(id, backend, version, files, Instant.now());
        synchronized (order) {
            results.put(id, result);
            order.addLast(id);
            while (order.size() > MAX_RESULTS) {
                results.remove(order.removeFirst());
            }
        }
        return id;
    }

    public StoredResult get(String id) {
        StoredResult result = results.get(id);
        if (result == null) {
            throw new ValidationException("RESULT_NOT_FOUND", "resultId is unknown or has expired");
        }
        return result;
    }

    public record StoredResult(String id, String backend, String version, List<WorkerFile> files, Instant createdAt) {
        public StoredResult {
            files = List.copyOf(files);
        }

        public String text() {
            List<String> sections = new ArrayList<>();
            for (WorkerFile file : files) {
                sections.add("// ===== " + file.entryName() + " =====\n" + file.content());
            }
            return String.join("\n\n", sections);
        }
    }
}
