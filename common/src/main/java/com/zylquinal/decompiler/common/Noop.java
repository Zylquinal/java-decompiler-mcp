package com.zylquinal.decompiler.common;

public final class Noop {
    private Noop() {
    }

    public static void main(String[] args) {
        throw new IllegalStateException("The common module is not executable");
    }
}
