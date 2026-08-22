package com.zylquinal.decompiler.host;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MethodSourceExtractorTest {
    @Test
    void extractsOnlyTheSelectedMethodBody() {
        String source = """
                class Sample {
                    int helper() { return 0; }
                    int caller() { if (target(1) > 0) { return target(1); } return 0; }
                    int target(int value) {
                        if (value > 0) { return value; }
                        return 0;
                    }
                }
                """;
        var classInfo = new ClassFileInspector.ClassInfo("Sample", "java/lang/Object", List.of(), List.of(), List.of());
        var method = new ClassFileInspector.MethodInfo("target", "(I)I", null, List.of(), 0, "", false, false, false, false);

        assertEquals("if (value > 0) { return value; }\n        return 0;",
                MethodSourceExtractor.extract(source, classInfo, method));
    }

    @Test
    void extractsConstructorBodyUsingTheClassName() {
        String source = "class Sample { Sample() { value(); } void value() {} }";
        var classInfo = new ClassFileInspector.ClassInfo("Sample", "java/lang/Object", List.of(), List.of(), List.of());
        var method = new ClassFileInspector.MethodInfo("<init>", "()V", null, List.of(), 0, "", true, false, false, false);

        assertEquals("value();", MethodSourceExtractor.extract(source, classInfo, method));
    }
}
