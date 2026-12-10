package ua.kpi.comsys.ircclient.application;

import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.application.ClientEvent.DisconnectReason;
import ua.kpi.comsys.ircclient.application.ClientEvent.Disconnected;
import ua.kpi.comsys.ircclient.application.ClientEvent.ServerMessage;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcConnection;
import ua.kpi.comsys.ircclient.irc.IrcFrameReader;
import ua.kpi.comsys.ircclient.irc.IrcMessage;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateException;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionControllerTest {
    private final BlockingQueue<ClientEvent> events = new LinkedBlockingQueue<>();
    private final IrcCodec codec = new IrcCodec();

    @Test
    void refusesUntrustedCertificateWithoutRetryingInPlaintext() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer(); SessionController controller = new SessionController()) {
            Disconnected failure = rejectHandshake(server, controller, "localhost");

            assertTrue(hasCause(failure.cause(), CertPathBuilderException.class));
        }
    }


    @Test
    void refusesTrustedCertificateForDifferentHostWithoutRetryingInPlaintext() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController controller = new SessionController(server.trustingClientFactory())) {
            Disconnected failure = rejectHandshake(server, controller, server.ipAddress());

            assertTrue(hasCause(failure.cause(), CertificateException.class));
            assertFalse(hasCause(failure.cause(), CertPathBuilderException.class));
        }
    }


    @Test
    void registersAfterTlsRetriesNickAndRepliesToPingOnBothSidesOfWelcome() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController controller = new SessionController(server.trustingClientFactory())) {
            long sessionId = connect(controller, server, "localhost");
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = readRegistration(peer, "first");
                assertEquals(SessionState.CONNECTING, controller.snapshot().state());
                assertNull(controller.snapshot().nickname());

                send(peer, "PING :before");
                assertEquals("PONG :before", reader.readFrame());
                send(peer, ":server 433 * first :Nickname is already in use");
                nextMessage(ReplyType.NICKNAME_IN_USE);
                assertTrue(controller.snapshot().nicknameRetryAllowed());

                controller.setNickname("second").get(5, SECONDS);
                assertEquals("NICK second", reader.readFrame());
                assertNull(controller.snapshot().nickname());

                send(peer, ":server 001 Granted :Welcome");
                nextMessage(ReplyType.WELCOME);
                assertEquals(sessionId, controller.snapshot().sessionId());
                assertEquals(SessionState.CONNECTED_NO_CHANNEL, controller.snapshot().state());
                assertEquals("Granted", controller.snapshot().nickname());
                assertFalse(controller.snapshot().nicknameRetryAllowed());
                send(peer, "PING :after");
                assertEquals("PONG :after", reader.readFrame());

                controller.setNickname("newNick").get(5, SECONDS);
                assertEquals("NICK newNick", reader.readFrame());
                send(peer, ":someone!user@host NICK :other");
                nextMessage(ReplyType.NICK);
                assertEquals("Granted", controller.snapshot().nickname());
                send(peer, ":granted!user@host NICK :NewNick");
                nextMessage(ReplyType.NICK);
                assertEquals("NewNick", controller.snapshot().nickname());

                controller.close();
                assertEquals("QUIT :Завершення роботи", reader.readFrame());
                assertNull(reader.readFrame());
                assertEquals(DisconnectReason.USER_EXIT, nextEvent(Disconnected.class).reason());
                assertEquals(SessionState.DISCONNECTED, controller.snapshot().state());
                assertNull(controller.snapshot().host());
                assertNull(controller.snapshot().nickname());
            }
        }
    }


    @Test
    void resetsRegistrationDeadlineWhenSendingNewNicknameAfter433() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController controller = new SessionController(server.trustingClientFactory(),
                     Duration.ofSeconds(15), null, Duration.ofSeconds(2))) {
            long sessionId = connect(controller, server, "localhost");
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = readRegistration(peer, "first");
                send(peer, ":server 433 * first :Nickname is already in use");
                nextMessage(ReplyType.NICKNAME_IN_USE);

                Thread.sleep(Duration.ofMillis(1200));
                controller.setNickname("second").get(5, SECONDS);
                assertEquals("NICK second", reader.readFrame());
                Thread.sleep(Duration.ofMillis(1100));

                assertEquals(sessionId, controller.snapshot().sessionId());
                assertEquals(SessionState.CONNECTING, controller.snapshot().state());
                send(peer, ":server 001 second :Welcome");
                nextMessage(ReplyType.WELCOME);
                assertEquals(SessionState.CONNECTED_NO_CHANNEL, controller.snapshot().state());
            }
        }
    }


    @Test
    void rejectsPortsOutsideTheAllowedRangeBeforeStartingASession() {
        try (SessionController controller = new SessionController()) {
            controller.addObserver(events::add);
            assertThrows(IllegalArgumentException.class, () -> controller.connect("localhost", 0));
            assertThrows(IllegalArgumentException.class, () -> controller.connect("localhost", 65_536));

            assertEquals(SessionState.DISCONNECTED, controller.snapshot().state());
            assertTrue(events.isEmpty());
        }
    }


    @Test
    void reconnectsAfterEofAndIgnoresOldEvents() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController controller = new SessionController(server.trustingClientFactory())) {
            long firstId = connect(controller, server, "localhost");
            try (SSLSocket firstPeer = server.accept()) {
                readRegistration(firstPeer, "first");
                send(firstPeer, ":server 001 first :Welcome");
                nextMessage(ReplyType.WELCOME);
            }

            Disconnected firstEnd = nextEvent(Disconnected.class);
            assertEquals(firstId, firstEnd.sessionId());
            assertEquals(DisconnectReason.EOF, firstEnd.reason());
            assertEquals(SessionState.DISCONNECTED, controller.snapshot().state());

            long secondId = controller.connect("localhost", server.port()).get(5, SECONDS);
            assertNotEquals(firstId, secondId);
            try (SSLSocket secondPeer = server.accept()) {
                IrcFrameReader reader = readRegistration(secondPeer, "first");
                send(secondPeer, ":server 001 second :Welcome");
                nextMessage(ReplyType.WELCOME);

                controller.onClosed(firstId, IrcConnection.EndReason.EOF, null);
                controller.onMessage(firstId, codec.parseRawLine("ERROR :Old session"));
                controller.setNickname("third").get(5, SECONDS);

                assertEquals("NICK third", reader.readFrame());
                assertEquals(secondId, controller.snapshot().sessionId());
                assertEquals(SessionState.CONNECTED_NO_CHANNEL, controller.snapshot().state());
                assertEquals("second", controller.snapshot().nickname());
                assertTrue(events.isEmpty());

                IOException writeFailure = new IOException("Помилка тестового запису.");
                controller.onClosed(secondId, IrcConnection.EndReason.WRITE_FAILED, writeFailure);
                Disconnected secondEnd = nextEvent(Disconnected.class);
                assertEquals(DisconnectReason.WRITE_FAILED, secondEnd.reason());
                assertEquals(writeFailure, secondEnd.cause());
                assertEquals(SessionState.DISCONNECTED, controller.snapshot().state());
                assertNull(reader.readFrame());
            }
        }
    }


    @Test
    void writesQueuedPongsBeforeOrdinaryFramesInArrivalOrder() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1)) {
            CompletableFuture<Void> queueReady = new CompletableFuture<>();
            IrcConnection.Listener listener = new IrcConnection.Listener() {
                @Override
                public void onSecured(long sessionId) {
                    queueReady.join();
                }


                @Override
                public void onMessage(long sessionId, IrcMessage message) {
                }


                @Override
                public void onClosed(long sessionId, IrcConnection.EndReason reason, IOException cause) {
                }
            };
            try (IrcConnection connection = new IrcConnection(1, server.trustingClientFactory(), timer, listener)) {
                connection.start("localhost", server.port(), List.of());
                try (SSLSocket peer = server.accept()) {
                    peer.startHandshake();
                    connection.send(codec.parseRawLine("NOTICE nick :ordinary"));
                    connection.send(codec.parseRawLine("PONG :first"));
                    connection.send(codec.parseRawLine("PONG :second"));
                    queueReady.complete(null);

                    IrcFrameReader reader = new IrcFrameReader(peer.getInputStream());
                    assertEquals("PONG :first", reader.readFrame());
                    assertEquals("PONG :second", reader.readFrame());
                    assertEquals("NOTICE nick :ordinary", reader.readFrame());
                } finally {
                    queueReady.complete(null);
                }
            }
        }
    }


    private Disconnected rejectHandshake(LocalTlsServer server, SessionController controller, String host)
            throws Exception {
        long sessionId = connect(controller, server, host);
        try (SSLSocket peer = server.accept()) {
            assertThrows(IOException.class, peer::startHandshake);
        }

        Disconnected event = nextEvent(Disconnected.class);
        assertEquals(sessionId, event.sessionId());
        assertEquals(DisconnectReason.TLS_FAILED, event.reason());
        assertInstanceOf(SSLHandshakeException.class, event.cause());
        assertEquals(SessionState.DISCONNECTED, controller.snapshot().state());
        server.setAcceptTimeout(250);
        assertThrows(SocketTimeoutException.class, server::accept);
        return event;
    }


    private long connect(SessionController controller, LocalTlsServer server, String host) throws Exception {
        controller.addObserver(events::add);
        controller.setNickname("first").get(5, SECONDS);
        return controller.connect(host, server.port()).get(5, SECONDS);
    }


    private IrcFrameReader readRegistration(SSLSocket peer, String nickname) throws IOException {
        peer.startHandshake();
        IrcFrameReader reader = new IrcFrameReader(peer.getInputStream());
        assertEquals("NICK " + nickname, reader.readFrame());
        assertEquals("USER " + nickname + " 0 * :IRC client", reader.readFrame());
        return reader;
    }


    private void send(SSLSocket peer, String rawLine) throws IOException {
        peer.getOutputStream().write(codec.encode(codec.parseRawLine(rawLine)));
        peer.getOutputStream().flush();
    }


    private void nextMessage(ReplyType expectedReply) throws InterruptedException {
        ServerMessage message;
        do {
            message = nextEvent(ServerMessage.class);
        } while (message.replyType() != expectedReply);
    }


    private <Event extends ClientEvent> Event nextEvent(Class<Event> type) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        ClientEvent event;
        do {
            event = events.poll(deadline - System.nanoTime(), NANOSECONDS);
            assertNotNull(event, "Очікувана подія не надійшла: " + type.getSimpleName());
        } while (!type.isInstance(event));
        return type.cast(event);
    }


    private boolean hasCause(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }
}
