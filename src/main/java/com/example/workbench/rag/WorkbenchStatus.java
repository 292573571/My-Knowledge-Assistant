package com.example.workbench.rag;

public record WorkbenchStatus(
        String provider,
        String model,
        boolean chatClientAvailable,
        String vectorStore,
        boolean storeConfigured,
        /** 当前向量存储是否真实可达（实测探测，非「Bean 是否存在」）。 */
        boolean storeReachable,
        int documentCount,
        int chunkCount
) {
}
