package com.zylquinal.decompiler.host;

import com.zylquinal.decompiler.common.WorkerFile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResultStoreTest {
    @Test
    void storesSourceWithStableFileHeaders() {
        ResultStore store = new ResultStore();
        String id = store.put("vineflower", "1.12.0",
                List.of(new WorkerFile("A.java", "A", "class A {}")));

        ResultStore.StoredResult result = store.get(id);

        assertEquals("// ===== A.java =====\nclass A {}", result.text());
    }
}
