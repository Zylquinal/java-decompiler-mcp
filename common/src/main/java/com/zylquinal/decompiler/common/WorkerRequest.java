package com.zylquinal.decompiler.common;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record WorkerRequest(
        int protocolVersion,
        String operation,
        String source,
        List<String> libraries,
        String className,
        String method,
        String classPrefix,
        Map<String, Object> options,
        int maxOutputChars,
        int maxFiles) {

    public WorkerRequest {
        libraries = libraries == null ? List.of() : List.copyOf(libraries);
        options = options == null ? Map.of() : Map.copyOf(options);
    }
}
