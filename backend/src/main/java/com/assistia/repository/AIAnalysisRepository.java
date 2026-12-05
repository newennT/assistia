package com.assistia.repository;

import com.assistia.entity.AIAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AIAnalysisRepository extends JpaRepository<AIAnalysis, Long> {
    List<AIAnalysis> findAllByTicket_IdOrderByCreatedAtDesc(Long ticketId);
    Optional<AIAnalysis> findByTicket_IdAndIntegrationIdempotencyKey(Long ticketId, String integrationIdempotencyKey);
    Optional<AIAnalysis> findByIdAndTicket_Id(Long id, Long ticketId);
}
