package ua.kpi.comsys.ircclient.storage;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class HistoryWorker implements AutoCloseable {
    private static final int QUEUE_CAPACITY = 256;

    @FunctionalInterface
    private interface DatabaseTask<Result> {
        Result execute() throws SQLException;
    }

    private record Job<Result>(DatabaseTask<Result> task, CompletableFuture<Result> completion) implements Runnable {
        @Override
        public void run() {
            try {
                completion.complete(task.execute());
            } catch (SQLException | RuntimeException exception) {
                completion.completeExceptionally(exception);
            }
        }


        private void reject() {
            completion.completeExceptionally(new RejectedExecutionException("Черга журналу недоступна."));
        }
    }

    private final MessageHistoryStore store;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().daemon().name("irc-history").factory());

    public HistoryWorker(MessageHistoryStore store) {
        this.store = store;
    }


    public CompletableFuture<Void> write(ReceivedMessage message) {
        return submit(() -> {
            store.insert(message);
            return null;
        });
    }


    public CompletableFuture<List<ReceivedMessage>> read(String host, int port, String channelKey) {
        return submit(() -> store.readRecent(host, port, channelKey));
    }


    @Override
    public void close() {
        executor.shutdown();
        try {
            if (executor.awaitTermination(2, TimeUnit.SECONDS)) {
                return;
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        for (Runnable waiting : executor.shutdownNow()) {
            ((Job<?>) waiting).reject();
        }
    }


    private <Result> CompletableFuture<Result> submit(DatabaseTask<Result> task) {
        CompletableFuture<Result> completion = new CompletableFuture<>();
        Job<Result> job = new Job<>(task, completion);
        try {
            executor.execute(job);
        } catch (RejectedExecutionException exception) {
            job.reject();
        }
        return completion;
    }
}
