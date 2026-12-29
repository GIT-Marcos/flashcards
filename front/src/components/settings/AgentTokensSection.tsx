import {useState} from 'react';
import axios from 'axios';
import {useMutation, useQuery, useQueryClient} from '@tanstack/react-query';
import {toast} from 'sonner';
import {useTranslation} from 'react-i18next';
import {createAgentToken, getAgentTokens, revokeAgentToken} from '@/api/agentTokens.api';
import {Button} from '@/components/ui/Button';
import {Card} from '@/components/ui/Card';
import {Input} from '@/components/ui/Input';
import {Skeleton} from '@/components/ui/Skeleton';
import {ConfirmDialog} from '@/components/shared/ConfirmDialog';
import {ErrorState} from '@/components/shared/ErrorState';
import {agentTokenSchema, type AgentTokenFormData, translateFieldErrors} from '@/lib/validators';
import {getLocalizedErrorMessage} from '@/lib/errors';
import {AGENT_TOKEN_NAME_MAX, API_URL, MAX_AGENT_TOKENS} from '@/lib/constants';
import {formatDate, formatDateTime} from '@/lib/utils';
import type {AgentTokenCreatedResponse, AgentTokenResponse} from '@/types/agentToken.types';

const TOKEN_PLACEHOLDER = 'YOUR_AGENT_TOKEN';

function buildMcpSnippet(token: string): string {
    return JSON.stringify(
        {
            mcpServers: {
                flashcards: {
                    type: 'http',
                    url: `${API_URL.replace(/\/+$/, '')}/mcp`,
                    headers: {
                        Authorization: `Bearer ${token}`,
                    },
                },
            },
        },
        null,
        2
    );
}

export function AgentTokensSection() {
    const {t} = useTranslation();
    const queryClient = useQueryClient();

    const [name, setName] = useState('');
    const [nameError, setNameError] = useState<string | undefined>();
    const [createError, setCreateError] = useState<string | null>(null);
    const [createdToken, setCreatedToken] = useState<AgentTokenCreatedResponse | null>(null);
    const [revokeTarget, setRevokeTarget] = useState<AgentTokenResponse | null>(null);

    const {data, isLoading, isError, refetch} = useQuery({
        queryKey: ['agentTokens'],
        queryFn: getAgentTokens,
    });
    const tokens = data ?? [];
    const atCap = tokens.length >= MAX_AGENT_TOKENS;
    const createDisabled = atCap || isLoading || isError;

    const createMutation = useMutation({
        mutationFn: (form: AgentTokenFormData) =>
            createAgentToken({name: form.name}),
        onSuccess: (created) => {
            setCreatedToken(created);
            setName('');
            setNameError(undefined);
            setCreateError(null);
            queryClient.invalidateQueries({queryKey: ['agentTokens']});
            toast.success(t('toast:agentTokenCreated'));
        },
        onError: (error) => {
            if (axios.isAxiosError(error) && error.response?.status === 409) {
                setCreateError(t('settings:agentTokens.limitReached', {max: MAX_AGENT_TOKENS}));
                queryClient.invalidateQueries({queryKey: ['agentTokens']});
            } else {
                setCreateError(getLocalizedErrorMessage(error, t));
            }
        },
    });

    const revokeMutation = useMutation({
        mutationFn: (tokenId: number) => revokeAgentToken(tokenId),
        onSuccess: (_result, tokenId) => {
            setRevokeTarget(null);
            setCreatedToken((current) => (current?.id === tokenId ? null : current));
            queryClient.invalidateQueries({queryKey: ['agentTokens']});
            toast.success(t('toast:agentTokenRevoked'));
        },
    });

    const handleCreate = (e: React.FormEvent) => {
        e.preventDefault();
        if (atCap) return;

        const result = agentTokenSchema.safeParse({name});
        if (!result.success) {
            setNameError(translateFieldErrors(t, result.error).name);
            return;
        }

        setNameError(undefined);
        setCreateError(null);
        createMutation.mutate(result.data);
    };

    const copyToClipboard = async (text: string) => {
        try {
            await navigator.clipboard.writeText(text);
            toast.success(t('toast:copiedToClipboard'));
        } catch {
            toast.error(t('toast:copyFailed'));
        }
    };

    const snippet = buildMcpSnippet(createdToken?.token ?? TOKEN_PLACEHOLDER);

    return (
        <Card className="mb-6">
            <h2 className="text-lg font-semibold text-slate-900">{t('settings:agentTokens.title')}</h2>
            <p className="text-sm text-slate-500 mt-1">{t('settings:agentTokens.description')}</p>

            {createdToken && (
                <div
                    role="status"
                    className="mt-4 rounded-lg border border-emerald-200 bg-emerald-50 p-4"
                >
                    <h3 className="text-sm font-semibold text-emerald-900">
                        {t('settings:agentTokens.newTokenTitle')}
                    </h3>
                    <p className="text-xs text-emerald-700 mt-1">
                        {t('settings:agentTokens.newTokenWarning')}
                    </p>
                    <code className="mt-2 block break-all rounded-lg bg-white border border-emerald-200 px-3 py-2 text-xs text-slate-900">
                        {createdToken.token}
                    </code>
                    <div className="mt-3 flex flex-wrap gap-2">
                        <Button
                            type="button"
                            size="sm"
                            onClick={() => copyToClipboard(createdToken.token)}
                        >
                            {t('settings:agentTokens.copyToken')}
                        </Button>
                        <Button
                            type="button"
                            variant="secondary"
                            size="sm"
                            onClick={() => setCreatedToken(null)}
                        >
                            {t('settings:agentTokens.dismissToken')}
                        </Button>
                    </div>
                </div>
            )}

            <div className="mt-6">
                <h3 className="text-sm font-semibold text-slate-900 mb-2">
                    {t('settings:agentTokens.activeTokens')}
                </h3>

                {isLoading && (
                    <div className="space-y-2 py-2" aria-busy="true">
                        <Skeleton className="h-4 w-1/3"/>
                        <Skeleton className="h-3 w-1/2"/>
                    </div>
                )}

                {isError && <ErrorState onRetry={() => refetch()}/>}

                {!isLoading && !isError && tokens.length === 0 && (
                    <p className="text-sm text-slate-500">{t('settings:agentTokens.noTokens')}</p>
                )}

                {!isLoading && !isError && tokens.length > 0 && (
                    <ul className="divide-y divide-slate-100">
                        {tokens.map((token) => (
                            <li key={token.id} className="flex items-start justify-between gap-3 py-3">
                                <div className="min-w-0">
                                    <p className="text-sm font-medium text-slate-900 break-words">
                                        {token.name}
                                    </p>
                                    <p className="text-xs text-slate-500">
                                        {t('settings:agentTokens.createdAt', {
                                            date: formatDate(token.createdAt),
                                        })}
                                    </p>
                                    <p className="text-xs text-slate-500">
                                        {token.lastUsedAt
                                            ? t('settings:agentTokens.lastUsedAt', {
                                                date: formatDateTime(token.lastUsedAt),
                                            })
                                            : t('settings:agentTokens.neverUsed')}
                                    </p>
                                </div>
                                <Button
                                    type="button"
                                    variant="ghost"
                                    size="sm"
                                    onClick={() => setRevokeTarget(token)}
                                    aria-label={t('settings:agentTokens.revokeNamed', {name: token.name})}
                                    className="text-red-600 hover:bg-red-50 hover:text-red-700 shrink-0"
                                >
                                    {t('settings:agentTokens.revoke')}
                                </Button>
                            </li>
                        ))}
                    </ul>
                )}
            </div>

            <form onSubmit={handleCreate} className="mt-6 border-t border-slate-200 pt-4">
                <h3 className="text-sm font-semibold text-slate-900 mb-2">
                    {t('settings:agentTokens.createTitle')}
                </h3>
                <div className="flex flex-col sm:flex-row sm:items-start gap-3">
                    <div className="flex-1">
                        <Input
                            label={t('settings:agentTokens.tokenName')}
                            placeholder={t('settings:agentTokens.tokenNamePlaceholder')}
                            value={name}
                            onChange={(e) => {
                                setName(e.target.value);
                                setNameError(undefined);
                                setCreateError(null);
                            }}
                            error={nameError}
                            disabled={createMutation.isPending || createDisabled}
                            maxLength={AGENT_TOKEN_NAME_MAX}
                        />
                    </div>
                    <Button
                        type="submit"
                        disabled={createDisabled}
                        isLoading={createMutation.isPending}
                        className="sm:mt-[22px]"
                    >
                        {t('settings:agentTokens.createToken')}
                    </Button>
                </div>
                {atCap && (
                    <p className="mt-2 text-xs text-amber-700">
                        {t('settings:agentTokens.limitReached', {max: MAX_AGENT_TOKENS})}
                    </p>
                )}
                {createError && (
                    <p role="alert" className="mt-2 text-xs text-red-600">
                        {createError}
                    </p>
                )}
            </form>

            <div className="mt-6 border-t border-slate-200 pt-4">
                <h3 className="text-sm font-semibold text-slate-900">
                    {t('settings:agentTokens.snippetTitle')}
                </h3>
                <p className="text-sm text-slate-500 mt-1">
                    {createdToken
                        ? t('settings:agentTokens.snippetHintWithToken')
                        : t('settings:agentTokens.snippetHint')}
                </p>
                <pre className="mt-3 overflow-x-auto rounded-lg bg-slate-900 p-3 text-xs text-slate-100">
                    <code>{snippet}</code>
                </pre>
                <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    className="mt-3"
                    onClick={() => copyToClipboard(snippet)}
                >
                    {t('settings:agentTokens.copySnippet')}
                </Button>
            </div>

            <ConfirmDialog
                isOpen={revokeTarget !== null}
                onClose={() => {
                    if (!revokeMutation.isPending) setRevokeTarget(null);
                }}
                onConfirm={() => {
                    if (revokeTarget) revokeMutation.mutate(revokeTarget.id);
                }}
                title={t('settings:agentTokens.revokeTokenTitle')}
                message={t('settings:agentTokens.revokeConfirm', {name: revokeTarget?.name ?? ''})}
                confirmLabel={t('settings:agentTokens.revoke')}
                isLoading={revokeMutation.isPending}
            />
        </Card>
    );
}
