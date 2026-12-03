package com.assistia.controller;

import com.assistia.dto.knowledge.KnowledgeDocumentAnswerRequest;
import com.assistia.dto.knowledge.KnowledgeDocumentAnswerResponse;
import com.assistia.service.KnowledgeDocumentAnswerService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/knowledge-documents")
public class KnowledgeDocumentAnswerController {
    private final KnowledgeDocumentAnswerService answerService;

    public KnowledgeDocumentAnswerController(KnowledgeDocumentAnswerService answerService) {
        this.answerService = answerService;
    }

    @PostMapping("/answer")
    public KnowledgeDocumentAnswerResponse answer(@Valid @RequestBody KnowledgeDocumentAnswerRequest request) {
        return answerService.answer(request.question());
    }
}
