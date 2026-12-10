package com.enterprise.assistant.rag;

import com.enterprise.assistant.security.AssistantUserPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/rag")
public class RagController {
    private final RagQueryService service;

    public RagController(RagQueryService service) {
        this.service = service;
    }

    @PostMapping("/query")
    public RagQueryResponse query(
            @Valid @RequestBody RagQueryRequest request,
            @AuthenticationPrincipal AssistantUserPrincipal principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required.");
        }
        return service.query(request, principal);
    }
}
