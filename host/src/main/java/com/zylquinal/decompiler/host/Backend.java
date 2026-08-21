package com.zylquinal.decompiler.host;

import java.util.Locale;

public enum Backend {
    VINEFLOWER("vineflower"),
    FERNFLOWER("fernflower");

    private final String id;

    Backend(String id) {
        this.id = id;
    }

    public String id() {
        return id;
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
