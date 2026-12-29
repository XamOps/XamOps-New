package com.xammer.cloud.xamai.chat;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface XamaiConversationRepository extends JpaRepository<XamaiConversation, String> {

    List<XamaiConversation> findByClientIdAndUserIdOrderByUpdatedAtDesc(Long clientId, Long userId, Pageable page);

    Optional<XamaiConversation> findByIdAndClientIdAndUserId(String id, Long clientId, Long userId);

    @Modifying
    @Query("delete from XamaiConversation c where c.updatedAt < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
