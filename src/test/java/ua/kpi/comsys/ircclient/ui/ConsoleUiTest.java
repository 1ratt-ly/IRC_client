package ua.kpi.comsys.ircclient.ui;

import org.jline.keymap.KeyMap;
import org.jline.reader.Candidate;
import org.jline.reader.LineReader;
import org.jline.reader.Parser;
import org.jline.reader.Reference;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.reader.impl.DefaultParser;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.DumbTerminal;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;
import org.jline.utils.InfoCmp.Capability;
import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.application.ClientEvent;
import ua.kpi.comsys.ircclient.application.CommandDispatcher;
import ua.kpi.comsys.ircclient.application.SessionController;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import ua.kpi.comsys.ircclient.storage.ReceivedMessage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleUiTest {
    @Test
    void onlyAddsAcceptedCommandsAndKeepsMaskedInputOutOfHistory() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (PipedInputStream input = new PipedInputStream();
             PipedOutputStream keyboard = new PipedOutputStream(input);
             Terminal terminal = terminal(input, screen);
             SessionController session = new SessionController()) {
            LineReaderImpl reader = new LineReaderImpl(terminal);
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            ConsoleUi ui = new ConsoleUi(reader, new CommandDispatcher(session), console);
            String up = KeyMap.key(terminal, Capability.key_up);

            keyboard.write(("hidden-marker\rтекст\r/unknown rejected-marker\r"
                    + "/nick wrong secret-marker\r/login account inline-marker\r/connect localhost invalid\r/nick first\r/exit\r" + up + "\r")
                    .getBytes(UTF_8));
            keyboard.flush();
            assertEquals("hidden-marker", ui.readLine("Прихований ввід: ", '*'));
            ui.run();
            assertEquals("/exit", ui.readLine("irc> ", null));

            List<String> history = new ArrayList<>();
            reader.getHistory().forEach(entry -> history.add(entry.line()));
            assertEquals(List.of("/nick first", "/exit"), history);
            assertEquals(true, reader.getVariable(LineReader.DISABLE_HISTORY));
            assertFalse(screen.toString(UTF_8).contains("hidden-marker"));
        }
    }


    @Test
    void routesSanitizedOutputAndPreservesPartiallyTypedUkrainianText() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (PipedInputStream input = new PipedInputStream();
             PipedOutputStream keyboard = new PipedOutputStream(input);
             Terminal terminal = terminal(input, screen);
             SessionController session = new SessionController()) {
            List<String> printedAbove = new ArrayList<>();
            LineReaderImpl reader = new LineReaderImpl(terminal) {
                @Override
                public void printAbove(String text) {
                    printedAbove.add(text);
                    super.printAbove(text);
                }
            };
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            ConsoleUi ui = new ConsoleUi(reader, new CommandDispatcher(session), console);
            console.onEvent(new ClientEvent.NicknameChanged(1, "Rat", "\033[31mNick\033[0m"));
            IrcCodec codec = new IrcCodec();
            console.onEvent(new ClientEvent.ServerMessage(1,
                    codec.parseRawLine("403 nick #chat :\033]0;hidden-title\007безпечна помилка"),
                    ReplyType.NUMERIC_ERROR));
            assertTrue(screen.toString(UTF_8).contains("Ваш нік змінено: Rat → Nick."));
            assertTrue(screen.toString(UTF_8).contains("Не вдалося знайти канал або його назва недійсна."));
            assertFalse(screen.toString(UTF_8).contains("безпечна помилка"));
            assertFalse(screen.toString(UTF_8).contains("hidden-title"));
            assertTrue(printedAbove.isEmpty());

            CompletableFuture<String> partialInput = new CompletableFuture<>();
            reader.getWidgets().put("observe-input", () -> partialInput.complete(reader.getBuffer().toString()));
            String shortcut = KeyMap.ctrl('G');
            reader.getKeyMaps().get(LineReader.MAIN).bind(new Reference("observe-input"), shortcut);
            FutureTask<String> completedLine = new FutureTask<>(() -> ui.readLine("irc> ", null));
            Thread.ofVirtual().start(completedLine);

            keyboard.write(("Україн" + shortcut).getBytes(UTF_8));
            keyboard.flush();
            assertEquals("Україн", partialInput.get(5, SECONDS));
            console.onEvent(new ClientEvent.ChannelMessage(1, new ReceivedMessage("localhost", 6697,
                    "#chat", "#chat", Instant.EPOCH, "Оля", "\033[2JПривіт")));
            keyboard.write("ський рядок\r".getBytes(UTF_8));
            keyboard.flush();
            assertEquals("Український рядок", completedLine.get(5, SECONDS));
            assertEquals(1, printedAbove.size());
            assertTrue(AttributedString.stripAnsi(printedAbove.getFirst()).endsWith(" |              Оля | Привіт"));
            assertTrue(reader.getHistory().isEmpty());
        }
    }


    @Test
    void completesAllRegisteredCommandsOnlyInTheFirstSlashToken() {
        try (SessionController session = new SessionController()) {
            CommandDispatcher dispatcher = new CommandDispatcher(session);
            assertEquals(12, dispatcher.commandNames().size());
            assertEquals(dispatcher.commandNames(), completions(dispatcher, "/"));
            assertEquals(List.of("/help", "/history"), completions(dispatcher, "/h"));
            assertEquals(List.of(), completions(dispatcher, "/join /h"));
            assertEquals(List.of(), completions(dispatcher, "звичайний /h"));
            assertEquals(List.of(), completions(dispatcher, " /h"));
        }
    }


    @Test
    void formatsMarkersAndFixedWidthPrefixesAndSeparatesBlocksOnlyOnce() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (Terminal terminal = terminal(new ByteArrayInputStream(new byte[0]), screen)) {
            LineReader reader = new LineReaderImpl(terminal);
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            Instant receivedAt = Instant.parse("2026-07-01T12:34:56.123Z");
            ReceivedMessage message = new ReceivedMessage("localhost", 6697, "#room", "#room",
                    receivedAt, "VeryLongNickname123456", "Привіт");
            console.onEvent(new ClientEvent.ChannelChanged(1, "#room", true));
            console.onEvent(new ClientEvent.HistoryResult(1, "#room", List.of(message), null));
            console.onEvent(new ClientEvent.ChannelMessage(1, message));
            console.onEvent(new ClientEvent.MessageSent(1, "#room", "Me", "Ще рядок"));
            console.onEvent(new ClientEvent.ChannelChanged(1, "#room", false));
            console.showError("Попередження");

            String output = screen.toString(UTF_8);
            assertTrue(output.contains("\033["));
            List<String> lines = AttributedString.stripAnsi(output).lines().toList();
            assertEquals(List.of("-->", "--", "--", "VeryLongNickname", "Me", "<--", "!!"),
                    lines.stream().filter(line -> !line.isBlank()).map(line -> line.split(" \\| ", 3)[1].strip()).toList());
            assertEquals(List.of(1, 4, 7, 9),
                    java.util.stream.IntStream.range(0, lines.size()).filter(index -> lines.get(index).isEmpty()).boxed().toList());
            for (String line : lines) {
                if (!line.isEmpty()) {
                    String[] columns = line.split(" \\| ", 3);
                    assertTrue(columns[0].matches("\\d{2}:\\d{2}:\\d{2}"));
                    assertEquals(16, columns[1].length());
                }
            }
            String localTime = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault()).format(receivedAt);
            assertTrue(lines.get(3).startsWith(localTime));
            assertTrue(lines.get(3).contains("2026-07-01T12:34:56.123Z"));
            assertTrue(lines.get(5).endsWith(" | Привіт"));
            assertFalse(lines.get(5).contains("#room"));
        }
    }


    @Test
    void erasesTheSingleLineBeforeShowingTheLocalEchoAndPreservesConcurrentOutput() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (PipedInputStream input = new PipedInputStream();
             PipedOutputStream keyboard = new PipedOutputStream(input);
             Terminal terminal = terminal(input, screen);
             SessionController session = new SessionController()) {
            ConsoleUi.ChatLineReader reader = new ConsoleUi.ChatLineReader(terminal);
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            reader.configureEcho(console, () -> true);
            ConsoleUi ui = new ConsoleUi(reader, new CommandDispatcher(session), console);

            keyboard.write("Власний \\рядок\r".getBytes(UTF_8));
            keyboard.flush();
            assertEquals("Власний рядок", ui.readCommand());
            String clear = "\033[1A\033[2K\r";
            assertTrue(screen.toString(UTF_8).contains(clear));

            console.onEvent(new ClientEvent.ChannelMessage(1, new ReceivedMessage("localhost", 6697,
                    "#chat", "#chat", Instant.EPOCH, "Оля", "Одночасний рядок")));
            assertFalse(screen.toString(UTF_8).contains("Одночасний рядок"));
            console.onEvent(new ClientEvent.MessageSent(1, "#chat", "Я", "Власний рядок"));
            String output = screen.toString(UTF_8);
            String afterErase = AttributedString.stripAnsi(output.substring(output.lastIndexOf(clear) + clear.length()));
            assertEquals(1, afterErase.lines().filter(line -> line.contains("Власний рядок")).count());
            assertTrue(afterErase.contains("Одночасний рядок"));

            screen.reset();
            String wrapped = "Довгий рядок ".repeat(9).strip();
            keyboard.write((wrapped + "\r/exit\r").getBytes(UTF_8));
            keyboard.flush();
            assertEquals(wrapped, ui.readCommand());
            assertFalse(screen.toString(UTF_8).contains(clear));
            console.onEvent(new ClientEvent.MessageSent(1, "#chat", "Я", wrapped));
            assertEquals(1, AttributedString.stripAnsi(screen.toString(UTF_8)).lines()
                    .filter(line -> line.contains(" |                Я | ")).count());
            assertEquals("/exit", ui.readCommand());
            assertFalse(screen.toString(UTF_8).contains(clear));
        }
    }


    @Test
    void releasesTheOutputReservationWhenSendingIsRejected() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        byte[] input = "відхилений рядок\r/exit\r".getBytes(UTF_8);
        try (Terminal terminal = terminal(new ByteArrayInputStream(input), screen);
             SessionController session = new SessionController()) {
            ConsoleUi.ChatLineReader reader = new ConsoleUi.ChatLineReader(terminal);
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            reader.configureEcho(console, () -> true);
            ConsoleUi ui = new ConsoleUi(reader, new CommandDispatcher(session), console);
            ui.run();

            String output = screen.toString(UTF_8);
            String clear = "\033[1A\033[2K\r";
            assertTrue(output.contains(clear));
            String afterErase = AttributedString.stripAnsi(output.substring(output.lastIndexOf(clear) + clear.length()));
            assertTrue(afterErase.contains("!! | Щоб надіслати повідомлення"));
            assertTrue(afterErase.contains("/exit"));
            assertFalse(afterErase.contains("відхилений рядок"));
        }
    }


    @Test
    void printsSuccessfulHelpAsOnePlainBlockAndKeepsSyntaxErrorsFormatted() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        byte[] input = "/help\r/help зайве\r/exit\r".getBytes(UTF_8);
        try (Terminal terminal = terminal(new ByteArrayInputStream(input), screen);
             SessionController session = new SessionController()) {
            new ConsoleUi(terminal, session).run();
            String terminalOutput = screen.toString(UTF_8).replaceAll("\\x1B(?:\\[[0-?]*[ -/]*[@-~]|[=>])", "");
            String output = terminalOutput.replace("\r\n", "\n").replace("\r", "");
            int start = output.indexOf("Підключення та сесія:");
            String lastNote = "/join ##trpz-ia43-demo.";
            int end = output.indexOf(lastNote, start) + lastNote.length();

            assertEquals("\n\n", output.substring(start - 2, start), output.substring(0, start));
            assertEquals("\n\n", output.substring(end, end + 2));
            assertEquals(12, output.substring(start, end).lines().filter(line -> line.startsWith("  /")).count());
            assertFalse(output.substring(start, end).contains(" | "));
            assertEquals(1, output.lines().filter(line -> line.contains("Підключення та сесія:")).count());
            assertTrue(output.contains("!! | Синтаксис команди: /help"));
        }
    }


    @Test
    void colorsOwnAndIncomingNicknamesByFullSessionCaseMappingAndClipsWideNames() throws Exception {
        try (Terminal terminal = terminal(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream())) {
            List<AttributedString> rows = new ArrayList<>();
            LineReaderImpl reader = new LineReaderImpl(terminal) {
                @Override
                public boolean isReading() {
                    return true;
                }


                @Override
                public void printAbove(AttributedString row) {
                    if (row.length() > 0) {
                        rows.add(row);
                    }
                }
            };
            ConsoleObserver console = new ConsoleObserver(terminal, reader);
            IrcCodec codec = new IrcCodec();
            console.onEvent(chat(1, "NicknameFullLength[Alpha", "Перший"));
            console.onEvent(new ClientEvent.MessageSent(1, "#chat", "nICKNAMEFULLLENGTH{aLPHA", "Другий"));
            assertEquals(rows.get(0).styleAt(11), rows.get(1).styleAt(11));
            assertEquals(colorFor("nicknamefulllength{alpha"), rows.getFirst().styleAt(11));

            console.onEvent(new ClientEvent.ServerMessage(1,
                    codec.parseRawLine("005 me CASEMAPPING=ascii :supported"), ReplyType.ISUPPORT));
            console.onEvent(chat(1, "NicknameFullLength[Alpha", "Третій"));
            assertEquals(colorFor("nicknamefulllength[alpha"), rows.getLast().styleAt(11));
            assertNotEquals(rows.getFirst().styleAt(11), rows.getLast().styleAt(11));

            console.onEvent(chat(1, "ABCDEFGHIJKLMNO界остача", "Широкий нік"));
            for (AttributedString row : rows) {
                String plain = AttributedString.stripAnsi(row.toAnsi(terminal));
                String[] columns = plain.split(" \\| ", 3);
                assertEquals(16, new AttributedString(columns[1]).columnLength());
            }
            assertEquals("ABCDEFGHIJKLMNO", rows.getLast().toString().split(" \\| ", 3)[1].strip());
            console.shutdownAnimation();
        }
    }


    @Test
    void recordsFastWelcomeAndNicknameConflictsAndDiscardsLateSpinnerFrames() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (PipedInputStream input = new PipedInputStream();
             PipedOutputStream keyboard = new PipedOutputStream(input);
             Terminal terminal = terminal(input, screen);
             SessionController session = new SessionController();
             ManualAnimation animation = new ManualAnimation()) {
            ConsoleUi.ChatLineReader reader = new ConsoleUi.ChatLineReader(terminal);
            ConsoleObserver console = new ConsoleObserver(terminal, reader, animation);
            reader.configureEcho(console, () -> false);
            ConsoleUi ui = new ConsoleUi(reader, new CommandDispatcher(session), console);
            IrcCodec codec = new IrcCodec();

            console.onEvent(new ClientEvent.Connecting(7, "localhost", 6697, "tester"));
            assertTrue(AttributedString.stripAnsi(screen.toString(UTF_8)).contains("| Підключення"));
            animation.tick.run();
            assertTrue(AttributedString.stripAnsi(screen.toString(UTF_8)).contains("/ Підключення"));
            assertEquals(100, animation.periodMillis);
            Runnable oldTick = animation.tick;
            console.onEvent(new ClientEvent.ServerMessage(7,
                    codec.parseRawLine("001 tester :Welcome"), ReplyType.WELCOME));
            awaitCompletedConnection(console, 7);

            console.onEvent(new ClientEvent.Connecting(8, "localhost", 6697, "tester"));
            Runnable latestTick = animation.tick;
            String beforeOldTick = screen.toString(UTF_8);
            oldTick.run();
            assertEquals(beforeOldTick, screen.toString(UTF_8));
            console.onEvent(new ClientEvent.ServerMessage(8,
                    codec.parseRawLine("433 tester tester :In use"), ReplyType.NICKNAME_IN_USE));
            awaitCompletedConnection(console, 8);

            CompletableFuture<Boolean> promptStarted = new CompletableFuture<>();
            reader.getWidgets().put(LineReader.CALLBACK_INIT, () -> promptStarted.complete(true));
            FutureTask<String> nextLine = new FutureTask<>(ui::readCommand);
            Thread.ofVirtual().start(nextLine);
            assertTrue(promptStarted.get(5, SECONDS));
            keyboard.write("/nick second".getBytes(UTF_8));
            keyboard.flush();
            latestTick.run();
            keyboard.write('\r');
            keyboard.flush();
            assertEquals("/nick second", nextLine.get(5, SECONDS));

            String output = screen.toString(UTF_8);
            String plain = AttributedString.stripAnsi(output);
            assertTrue(plain.contains("Підключення підтверджено."));
            assertTrue(plain.contains("Цей нік зайнятий."));
            assertEquals(2, output.split(java.util.regex.Pattern.quote("\r\033[2K"), -1).length - 1);
            assertFalse(plain.substring(plain.indexOf("irc>")).contains("Підключення до localhost"));
            console.shutdownAnimation();
        }
    }


    @Test
    void dumbTerminalReportsConnectionWithoutFramesOrEscapeCleanup() throws Exception {
        ByteArrayOutputStream screen = new ByteArrayOutputStream();
        try (Terminal terminal = new DumbTerminal("test", Terminal.TYPE_DUMB,
                new ByteArrayInputStream(new byte[0]), screen, UTF_8);
             ManualAnimation animation = new ManualAnimation()) {
            ConsoleObserver console = new ConsoleObserver(terminal, new LineReaderImpl(terminal), animation);
            console.onEvent(new ClientEvent.Connecting(3, "localhost", 6697, "tester"));
            console.onEvent(new ClientEvent.Disconnected(3, ClientEvent.DisconnectReason.EOF, null));
            awaitCompletedConnection(console, 3);
            console.shutdownAnimation();

            assertNull(animation.tick);
            assertFalse(screen.toString(UTF_8).contains("\r\033[2K"));
            assertTrue(screen.toString(UTF_8).contains("Сервер закрив з’єднання IRC."));
        }
    }


    private ClientEvent.ChannelMessage chat(long sessionId, String nickname, String body) {
        return new ClientEvent.ChannelMessage(sessionId, new ReceivedMessage("localhost", 6697,
                "#chat", "#chat", Instant.EPOCH, nickname, body));
    }


    private AttributedStyle colorFor(String canonical) {
        List<Integer> palette = List.of(25, 28, 90, 130, 23, 88, 54);
        return AttributedStyle.DEFAULT.foreground(palette.get(Math.floorMod(canonical.hashCode(), palette.size()))).bold();
    }


    private void awaitCompletedConnection(ConsoleObserver console, long sessionId) throws Exception {
        FutureTask<Void> wait = new FutureTask<>(() -> {
            console.awaitConnection(sessionId);
            return null;
        });
        Thread.ofVirtual().start(wait);
        wait.get(5, SECONDS);
    }


    private static final class ManualAnimation extends ScheduledThreadPoolExecutor {
        private Runnable tick;
        private long periodMillis;

        ManualAnimation() {
            super(1);
            setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        }


        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
            tick = command;
            periodMillis = unit.toMillis(period);
            return super.scheduleAtFixedRate(() -> { }, 1, 1, TimeUnit.DAYS);
        }
    }


    private List<String> completions(CommandDispatcher dispatcher, String input) {
        DefaultParser parser = new DefaultParser();
        List<Candidate> candidates = new ArrayList<>();
        ConsoleUi.commandCompleter(dispatcher).complete(null,
                parser.parse(input, input.length(), Parser.ParseContext.COMPLETE), candidates);
        return candidates.stream().map(Candidate::value).toList();
    }


    private Terminal terminal(InputStream input, ByteArrayOutputStream output) throws Exception {
        Terminal terminal = new DumbTerminal("test", "xterm", input, output, UTF_8);
        terminal.setSize(new Size(80, 24));
        return terminal;
    }
}
