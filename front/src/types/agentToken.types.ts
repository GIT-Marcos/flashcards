export interface AgentTokenResponse {
    id: number;
    name: string;
    createdAt: string;
    lastUsedAt: string | null;
}

export interface AgentTokenCreatedResponse {
    token: string;
    id: number;
    name: string;
    createdAt: string;
}

export interface CreateAgentTokenRequest {
    name: string;
}
