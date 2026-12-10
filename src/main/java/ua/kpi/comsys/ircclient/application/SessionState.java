package ua.kpi.comsys.ircclient.application;

public enum SessionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED_NO_CHANNEL,
    IN_CHANNEL
}
