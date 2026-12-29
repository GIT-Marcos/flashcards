import {render, screen, waitFor, within} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import {QueryClient, QueryClientProvider} from '@tanstack/react-query';
import {afterEach, beforeAll, beforeEach, describe, expect, it, vi} from 'vitest';
import {toast} from 'sonner';
import {I18nProvider} from '@/i18n/I18nProvider';
import i18n from '@/i18n/config';
import {API_URL} from '@/lib/constants';
import * as agentTokensApi from '@/api/agentTokens.api';
import type {AgentTokenResponse} from '@/types/agentToken.types';
import {AgentTokensSection} from './AgentTokensSection';

vi.mock('@/api/agentTokens.api', () => ({
    getAgentTokens: vi.fn(),
    createAgentToken: vi.fn(),
    revokeAgentToken: vi.fn(),
}));

vi.mock('sonner', () => ({
    toast: {
        success: vi.fn(),
        error: vi.fn(),
    },
}));

const getAgentTokens = vi.mocked(agentTokensApi.getAgentTokens);
const createAgentToken = vi.mocked(agentTokensApi.createAgentToken);
const revokeAgentToken = vi.mocked(agentTokensApi.revokeAgentToken);

const tokens: AgentTokenResponse[] = [
    {
        id: 1,
        name: 'Claude Code',
        createdAt: '2026-01-01T10:00:00Z',
        lastUsedAt: '2026-01-02T10:00:00Z',
    },
    {
        id: 2,
        name: 'Cursor',
        createdAt: '2026-01-03T10:00:00Z',
        lastUsedAt: null,
    },
];

function renderSection() {
    const queryClient = new QueryClient({
        defaultOptions: {
            queries: {retry: false},
            mutations: {retry: false},
        },
    });
    return render(
        <I18nProvider>
            <QueryClientProvider client={queryClient}>
                <AgentTokensSection/>
            </QueryClientProvider>
        </I18nProvider>
    );
}

beforeAll(async () => {
    await i18n.changeLanguage('en');
});

beforeEach(() => {
    vi.clearAllMocks();
});

afterEach(() => {
    vi.restoreAllMocks();
});

describe('AgentTokensSection', () => {
    it('renders the active tokens with name, created date and last used info', async () => {
        getAgentTokens.mockResolvedValue(tokens);

        renderSection();

        expect(await screen.findByText('Claude Code')).toBeInTheDocument();
        expect(screen.getByText('Cursor')).toBeInTheDocument();
        expect(screen.getAllByText(/Created/)).toHaveLength(2);
        expect(screen.getByText('Never used')).toBeInTheDocument();
        expect(screen.getByRole('button', {name: 'Revoke Claude Code'})).toBeInTheDocument();
    });

    it('shows the new token value only once after creation', async () => {
        const created = {
            token: 'fat_secret_value',
            id: 3,
            name: 'My Agent',
            createdAt: '2026-01-04T10:00:00Z',
        };
        getAgentTokens
            .mockResolvedValueOnce([])
            .mockResolvedValueOnce([
                {...created, lastUsedAt: null},
            ]);
        createAgentToken.mockResolvedValue(created);

        renderSection();
        const user = userEvent.setup();
        const writeText = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue(undefined);

        await screen.findByText("You don't have any active tokens yet.");
        await user.type(screen.getByLabelText('Token name'), 'My Agent');
        await user.click(screen.getByRole('button', {name: 'Create token'}));

        expect(createAgentToken).toHaveBeenCalledWith({name: 'My Agent'});

        const status = await screen.findByRole('status');
        expect(within(status).getByText('fat_secret_value')).toBeInTheDocument();
        expect(within(status).getByText(/won't be shown again/)).toBeInTheDocument();
        expect(toast.success).toHaveBeenCalled();

        await user.click(within(status).getByRole('button', {name: 'Copy token'}));
        expect(writeText).toHaveBeenCalledWith('fat_secret_value');

        await user.click(within(status).getByRole('button', {name: "I've saved it"}));
        expect(screen.queryByText('fat_secret_value')).not.toBeInTheDocument();

        await waitFor(() => expect(getAgentTokens).toHaveBeenCalledTimes(2));
        expect(screen.getByText('My Agent')).toBeInTheDocument();
    });

    it('revokes a token after confirmation', async () => {
        getAgentTokens.mockResolvedValueOnce(tokens).mockResolvedValueOnce([tokens[1]]);
        revokeAgentToken.mockResolvedValue(undefined);

        renderSection();
        const user = userEvent.setup();

        await user.click(await screen.findByRole('button', {name: 'Revoke Claude Code'}));

        const dialog = screen.getByRole('dialog', {name: 'Revoke token'});
        expect(within(dialog).getByText(/Claude Code/)).toBeInTheDocument();

        await user.click(within(dialog).getByRole('button', {name: 'Revoke'}));

        expect(revokeAgentToken).toHaveBeenCalledWith(1);
        await waitFor(() => expect(screen.queryByText('Claude Code')).not.toBeInTheDocument());
        expect(toast.success).toHaveBeenCalled();
    });

    it('disables creation when 5 active tokens exist', async () => {
        const fiveTokens: AgentTokenResponse[] = Array.from({length: 5}, (_, i) => ({
            id: i + 1,
            name: `Agent ${i + 1}`,
            createdAt: '2026-01-01T10:00:00Z',
            lastUsedAt: null,
        }));
        getAgentTokens.mockResolvedValue(fiveTokens);

        renderSection();

        await screen.findByText('Agent 1');
        expect(screen.getByRole('button', {name: 'Create token'})).toBeDisabled();
        expect(screen.getByText(/maximum of 5 active tokens/)).toBeInTheDocument();
    });

    it('explains the server cap error when creation returns 409', async () => {
        getAgentTokens.mockResolvedValue([]);
        createAgentToken.mockRejectedValue({
            isAxiosError: true,
            response: {
                status: 409,
                data: {title: 'Business rule violation', detail: 'The maximum of 5 active agent tokens has been reached.'},
            },
        });

        renderSection();
        const user = userEvent.setup();

        await screen.findByText("You don't have any active tokens yet.");
        await user.type(screen.getByLabelText('Token name'), 'My Agent');
        await user.click(screen.getByRole('button', {name: 'Create token'}));

        expect(await screen.findByText(/maximum of 5 active tokens/)).toBeInTheDocument();
    });

    it('shows a copyable MCP snippet with the server URL and Authorization header', async () => {
        getAgentTokens.mockResolvedValue([]);

        renderSection();
        const user = userEvent.setup();
        const writeText = vi.spyOn(navigator.clipboard, 'writeText').mockResolvedValue(undefined);

        expect(await screen.findByText(new RegExp(`${API_URL.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}/mcp`)))
            .toBeInTheDocument();
        expect(screen.getByText(/Authorization/)).toBeInTheDocument();
        expect(screen.getByText(/Bearer YOUR_AGENT_TOKEN/)).toBeInTheDocument();

        await user.click(screen.getByRole('button', {name: 'Copy snippet'}));

        expect(writeText).toHaveBeenCalledTimes(1);
        const copied = writeText.mock.calls[0][0] as string;
        expect(copied).toContain(`${API_URL}/mcp`);
        expect(copied).toContain('Authorization');
        expect(copied).toContain('Bearer YOUR_AGENT_TOKEN');
    });

    it('shows a retry state when loading the token list fails', async () => {
        getAgentTokens.mockRejectedValueOnce(new Error('boom')).mockResolvedValueOnce([]);

        renderSection();
        const user = userEvent.setup();

        expect(await screen.findByText('Something went wrong')).toBeInTheDocument();
        await user.click(screen.getByRole('button', {name: 'Try again'}));

        await waitFor(() => expect(getAgentTokens).toHaveBeenCalledTimes(2));
        expect(await screen.findByText(/don't have any active tokens/)).toBeInTheDocument();
    });
});
