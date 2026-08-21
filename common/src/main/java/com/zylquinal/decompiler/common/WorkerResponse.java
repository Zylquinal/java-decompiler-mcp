package com.zylquinal.decompiler.common;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record WorkerResponse(
        int protocolVersion,
        boolean success,
        String backend,
        String version,
        List<WorkerFile> files,
        List<String> warnings,
        String errorCode,
        String errorMessage) {

    public WorkerResponse {
        files = files == null ? List.of() : List.copyOf(files);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public static WorkerResponse success(String backend, String version, List<WorkerFile> files,
                                         List<String> warnings) {
        return new WorkerResponse(1, true, backend, version, files, warnings, null, null);
    }

    public static WorkerResponse failure(String backend, String version, String code, String message) {
        return new WorkerResponse(1, false, backend, version, List.of(), List.of(), code, message);
    }
}
