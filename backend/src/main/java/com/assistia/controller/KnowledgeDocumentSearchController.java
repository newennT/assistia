package com.assistia.controller;

import com.assistia.dto.knowledge.KnowledgeDocumentSearchRequest;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.service.KnowledgeDocumentSearchService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/knowledge-documents")
public class KnowledgeDocumentSearchController {
    private final KnowledgeDocumentSearchService searchService;

    public KnowledgeDocumentSearchController(KnowledgeDocumentSearchService searchService) {
        this.searchService = searchService;
    }

    @PostMapping("/search")
    public List<KnowledgeDocumentSearchResult> search(
            @Valid @RequestBody KnowledgeDocumentSearchRequest request) {
        return searchService.search(request.question(), request.limit());
    }
}
