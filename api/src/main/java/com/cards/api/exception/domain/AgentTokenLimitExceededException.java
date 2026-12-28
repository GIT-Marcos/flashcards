package com.cards.api.exception.domain;

import org.springframework.http.HttpStatus;

public class AgentTokenLimitExceededException extends DomainException {

    public AgentTokenLimitExceededException(int maxActiveTokens) {
        super("The maximum of %d active agent tokens has been reached. Revoke one before creating another."
                .formatted(maxActiveTokens), HttpStatus.CONFLICT);
    }
}
