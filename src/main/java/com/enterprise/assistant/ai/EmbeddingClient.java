package com.enterprise.assistant.ai;

public interface EmbeddingClient {
    float[] embed(String text);
}
