package ua.kpi.comsys.ircclient.application;

@FunctionalInterface
public interface ClientObserver {
    void onEvent(ClientEvent event);
}
