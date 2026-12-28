package com.cards.api.mapper;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.response.AgentTokenResponse;
import com.cards.api.entity.AgentToken;
import org.springframework.stereotype.Component;

@Component
public class AgentTokenMapper {

    public AgentTokenCreatedResponse toCreatedResponse(AgentToken token, String rawToken) {
        if (token == null) return null;

        return new AgentTokenCreatedResponse(
            rawToken,
            token.getId(),
            token.getName(),
            token.getCreatedAt()
        );
    }

    public AgentTokenResponse toResponse(AgentToken token) {
        if (token == null) return null;

        return new AgentTokenResponse(
            token.getId(),
            token.getName(),
            token.getCreatedAt(),
            token.getLastUsedAt()
        );
    }
}
