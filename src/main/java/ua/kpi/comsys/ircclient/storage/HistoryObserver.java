package ua.kpi.comsys.ircclient.storage;

import ua.kpi.comsys.ircclient.application.ClientEvent;
import ua.kpi.comsys.ircclient.application.ClientObserver;

import java.util.function.Consumer;

public final class HistoryObserver implements ClientObserver {
    private final HistoryWorker worker;
    private final Consumer<String> showWarning;
    private final Consumer<String> showNotice;
    private long submitted;
    private long lastFailure;

    public HistoryObserver(HistoryWorker worker, Consumer<String> showWarning, Consumer<String> showNotice) {
        this.worker = worker;
        this.showWarning = showWarning;
        this.showNotice = showNotice;
    }


    @Override
    public void onEvent(ClientEvent event) {
        if (event instanceof ClientEvent.ChannelMessage message) {
            long attempt = ++submitted;
            worker.write(message.received()).whenComplete((ignored, failure) -> report(attempt, failure));
        }
    }


    private synchronized void report(long attempt, Throwable failure) {
        if (failure != null) {
            boolean firstFailure = lastFailure == 0;
            lastFailure = Math.max(lastFailure, attempt);
            if (firstFailure) {
                showWarning.accept("Повідомлення не збережено. " + MessageHistoryStore.describeFailure(failure));
            }
        } else if (lastFailure != 0 && attempt > lastFailure) {
            lastFailure = 0;
            showNotice.accept("Запис історії відновлено.");
        }
    }
}
