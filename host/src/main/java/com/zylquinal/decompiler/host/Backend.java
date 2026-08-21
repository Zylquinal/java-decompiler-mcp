package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.BackendVersions;

import java.util.Locale;

public enum Backend {
    VINEFLOWER("vineflower", BackendVersions.VINEFLOWER, true),
    FERNFLOWER("fernflower", BackendVersions.FERNFLOWER, false);

    private final String id;
    private final String version;
    private final boolean methodSelection;

    Backend(String id, String version, boolean methodSelection) {
        this.id = id;
        this.version = version;
        this.methodSelection = methodSelection;
    }

    public String id() {
        return id;
    }

    public String version() {
        return version;
    }

    public boolean supportsMethodSelection() {
        return methodSelection;
    }

    public static Backend parse(String value) {
        if (value == null) {
            throw new ValidationException("INVALID_BACKEND", "backend is required");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (Backend backend : values()) {
            if (backend.name().equals(normalized) || backend.id.equals(value.trim().toLowerCase(Locale.ROOT))) {
                return backend;
            }
        }
        throw new ValidationException("INVALID_BACKEND", "backend must be vineflower or fernflower");
    }
}
