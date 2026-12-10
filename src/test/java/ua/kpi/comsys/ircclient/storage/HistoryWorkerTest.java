package ua.kpi.comsys.ircclient.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.kpi.comsys.ircclient.application.ClientEvent;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HistoryWorkerTest {
    @Test
    void accepts256WaitingJobsInFifoOrderAndRejectsTheNextJob() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MessageHistoryStore store = new MessageHistoryStore(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            throw new SQLException("Тестова відмова MySQL.");
        });
        List<Integer> completed = new ArrayList<>();
        List<CompletableFuture<Void>> queued = new ArrayList<>();
        try (HistoryWorker worker = new HistoryWorker(store)) {
            ReceivedMessage message = new ReceivedMessage("LOCALHOST.", 6697, "#chat", "#Chat",
                    Instant.EPOCH, "sender", "Привіт");
            var first = worker.write(message);
            try {
                assertTrue(started.await(5, SECONDS));
                for (int number = 0; number < 256; number++) {
                    int position = number;
                    var write = worker.write(message);
                    assertFalse(write.isDone());
                    queued.add(write.handle((ignored, failure) -> {
                        assertInstanceOf(SQLException.class, failure);
                        completed.add(position);
                        return null;
                    }));
                }
                var rejected = worker.write(message).handle((ignored, failure) -> failure);
                assertInstanceOf(RejectedExecutionException.class, rejected.get(1, SECONDS));
            } finally {
                release.countDown();
            }
            assertInstanceOf(SQLException.class, first.handle((ignored, failure) -> failure).get(5, SECONDS));
            CompletableFuture.allOf(queued.toArray(CompletableFuture[]::new)).get(5, SECONDS);
            assertEquals(IntStream.range(0, 256).boxed().toList(), completed);
        }
    }


    @Test
    void reportsFailureOnceContinuesWritingAndReportsRecoveryOnce() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        var store = new MessageHistoryStore(() -> {
            int attempt = attempts.incrementAndGet();
            if (attempt <= 4 || attempt == 7) {
                throw new SQLException("raw-marker", "08001");
            }
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                    (connection, method, args) -> method.getName().equals("prepareStatement")
                            ? Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PreparedStatement.class},
                                    (statement, action, values) -> action.getName().equals("executeUpdate") ? 1 : null)
                            : null);
        });
        var notices = new ArrayList<String>();
        var message = new ReceivedMessage("localhost", 6697, "#chat", "#chat", Instant.EPOCH, "sender", "Привіт");
        try (HistoryWorker worker = new HistoryWorker(store)) {
            var observer = new HistoryObserver(worker, notices::add, notices::add);
            for (int index = 0; index < 7; index++) {
                observer.onEvent(new ClientEvent.ChannelMessage(1, message));
            }
        }
        String warning = "Повідомлення не збережено. Сервер MySQL недоступний або не відповів вчасно.";
        assertEquals(7, attempts.get());
        assertEquals(List.of(warning, "Запис історії відновлено.", warning), notices);
    }


    @Test
    void diagnosesConfigAndSqlFailuresWithoutExposingSecrets(@TempDir Path folder) throws Exception {
        Path config = folder.resolve("config/database.properties");
        var store = new MessageHistoryStore(config);
        var missing = assertThrows(SQLException.class, () -> store.readRecent("localhost", 6697, "#chat"));
        assertTrue(MessageHistoryStore.describeFailure(missing).contains(config.toString()));
        Files.createDirectories(config.getParent());
        Files.writeString(config, "url=secret-marker\n");
        var malformed = assertThrows(SQLException.class, () -> store.readRecent("localhost", 6697, "#chat"));
        assertTrue(MessageHistoryStore.describeFailure(malformed).contains("Некоректний"));
        assertTrue(MessageHistoryStore.describeFailure(new SQLException("secret-marker", "28000", 1045))
                .contains("відхилила вхід"));
        assertTrue(MessageHistoryStore.describeFailure(new SQLException("secret-marker", "42000", 1044))
                .contains("права доступу"));
        assertFalse(MessageHistoryStore.describeFailure(malformed).contains("secret-marker"));
    }
}
