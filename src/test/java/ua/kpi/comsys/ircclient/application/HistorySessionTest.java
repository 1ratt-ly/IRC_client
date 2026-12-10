package ua.kpi.comsys.ircclient.application;

import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcFrameReader;
import ua.kpi.comsys.ircclient.storage.HistoryObserver;
import ua.kpi.comsys.ircclient.storage.HistoryWorker;
import ua.kpi.comsys.ircclient.storage.MessageHistoryStore;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistorySessionTest {
    @Test
    void keepsChatPingAndExitWorkingWithoutDatabaseConfiguration() throws Exception {
        try (HistoryWorker worker = new HistoryWorker(new MessageHistoryStore(Optional.empty()));
             Peer peer = new Peer(worker)) {
            BlockingQueue<String> warnings = new LinkedBlockingQueue<>();
            peer.session.addObserver(new HistoryObserver(worker, warnings::add, warnings::add));
            assertFalse(peer.commands.dispatch("/history").addToHistory());
            peer.join("#chat");
            peer.send(":other!user@host PRIVMSG #chat :Привіт", "PING :probe");
            assertEquals("PONG :probe", peer.reader.readFrame());
            assertEquals("Привіт", peer.await(ClientEvent.ChannelMessage.class).text());
            String warning = warnings.poll(5, SECONDS);
            assertNotNull(warning);
            assertTrue(warning.contains("не збережено"));

            assertTrue(peer.commands.dispatch("/history").addToHistory());
            assertTrue(peer.await(ClientEvent.HistoryResult.class).warning().contains("Історія недоступна"));
            assertTrue(peer.commands.dispatch("/exit").exitRequested());
            assertEquals("QUIT :Завершення роботи", peer.reader.readFrame());
        }
    }


    @Test
    void dropsLateHistoryAfterLeavingAndRejoiningTheSameChannel() throws Exception {
        CountDownLatch readStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MessageHistoryStore store = new MessageHistoryStore(() -> {
            readStarted.countDown();
            try {
                release.await();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            throw new SQLException("Недоступний тестовий сервер.");
        });
        try (HistoryWorker worker = new HistoryWorker(store);
             Peer peer = new Peer(worker)) {
            var results = new CopyOnWriteArrayList<ClientEvent.HistoryResult>();
            peer.session.addObserver(event -> {
                if (event instanceof ClientEvent.HistoryResult result) {
                    results.add(result);
                }
            });
            try {
                peer.join("#chat");
                assertTrue(peer.commands.dispatch("/history").addToHistory());
                assertTrue(readStarted.await(5, SECONDS));
                assertTrue(peer.commands.dispatch("/leave").addToHistory());
                assertEquals("PART #chat", peer.reader.readFrame());
                peer.send(":me!user@host PART #chat");
                peer.await(ClientEvent.ChannelChanged.class);
                peer.join("#chat");
            } finally {
                release.countDown();
            }

            assertTrue(peer.commands.dispatch("/history").addToHistory());
            peer.await(ClientEvent.HistoryResult.class);
            worker.read("localhost", 6697, "#chat").handle((messages, failure) -> null).get(5, SECONDS);
            peer.session.setNickname("next").get(5, SECONDS);
            assertEquals(1, results.size());
        }
    }


    static final class Peer implements AutoCloseable {
        private final LocalTlsServer server;
        private final boolean ownsServer;
        private final SSLSocket socket;
        private final IrcCodec codec = new IrcCodec();
        private final BlockingQueue<ClientEvent> events = new LinkedBlockingQueue<>();
        final SessionController session;
        final CommandDispatcher commands;
        final IrcFrameReader reader;

        Peer(HistoryWorker worker) throws Exception {
            this(worker, new LocalTlsServer(), true);
        }


        Peer(HistoryWorker worker, LocalTlsServer server) throws Exception {
            this(worker, server, false);
        }


        private Peer(HistoryWorker worker, LocalTlsServer server, boolean ownsServer) throws Exception {
            this.server = server;
            this.ownsServer = ownsServer;
            session = new SessionController(server.trustingClientFactory(), Duration.ofSeconds(15), worker);
            session.addObserver(events::add);
            commands = new CommandDispatcher(session);
            session.setNickname("me").get(5, SECONDS);
            session.connect("localhost", server.port()).get(5, SECONDS);
            socket = server.accept();
            socket.startHandshake();
            reader = new IrcFrameReader(socket.getInputStream());
            assertEquals("NICK me", reader.readFrame());
            assertEquals("USER me 0 * :IRC client", reader.readFrame());
            send(":server 001 me :Welcome");
            await(ClientEvent.ServerMessage.class);
        }


        void join(String channel) throws Exception {
            assertTrue(commands.dispatch("/join " + channel).addToHistory());
            assertEquals("JOIN " + channel, reader.readFrame());
            send(":me!user@host JOIN " + channel);
            assertTrue(await(ClientEvent.ChannelChanged.class).joined());
        }


        void send(String... lines) throws IOException {
            for (String line : lines) {
                socket.getOutputStream().write(codec.encode(codec.parseRawLine(line)));
            }
            socket.getOutputStream().flush();
        }


        <Event extends ClientEvent> Event await(Class<Event> type) throws InterruptedException {
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            ClientEvent event;
            do {
                event = events.poll(deadline - System.nanoTime(), java.util.concurrent.TimeUnit.NANOSECONDS);
                assertNotNull(event, type.getSimpleName());
            } while (!type.isInstance(event));
            return type.cast(event);
        }


        @Override
        public void close() throws IOException {
            try (LocalTlsServer owned = ownsServer ? server : null; socket; session) {
            }
        }
    }
}
