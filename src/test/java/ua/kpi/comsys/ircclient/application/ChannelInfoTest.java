package ua.kpi.comsys.ircclient.application;

import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.application.ChannelInfoRequest.NamesStatus;
import ua.kpi.comsys.ircclient.application.ChannelInfoRequest.Result;
import ua.kpi.comsys.ircclient.application.ChannelInfoRequest.TopicStatus;
import ua.kpi.comsys.ircclient.application.ClientEvent.ChannelChanged;
import ua.kpi.comsys.ircclient.application.ClientEvent.ChannelInfoResult;
import ua.kpi.comsys.ircclient.application.ClientEvent.ServerMessage;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcFrameReader;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class ChannelInfoTest {
    private final IrcCodec codec = new IrcCodec();
    private final BlockingQueue<ClientEvent> events = new LinkedBlockingQueue<>();

    @Test
    void reusesAutomaticNamesAndAppliesMembershipChangesInArrivalOrder() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            CommandDispatcher commands = new CommandDispatcher(session);
            assertFalse(commands.dispatch("/info").addToHistory());
            connect(session, server);
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = join(peer, commands);
                send(peer, ":server 005 me CASEMAPPING=rfc1459 PREFIX=(qaohv)~&@%+ :supported",
                        ":server 353 me = #room :~Alpha +Beta @{Fox} Gone Old me", "PING :names-ready");
                assertEquals(ReplyType.ISUPPORT, await(ServerMessage.class).replyType());
                assertEquals("PONG :names-ready", reader.readFrame());
                assertEquals(ReplyType.PING, await(ServerMessage.class).replyType());

                assertTrue(commands.dispatch("/info").addToHistory());
                assertFalse(commands.dispatch("/info").addToHistory());
                assertEquals("TOPIC #room", reader.readFrame());
                send(peer, ":Beta!user@host NICK :New",
                        ":Gone!user@host PART #room", ":Old!user@host QUIT :bye",
                        ":Added!user@host JOIN #room", ":operator!user@host KICK #room Alpha :bye",
                        ":server 353 me = #ROOM :%alpha +[FOX] Beta Gone Old Extra",
                        ":server 366 me #room :End", ":server 331 me #room :No topic", "PING :marker");
                Result result = await(ChannelInfoResult.class).result();
                assertEquals(TopicStatus.ABSENT, result.topicStatus());
                assertEquals(NamesStatus.COMPLETE, result.namesStatus());
                assertEquals(List.of("{Fox}", "me", "Extra", "New", "Added"), result.nicknames());
                assertEquals("PONG :marker", reader.readFrame());
            }
        }
    }


    @Test
    void readsSingleWordTopicAndNicknameWithoutTrailingColon() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            CommandDispatcher commands = new CommandDispatcher(session);
            connect(session, server);
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = join(peer, commands);
                send(peer, ":server 353 me = #room Alice", "PING :ready");
                assertEquals("PONG :ready", reader.readFrame());
                assertEquals(ReplyType.PING, await(ServerMessage.class).replyType());
                assertTrue(commands.dispatch("/info").addToHistory());
                assertEquals("TOPIC #room", reader.readFrame());
                send(peer, ":server 332 me #room Hello", ":server 366 me #room :End");
                Result result = await(ChannelInfoResult.class).result();
                assertEquals(TopicStatus.SET, result.topicStatus());
                assertEquals("Hello", result.topic());
                assertEquals(NamesStatus.COMPLETE, result.namesStatus());
                assertEquals(List.of("Alice"), result.nicknames());
            }
        }
    }


    @Test
    void marksIncompleteResultsAndDrainsLateFramesBeforeFreshRequests() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory(), Duration.ofMillis(400))) {
            CommandDispatcher commands = new CommandDispatcher(session);
            connect(session, server);
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = join(peer, commands);
                send(peer, ":server 353 me = #room :Before", "PING :names-ready");
                assertEquals("PONG :names-ready", reader.readFrame());
                assertEquals(ReplyType.PING, await(ServerMessage.class).replyType());
                long first = session.requestChannelInfo().get(5, SECONDS);
                assertEquals("TOPIC #room", reader.readFrame());
                Result expired = await(ChannelInfoResult.class).result();
                assertEquals(first, expired.requestId());
                assertEquals(TopicStatus.UNAVAILABLE, expired.topicStatus());
                assertEquals(NamesStatus.PARTIAL, expired.namesStatus());
                assertEquals(List.of("Before"), expired.nicknames());

                long second = session.requestChannelInfo().get(5, SECONDS);
                assertTrue(second > first);
                Result blocked = await(ChannelInfoResult.class).result();
                assertEquals(second, blocked.requestId());
                assertEquals(TopicStatus.UNAVAILABLE, blocked.topicStatus());
                assertEquals(NamesStatus.UNAVAILABLE, blocked.namesStatus());
                send(peer, ":server 332 me #room :Stale topic", ":server 353 me = #room :Stale",
                        ":server 366 me #room :End", "PING :drained");
                assertEquals("PONG :drained", reader.readFrame());
                ServerMessage received;
                do {
                    received = await(ServerMessage.class);
                } while (received.replyType() != ReplyType.PING);

                long third = session.requestChannelInfo().get(5, SECONDS);
                assertTrue(third > second);
                assertEquals("TOPIC #room", reader.readFrame());
                assertEquals("NAMES #room", reader.readFrame());
                send(peer, ":server 332 me #room :Fresh topic", ":server 366 me #room :End");
                Result fresh = await(ChannelInfoResult.class).result();
                assertEquals(third, fresh.requestId());
                assertEquals("Fresh topic", fresh.topic());
                assertEquals(TopicStatus.SET, fresh.topicStatus());
                assertEquals(NamesStatus.COMPLETE, fresh.namesStatus());
                assertTrue(fresh.nicknames().isEmpty());
            }
        }
    }


    @Test
    void distinguishesTheAutomaticJoinTopicFromAnExplicitTopicRefusal() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            CommandDispatcher commands = new CommandDispatcher(session);
            connect(session, server);
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = join(peer, commands);
                assertTrue(commands.dispatch("/info").addToHistory());
                assertEquals("TOPIC #room", reader.readFrame());
                send(peer, ":server 332 me #room :Automatic topic",
                        ":server 353 me = #room :me", ":server 482 me #room :Topic refused",
                        ":server 366 me #room :End");
                Result result = await(ChannelInfoResult.class).result();
                assertEquals(TopicStatus.UNAVAILABLE, result.topicStatus());
                assertEquals(NamesStatus.COMPLETE, result.namesStatus());
                assertEquals(List.of("me"), result.nicknames());
            }
        }
    }


    @Test
    void blocksTheFormOnForeignTlsAndKeepsPrivateRepliesOutOfPublishedEvents() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            List<ClientEvent> seen = new CopyOnWriteArrayList<>();
            session.addObserver(seen::add);
            CommandDispatcher commands = new CommandDispatcher(session, (prompt, masked) -> fail("Форма відкрилася."));
            connect(session, server);
            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = join(peer, commands);
                assertTrue(commands.dispatch("/login").output().contains("irc.libera.chat"));
                CommandDispatcher.Result inline = commands.dispatch("/login tester inline-marker");
                assertFalse(inline.addToHistory());
                assertFalse(inline.output().contains("inline-marker"));
                send(peer, ":NickServ!NickServ@services.libera.chat NOTICE me :private-notice-marker",
                        ":NickServ!NickServ@services.libera.chat PRIVMSG me :private-message-marker",
                        ":server 401 me NickServ :private-error-marker", "PING :check");
                assertEquals("PONG :check", reader.readFrame());
                assertEquals(ReplyType.PING, await(ServerMessage.class).replyType());
                assertFalse(seen.toString().contains("private-"));
            }
        }
    }


    private void connect(SessionController session, LocalTlsServer server) throws Exception {
        session.addObserver(events::add);
        session.setNickname("me").get(5, SECONDS);
        session.connect("localhost", server.port()).get(5, SECONDS);
    }


    private IrcFrameReader join(SSLSocket peer, CommandDispatcher commands) throws Exception {
        peer.startHandshake();
        IrcFrameReader reader = new IrcFrameReader(peer.getInputStream());
        assertEquals("NICK me", reader.readFrame());
        assertEquals("USER me 0 * :IRC client", reader.readFrame());
        send(peer, ":server 001 me :Welcome");
        assertEquals(ReplyType.WELCOME, await(ServerMessage.class).replyType());
        assertTrue(commands.dispatch("/join #room").addToHistory());
        assertEquals("JOIN #room", reader.readFrame());
        send(peer, ":me!user@host JOIN #room");
        await(ChannelChanged.class);
        return reader;
    }


    private void send(SSLSocket peer, String... lines) throws IOException {
        for (String line : lines) {
            peer.getOutputStream().write(codec.encode(codec.parseRawLine(line)));
        }
        peer.getOutputStream().flush();
    }


    private <Event extends ClientEvent> Event await(Class<Event> type) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        ClientEvent next;
        do {
            next = events.poll(deadline - System.nanoTime(), NANOSECONDS);
            assertNotNull(next, "Очікувана подія не надійшла: " + type.getSimpleName());
        } while (!type.isInstance(next));
        return type.cast(next);
    }
}
