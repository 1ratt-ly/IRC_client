package ua.kpi.comsys.ircclient.application;

public record SessionSnapshot(
        long sessionId,
        SessionState state,
        String host,
        int port,
        String nickname,
        String requestedNickname,
        boolean nicknameRetryAllowed,
        String channel,
        String pendingJoin,
        boolean partPending
) {
}
