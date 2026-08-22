package com.zylquinal.decompiler.host;

public class MemberFixture<T> {
    public static final String CONSTANT = "constant";
    private int count;

    public MemberFixture() {
    }

    public void alpha(String value) {
        count += value.length();
    }

    public int overloaded(int value) {
        return value + 1;
    }

    public int overloaded(String value) {
        return value.length();
    }

    private static void hidden() {
    }
}
