package com.enterprise.assistant.ai;

public interface ChatClient {
    String chat(String systemPrompt, String userPrompt);
}
