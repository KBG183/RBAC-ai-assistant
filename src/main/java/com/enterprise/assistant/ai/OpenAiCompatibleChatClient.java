package com.enterprise.assistant.ai;

import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OpenAiCompatibleChatClient implements ChatClient {
    private final RestClient client;
    private final String model;

    public OpenAiCompatibleChatClient(
            @Qualifier("aiRestClient") RestClient client,
            AiProperties properties) {
        this.client = client;
        this.model = properties.chatModel();
    }

    @Override
    public String chat(String systemPrompt, String userPrompt) {
        Request request = new Request(model, List.of(
                new Message("system", systemPrompt), new Message("user", userPrompt)));
        Response response = client.post().uri("/chat/completions").body(request)
                .retrieve().body(Response.class);
        if (response == null || response.choices() == null || response.choices().isEmpty()
                || response.choices().get(0) == null || response.choices().get(0).message() == null) {
            throw new IllegalStateException("The AI provider returned no chat message.");
        }
        String content = response.choices().get(0).message().content();
        if (content == null || content.isBlank()) {
            throw new IllegalStateException("The AI provider returned an empty answer.");
        }
        return content;
    }

    private record Request(String model, List<Message> messages) {}
    private record Message(String role, String content) {}
    private record Response(List<Choice> choices) {}
    private record Choice(Message message) {}
}
