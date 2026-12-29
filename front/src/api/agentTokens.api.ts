import apiClient from './client';
import type {
    AgentTokenCreatedResponse,
    AgentTokenResponse,
    CreateAgentTokenRequest,
} from '@/types/agentToken.types';

const BASE_PATH = '/users/me/agent-tokens';

export async function getAgentTokens(): Promise<AgentTokenResponse[]> {
    const response = await apiClient.get<AgentTokenResponse[]>(BASE_PATH);
    return response.data;
}

export async function createAgentToken(data: CreateAgentTokenRequest): Promise<AgentTokenCreatedResponse> {
    const response = await apiClient.post<AgentTokenCreatedResponse>(BASE_PATH, data);
    return response.data;
}

export async function revokeAgentToken(tokenId: number): Promise<void> {
    await apiClient.delete(`${BASE_PATH}/${tokenId}`);
}
