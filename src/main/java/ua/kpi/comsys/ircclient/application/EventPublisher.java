package ua.kpi.comsys.ircclient.application;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

public final class EventPublisher {
    private final CopyOnWriteArrayList<ClientObserver> observers = new CopyOnWriteArrayList<>();

    public void addObserver(ClientObserver observer) {
        observers.addIfAbsent(Objects.requireNonNull(observer));
    }


    public void removeObserver(ClientObserver observer) {
        observers.remove(observer);
    }


    void publish(ClientEvent event) {
        for (ClientObserver observer : observers) {
            try {
                observer.onEvent(event);
            } catch (RuntimeException exception) {
                System.getLogger(EventPublisher.class.getName())
                        .log(System.Logger.Level.WARNING, "Підписник не зміг обробити подію IRC.");
            }
        }
    }
}
