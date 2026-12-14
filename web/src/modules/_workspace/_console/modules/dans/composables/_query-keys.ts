export const AI_CHANNELS_KEY = ["dans", "ai", "channels"] as const;

export const AI_MODELS_KEY = ["dans", "ai", "models"] as const;

export const AI_CHANNEL_MODELS_KEY = ["dans", "ai", "channel-models"] as const;

export const AI_DEFAULT_MODELS_KEY = ["dans", "ai", "default-models"] as const;

export const AI_PROVIDERS_KEY = ["dans", "ai", "providers"] as const;

export const AI_PROVIDER_MODELS_KEY = ["dans", "ai", "provider-models"] as const;

export const AI_CAPABILITIES_KEY = ["dans", "ai", "capabilities"] as const;

export const aiCapabilityModelsKey = (key: string) => ["dans", "ai", "capability-models", key] as const;

export const AI_OFFICIAL_MODELS_KEY = ["dans", "ai", "official-models"] as const;

export const AI_CATALOG_MODELS_KEY = ["dans", "ai", "catalog-models"] as const;

export const AI_CATALOG_ENTRIES_KEY = ["dans", "ai", "catalog-entries"] as const;

export const AI_CATALOG_TOOLS_KEY = ["dans", "ai", "catalog-tools"] as const;

export const AI_CHAT_CATALOG_QUERY_KEY = ["index", "ai-chat-catalog"] as const;

export const CREATION_CATALOG_QUERY_KEY = ["index", "creation-catalog"] as const;

export const AI_RUNTIME_CATALOG_QUERY_KEYS = [AI_CHAT_CATALOG_QUERY_KEY, CREATION_CATALOG_QUERY_KEY] as const;

export const AGENT_SANDBOXES_KEY = ["dans", "agent", "sandboxes"] as const;

export const AGENT_MY_SANDBOXES_KEY = ["dans", "agent", "my-sandboxes"] as const;

export const DANS_CREATION_TASKS_KEY = ["dans", "creation", "generation-tasks"] as const;

export const DANS_FAILED_CREATION_TASKS_KEY = ["dans", "creation", "failed-generation-tasks"] as const;

export const DANS_MY_CREATION_TASKS_KEY = ["dans", "creation", "my-generation-tasks"] as const;

export const DANS_CREATION_ASSETS_KEY = ["dans", "creation", "assets"] as const;

export const DANS_CREATION_ASSET_FACETS_KEY = ["dans", "creation", "asset-facets"] as const;

export const DANS_VOICE_ALL_KEY = ["dans", "voices", "all"] as const;

export const DANS_VOICE_MINE_KEY = ["dans", "voices", "mine"] as const;

export const DANS_VOICE_PUBLIC_KEY = ["dans", "voices", "public"] as const;

export const DANS_AGENT_SESSIONS_KEY = ["dans", "agent", "sessions"] as const;

export const DANS_MY_AGENT_SESSIONS_KEY = ["dans", "agent", "my-sessions"] as const;

export const DANS_AGENT_SESSION_SUMMARY_KEY = ["dans", "agent", "session-summary"] as const;

export const DANS_MY_AGENT_SESSION_SUMMARY_KEY = ["dans", "agent", "my-session-summary"] as const;
