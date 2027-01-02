package com.xammer.cloud.xamai.chat;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface XamaiChatTurnRepository extends JpaRepository<XamaiChatTurn, Long> {

    List<XamaiChatTurn> findByConversationIdOrderByIdAsc(String conversationId);

    Optional<XamaiChatTurn> findByIdAndClientIdAndUserId(Long id, Long clientId, Long userId);

    @Modifying
    @Query("delete from XamaiChatTurn t where t.conversationId = :conversationId")
    int deleteByConversationId(@Param("conversationId") String conversationId);

    @Modifying
    @Query("delete from XamaiChatTurn t where t.conversationId in "
            + "(select c.id from XamaiConversation c where c.updatedAt < :before)")
    int deleteForConversationsOlderThan(@Param("before") Instant before);
}
