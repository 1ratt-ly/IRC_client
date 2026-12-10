package ua.kpi.comsys.ircclient.application;

import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.application.ClientEvent.ChannelChanged;
import ua.kpi.comsys.ircclient.application.ClientEvent.ChannelMessage;
import ua.kpi.comsys.ircclient.application.ClientEvent.MessageSent;
import ua.kpi.comsys.ircclient.application.ClientEvent.NicknameChanged;
import ua.kpi.comsys.ircclient.application.ClientEvent.ServerMessage;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcFrameReader;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChannelCommandsTest {
    private final IrcCodec codec = new IrcCodec();

    @Test
    void helpGroupsAllCommandsWithAlignedDescriptionsAndACompleteExample() {
        try (SessionController session = new SessionController()) {
            CommandDispatcher commands = new CommandDispatcher(session);
            List<String> help = commands.dispatch("/help").output().lines().toList();
            List<String> headings = help.stream().filter(line -> !line.startsWith(" ") && line.endsWith(":")).toList();
            assertEquals(List.of("Підключення та сесія:", "Канал та історія:",
                    "Обліковий запис (NickServ):", "Примітка:"), headings);

            List<String> rows = help.stream().filter(line -> line.startsWith("  /")).toList();
            assertEquals(commands.commandNames(), rows.stream()
                    .map(line -> line.stripLeading().split(" ", 2)[0]).sorted().toList());
            int descriptionColumn = "  /connect <хост> <порт>  ".length();
            for (String row : rows) {
                assertEquals("  ", row.substring(descriptionColumn - 2, descriptionColumn));
                assertFalse(Character.isWhitespace(row.charAt(descriptionColumn)));
            }
            List<String> notes = help.subList(help.indexOf("Примітка:") + 1, help.size());
            assertEquals(3, notes.size());
            assertTrue(notes.get(2).contains("/nick MyNick → /connect irc.libera.chat 6697 → /create ##trpz-ia43-demo"));
            assertTrue(notes.get(2).contains("/join ##trpz-ia43-demo"));
        }
    }


    @Test
    void validatesCommandsInEachStateAndWaitsForChannelConfirmations() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            BlockingQueue<ClientEvent> events = watch(session);
            CommandDispatcher commands = new CommandDispatcher(session);
            assertTrue(commands.dispatch("/help").output().contains("##trpz-ia43-demo"));
            assertFalse(commands.dispatch("/unknown").addToHistory());
            assertFalse(commands.dispatch("/connect localhost invalid").addToHistory());
            assertFalse(commands.dispatch("/join #one").addToHistory());
            assertTrue(commands.dispatch("Привіт").output().contains("/join"));
            assertTrue(commands.dispatch("/nick first").addToHistory());
            assertTrue(commands.dispatch("/connect localhost " + server.port()).addToHistory());

            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = registration(peer, "first");
                assertEquals(SessionState.CONNECTING, session.snapshot().state());
                assertTrue(commands.dispatch("/help").addToHistory());
                assertFalse(commands.dispatch("/leave").addToHistory());
                assertFalse(commands.dispatch("/join #one").addToHistory());
                assertFalse(commands.dispatch("/nick second").addToHistory());
                welcome(peer, events, "first");

                assertEquals(SessionState.CONNECTED_NO_CHANNEL, session.snapshot().state());
                assertFalse(commands.dispatch("/leave").addToHistory());
                assertFalse(commands.dispatch("/join #bad,#other").addToHistory());
                assertTrue(commands.dispatch("/create #one").output().contains("Перший вхід"));
                assertFalse(commands.dispatch("/join #two").addToHistory());
                assertEquals("JOIN #one", reader.readFrame());
                send(peer, ":server 473 first #other :Invite only");
                await(events, ServerMessage.class);
                assertEquals("#one", session.snapshot().pendingJoin());

                send(peer, ":server 473 first #one :Invite only");
                await(events, ServerMessage.class);
                assertNull(session.snapshot().pendingJoin());
                assertEquals(SessionState.CONNECTED_NO_CHANNEL, session.snapshot().state());
                join(peer, reader, commands, events, "first", "#two");

                assertEquals(SessionState.IN_CHANNEL, session.snapshot().state());
                assertFalse(commands.dispatch("/join #three").addToHistory());
                assertTrue(commands.dispatch("/leave").addToHistory());
                assertEquals("PART #two", reader.readFrame());
                assertFalse(commands.dispatch("/leave").addToHistory());
                assertFalse(commands.dispatch("/join #three").addToHistory());
                send(peer, ":other!user@host PART #two");
                await(events, ServerMessage.class);
                assertEquals("#two", session.snapshot().channel());
                send(peer, ":FIRST!user@host PART #TWO");
                assertFalse(await(events, ChannelChanged.class).joined());
                join(peer, reader, commands, events, "first", "#three");

                send(peer, ":operator!user@host KICK #THREE FIRST :Removed");
                assertFalse(await(events, ChannelChanged.class).joined());
                assertEquals(SessionState.CONNECTED_NO_CHANNEL, session.snapshot().state());
                assertNull(session.snapshot().channel());
                assertTrue(commands.dispatch("/exit").exitRequested());
                assertEquals("QUIT :Завершення роботи", reader.readFrame());
                assertNull(reader.readFrame());
            }
        }
    }


    @Test
    void promptsForMissingNicknameAndUnlocksJoinAfterRefusals() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController session = new SessionController(server.trustingClientFactory())) {
            BlockingQueue<ClientEvent> events = watch(session);
            List<String> nicknames = new ArrayList<>(List.of("invalid nick", "guest"));
            CommandDispatcher commands = new CommandDispatcher(session, (prompt, masked) -> {
                assertEquals("Введіть нік: ", prompt);
                assertFalse(masked);
                return nicknames.removeFirst();
            });

            assertFalse(commands.dispatch("/connect localhost 0").addToHistory());
            assertEquals(2, nicknames.size());
            String connect = "/connect localhost " + server.port();
            assertFalse(commands.dispatch(connect).addToHistory());
            assertEquals(SessionState.DISCONNECTED, session.snapshot().state());
            assertTrue(commands.dispatch(connect).addToHistory());

            try (SSLSocket peer = server.accept()) {
                IrcFrameReader reader = registration(peer, "guest");
                welcome(peer, events, "guest");
                for (String refusal : List.of("403", "405", "471", "473", "474", "475", "477", "499")) {
                    assertTrue(commands.dispatch("/join #room").addToHistory());
                    assertEquals("JOIN #room", reader.readFrame());
                    send(peer, ":server " + refusal + " guest #ROOM :private-marker");
                    ServerMessage received = await(events, ServerMessage.class);
                    assertEquals(refusal, received.message().command());
                    assertNull(received.message().trailingParam());
                    assertNull(session.snapshot().pendingJoin());
                }

                assertTrue(commands.dispatch("/join #room").addToHistory());
                assertEquals("JOIN #room", reader.readFrame());
                send(peer, ":server 470 guest #room #redirected :Forwarding");
                assertEquals("470", await(events, ServerMessage.class).message().command());
                assertEquals("#room", session.snapshot().pendingJoin());
                send(peer, ":server FAIL JOIN DENIED #room :private-marker");
                assertEquals(ReplyType.NUMERIC_ERROR, await(events, ServerMessage.class).replyType());
                assertNull(session.snapshot().pendingJoin());
                join(peer, reader, commands, events, "guest", "#other");
            }
        }
    }


    @Test
    void deliversUkrainianTextBetweenTwoSessionsAndFiltersOwnEchoAfterNickChange() throws Exception {
        try (LocalTlsServer server = new LocalTlsServer();
             SessionController first = new SessionController(server.trustingClientFactory());
             SessionController second = new SessionController(server.trustingClientFactory())) {
            BlockingQueue<ClientEvent> firstEvents = watch(first);
            BlockingQueue<ClientEvent> secondEvents = watch(second);
            CommandDispatcher firstCommands = new CommandDispatcher(first);
            CommandDispatcher secondCommands = new CommandDispatcher(second);
            firstCommands.dispatch("/nick first");
            firstCommands.dispatch("/connect localhost " + server.port());
            try (SSLSocket firstPeer = server.accept()) {
                IrcFrameReader firstReader = registration(firstPeer, "first");
                welcome(firstPeer, firstEvents, "first");
                join(firstPeer, firstReader, firstCommands, firstEvents, "first", "#chat");

                secondCommands.dispatch("/nick second");
                secondCommands.dispatch("/connect localhost " + server.port());
                try (SSLSocket secondPeer = server.accept()) {
                    IrcFrameReader secondReader = registration(secondPeer, "second");
                    welcome(secondPeer, secondEvents, "second");
                    join(secondPeer, secondReader, secondCommands, secondEvents, "second", "#chat");

                    assertFalse(firstCommands.dispatch("Вітаю!").addToHistory());
                    String message = firstReader.readFrame();
                    assertEquals("PRIVMSG #chat :Вітаю!", message);
                    send(firstPeer, ":FIRST!user@host " + message);
                    send(secondPeer, ":first!user@host " + message);
                    assertEquals("Вітаю!", await(secondEvents, ChannelMessage.class).text());
                    assertEquals("Вітаю!", await(firstEvents, MessageSent.class).text());
                    assertNoChatEventsUntilPing(firstPeer, firstEvents);
                    assertEquals("PONG :checkpoint", firstReader.readFrame());

                    send(firstPeer, ":FIRST!user@host NICK :Next[");
                    NicknameChanged change = await(firstEvents, NicknameChanged.class);
                    assertEquals("first", change.previousNickname());
                    assertEquals("Next[", change.nickname());
                    assertEquals("#chat", first.snapshot().channel());
                    firstCommands.dispatch("Після зміни ніку");
                    String renamedMessage = firstReader.readFrame();
                    assertEquals("PRIVMSG #chat :Після зміни ніку", renamedMessage);
                    assertEquals("Next[", await(firstEvents, MessageSent.class).sender());
                    send(secondPeer, ":Next[!user@host " + renamedMessage);
                    assertEquals("Next[", await(secondEvents, ChannelMessage.class).sender());

                    secondCommands.dispatch("Зустрічне повідомлення");
                    String reply = secondReader.readFrame();
                    assertEquals("PRIVMSG #chat :Зустрічне повідомлення", reply);
                    send(firstPeer, ":NEXT{!user@host PRIVMSG #CHAT :Власне відлуння");
                    send(firstPeer, ":first!user@host PRIVMSG #other :Чужий канал");
                    send(firstPeer, ":second!user@host " + reply);
                    ChannelMessage received = await(firstEvents, ChannelMessage.class);
                    assertEquals("second", received.sender());
                    assertEquals("Зустрічне повідомлення", received.text());
                    assertNoChatEventsUntilPing(firstPeer, firstEvents);
                }
            }
        }
    }


    private BlockingQueue<ClientEvent> watch(SessionController session) {
        BlockingQueue<ClientEvent> events = new LinkedBlockingQueue<>();
        session.addObserver(events::add);
        return events;
    }


    private IrcFrameReader registration(SSLSocket peer, String nickname) throws IOException {
        peer.startHandshake();
        IrcFrameReader reader = new IrcFrameReader(peer.getInputStream());
        assertEquals("NICK " + nickname, reader.readFrame());
        assertEquals("USER " + nickname + " 0 * :IRC client", reader.readFrame());
        return reader;
    }


    private void welcome(SSLSocket peer, BlockingQueue<ClientEvent> events, String nickname) throws Exception {
        send(peer, ":server 001 " + nickname + " :Welcome");
        assertEquals(ReplyType.WELCOME, await(events, ServerMessage.class).replyType());
    }


    private void join(SSLSocket peer, IrcFrameReader reader, CommandDispatcher commands,
                      BlockingQueue<ClientEvent> events, String nickname, String channel) throws Exception {
        assertTrue(commands.dispatch("/join " + channel).addToHistory());
        assertEquals("JOIN " + channel, reader.readFrame());
        send(peer, ":" + nickname + "!user@host JOIN " + channel);
        ChannelChanged confirmation = await(events, ChannelChanged.class);
        assertTrue(confirmation.joined());
        assertEquals(channel, confirmation.channel());
    }


    private void send(SSLSocket peer, String line) throws IOException {
        peer.getOutputStream().write(codec.encode(codec.parseRawLine(line)));
        peer.getOutputStream().flush();
    }


    private void assertNoChatEventsUntilPing(SSLSocket peer, BlockingQueue<ClientEvent> events) throws Exception {
        send(peer, "PING :checkpoint");
        List<ClientEvent> beforePing = new ArrayList<>();
        ClientEvent event;
        do {
            event = events.poll(5, SECONDS);
            assertNotNull(event);
            beforePing.add(event);
        } while (!(event instanceof ServerMessage message && message.replyType() == ReplyType.PING));

        assertFalse(beforePing.stream().anyMatch(this::isChatEvent));
    }


    private boolean isChatEvent(ClientEvent event) {
        return event instanceof ChannelMessage || event instanceof MessageSent
                || (event instanceof ServerMessage message && message.replyType() == ReplyType.PRIVMSG);
    }


    private <Event extends ClientEvent> Event await(BlockingQueue<ClientEvent> events, Class<Event> type)
            throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        ClientEvent event;
        do {
            event = events.poll(deadline - System.nanoTime(), NANOSECONDS);
            assertNotNull(event, "Очікувана подія не надійшла: " + type.getSimpleName());
            if (type == ChannelMessage.class && event instanceof ServerMessage message) {
                assertFalse(message.replyType() == ReplyType.PRIVMSG, "Сирий PRIVMSG потрапив до підписників.");
            }
        } while (!type.isInstance(event));
        return type.cast(event);
    }
}
