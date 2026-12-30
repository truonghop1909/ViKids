package com.vikids.social.chat.repository;

import com.vikids.social.chat.entity.ConversationRoleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationRoleRepository extends JpaRepository<ConversationRoleEntity, String> {
}
