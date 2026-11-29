package dev.dshn.app.runtime;

import dev.dshn.app.runtime.IRuntimeCallback;

interface IRuntimeService {
    void registerCallback(IRuntimeCallback cb);
    void unregisterCallback(IRuntimeCallback cb);
    void startRuntime();
    void stopRuntime();
    void restartRuntime();
    String getStatusJson();
    String getRecentLogsJson(int maxLines);
    void clearLogs();

    String newSession(String cwd);
    String resumeSession(String sessionId, String cwd);
    String closeSession(String sessionId);
    String setConfigOption(String sessionId, String configId, String value);
    String listSessionsFromBridge();
    String readSessionSurfaceFromBridge(String sessionId);
    String deleteSessionFromBridge(String sessionId);
    String listCommandsFromBridge(String sessionId);
    String executeCommandFromBridge(String sessionId, String line);
    String inspectContextFromBridge(String sessionId);
    String listPluginsFromBridge(String locale);
    String setPluginEnabledFromBridge(String name, boolean enabled);
    String installPluginFromBridge(String spec, boolean enabled);
    String removePluginFromBridge(String name);
    String installPnpmFromBridge();
    String syncProvidersFromBridge(String providersJson);
    String getSpeechStatusFromBridge();
    String transcribeSpeechFromBridge(String wavContainerPath, String language);
    String synthesizeSpeechFromBridge(String text, String voice, String outContainerPath);

    void sendPrompt(String requestId, String sessionId, String text);
    void sendPromptBlocks(String requestId, String sessionId, String blocksPayload);
    void cancelPrompt(String sessionId);
    void replyPermission(String requestId, String optionId, boolean cancelled);
    void replyQuestion(String requestId, String answersJson, boolean cancelled);

    void reloadSettings();
}
