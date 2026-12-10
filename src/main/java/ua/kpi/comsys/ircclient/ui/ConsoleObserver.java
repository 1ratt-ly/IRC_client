package ua.kpi.comsys.ircclient.ui;

import org.jline.reader.LineReader;
import org.jline.terminal.Terminal;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import ua.kpi.comsys.ircclient.application.ChannelInfoRequest;
import ua.kpi.comsys.ircclient.application.ClientEvent;
import ua.kpi.comsys.ircclient.application.ClientObserver;
import ua.kpi.comsys.ircclient.irc.IrcNetworkRules;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;
import ua.kpi.comsys.ircclient.irc.NickServClient.Outcome;
import ua.kpi.comsys.ircclient.storage.ReceivedMessage;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

public final class ConsoleObserver implements ClientObserver {
    private static final int PREFIX_WIDTH = 16;
    private static final List<Integer> NICK_COLORS = List.of(25, 28, 90, 130, 23, 88, 54);
    private static final String SPINNER_FRAMES = "|/-\\";
    private static final String CLEAR_SPINNER_ROW = "\r\033[2K";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final AttributedStyle GRAY = AttributedStyle.DEFAULT.foreground(85, 85, 85);
    static final AttributedStyle BLUE = AttributedStyle.DEFAULT.foreground(0, 0, 139).bold();
    private static final AttributedStyle GREEN = AttributedStyle.DEFAULT.foreground(0, 100, 0);
    private static final AttributedStyle PURPLE = AttributedStyle.DEFAULT.foreground(112, 28, 112);
    private static final AttributedStyle RED = AttributedStyle.DEFAULT.foreground(139, 0, 0).bold();

    private static final Pattern OSC = Pattern.compile(
            "(?:\\x1B\\]|\\x9D)[\\s\\S]*?(?:\\x07|\\x1B\\\\|\\x9C|\\z)");
    private static final Pattern TERMINAL_STRINGS = Pattern.compile(
            "(?:\\x1B[P_X^]|[\\x90\\x98\\x9E\\x9F])[\\s\\S]*?(?:\\x1B\\\\|\\x9C|\\z)");
    private static final Pattern ESCAPE_SEQUENCES = Pattern.compile(
            "(?:\\x1B\\[|\\x9B)[0-?]*[ -/]*(?:[@-~]|\\z)|\\x1B[ -/]*[0-~]");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("[\\x00-\\x1F\\x7F-\\x9F]");

    private record ConnectionAttempt(long sessionId, CountDownLatch ready) {
    }

    private final Terminal terminal;
    private final LineReader lineReader;
    private final ReentrantLock outputLock;
    private final ArrayDeque<String> pendingEchoes = new ArrayDeque<>();
    private final ArrayDeque<Runnable> deferredOutput = new ArrayDeque<>();
    private final ScheduledExecutorService animation;
    private IrcNetworkRules networkRules = new IrcNetworkRules();
    private ConnectionAttempt connection;
    private ScheduledFuture<?> spinnerTask;
    private int spinnerFrame;
    private String spinnerLabel;
    private boolean animationClosed;
    private boolean hasOutput;
    private boolean lastRowBlank;
    private boolean blockEnded;

    public ConsoleObserver(Terminal terminal, LineReader lineReader) {
        this(terminal, lineReader, Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("irc-connect-spinner").factory()));
    }


    ConsoleObserver(Terminal terminal, LineReader lineReader, ScheduledExecutorService animation) {
        this.animation = animation;
        this.terminal = terminal;
        this.lineReader = lineReader;
        this.outputLock = lineReader instanceof ConsoleUi.ChatLineReader reader
                ? reader.outputLock() : new ReentrantLock();
    }


    @Override
    public void onEvent(ClientEvent event) {
        outputLock.lock();
        try {
            if (event instanceof ClientEvent.Connecting connecting) {
                beginConnection(connecting);
                return;
            }
            if (event instanceof ClientEvent.ServerMessage received && received.replyType() == ReplyType.ISUPPORT) {
                networkRules.applyISupport(received.message());
                return;
            }
            ConnectionAttempt finished = matchingConnectionResult(event);
            if (finished != null) {
                stopSpinner();
            }
            try {
                renderOrQueue(event);
            } finally {
                if (finished != null) {
                    finished.ready().countDown();
                }
            }
        } finally {
            outputLock.unlock();
        }
    }


    void awaitConnection(long sessionId) throws InterruptedException {
        CountDownLatch ready;
        outputLock.lockInterruptibly();
        try {
            if (connection == null || connection.sessionId() != sessionId) {
                return;
            }
            ready = connection.ready();
        } finally {
            outputLock.unlock();
        }
        ready.await();
    }


    void shutdownAnimation() {
        outputLock.lock();
        try {
            animationClosed = true;
            stopSpinner();
            if (connection != null) {
                connection.ready().countDown();
            }
            animation.shutdownNow();
        } finally {
            outputLock.unlock();
        }
    }


    private void beginConnection(ClientEvent.Connecting event) {
        stopSpinner();
        if (connection != null) {
            connection.ready().countDown();
        }
        connection = new ConnectionAttempt(event.sessionId(), new CountDownLatch(1));
        networkRules = new IrcNetworkRules();
        spinnerLabel = " Підключення до " + sanitize(event.host()) + "…";
        if (animationClosed || Terminal.TYPE_DUMB.equals(terminal.getType())
                || Terminal.TYPE_DUMB_COLOR.equals(terminal.getType()) || lineReader.isReading()
                || terminal.getWidth() < 2) {
            writeBlock("-->", GREEN, List.of(spinnerLabel.stripLeading()));
            if (animationClosed) {
                connection.ready().countDown();
            }
            return;
        }
        if (blockEnded) {
            separateBlock();
            blockEnded = false;
        }
        spinnerFrame = 0;
        drawSpinner();
        spinnerTask = animation.scheduleAtFixedRate(() -> advanceSpinner(event.sessionId()),
                100, 100, TimeUnit.MILLISECONDS);
    }


    private ConnectionAttempt matchingConnectionResult(ClientEvent event) {
        if (connection == null || event.sessionId() != connection.sessionId() || connection.ready().getCount() == 0) {
            return null;
        }
        if (event instanceof ClientEvent.Disconnected) {
            return connection;
        }
        if (event instanceof ClientEvent.ServerMessage received) {
            return switch (received.replyType()) {
                case WELCOME, NICKNAME_IN_USE, NUMERIC_ERROR, ERROR -> connection;
                default -> null;
            };
        }
        return null;
    }


    private void advanceSpinner(long sessionId) {
        outputLock.lock();
        try {
            if (spinnerTask != null && connection.sessionId() == sessionId) {
                spinnerFrame = (spinnerFrame + 1) % SPINNER_FRAMES.length();
                drawSpinner();
            }
        } finally {
            outputLock.unlock();
        }
    }


    private void drawSpinner() {
        AttributedString frame = new AttributedString(SPINNER_FRAMES.charAt(spinnerFrame) + spinnerLabel, GREEN);
        terminal.writer().print("\r" + frame.columnSubSequence(0, Math.max(1, terminal.getWidth() - 1)).toAnsi(terminal));
        terminal.writer().flush();
    }


    private void stopSpinner() {
        if (spinnerTask != null) {
            ScheduledFuture<?> task = spinnerTask;
            spinnerTask = null;
            task.cancel(false);
            eraseSpinnerRow();
        }
    }


    private void eraseSpinnerRow() {
        terminal.writer().print(CLEAR_SPINNER_ROW);
        terminal.writer().flush();
    }


    private void renderOrQueue(ClientEvent event) {
        if (event instanceof ClientEvent.MessageSent message) {
            showChat(Instant.now(), message.sender(), nicknameStyle(message.sender()), message.text());
            if (message.text().equals(pendingEchoes.peekFirst())) {
                pendingEchoes.removeFirst();
                flushDeferredOutput();
            }
        } else if (event instanceof ClientEvent.ChannelMessage message) {
            AttributedStyle style = nicknameStyle(message.sender());
            enqueueOutput(() -> showChat(message.received().receivedAt(), message.sender(), style, message.text()));
        } else if (event instanceof ClientEvent.Disconnected disconnected) {
            pendingEchoes.clear();
            flushDeferredOutput();
            if (disconnected.reason() == ClientEvent.DisconnectReason.USER_EXIT
                    || disconnected.reason() == ClientEvent.DisconnectReason.EOF) {
                writeBlock("<--", GRAY, List.of(disconnected.reason().message()));
            } else {
                writeBlock("!!", RED, List.of(disconnected.reason().message()));
            }
        } else {
            enqueueOutput(() -> renderEvent(event));
        }
    }


    public void show(String text) {
        showError(text);
    }


    void showNotice(String text) {
        output(() -> writeRow(Instant.now(), "--", PURPLE, text));
    }


    void showError(String text) {
        output(() -> writeRow(Instant.now(), "!!", RED, text));
    }


    void showHelp(String text) {
        output(() -> {
            separateBlock();
            printRow(new AttributedString(text.stripTrailing()));
            hasOutput = true;
            lastRowBlank = false;
            separateBlock();
            blockEnded = false;
        });
    }


    void startForm() {
        output(() -> {
            separateBlock();
            blockEnded = false;
        });
    }


    String formPrompt(String text) {
        return formatRow(Instant.now(), "--", PURPLE, text).toAnsi(terminal);
    }


    void finishForm() {
        output(() -> {
            hasOutput = true;
            lastRowBlank = false;
            separateBlock();
            blockEnded = false;
        });
    }


    void reserveEcho(String text) {
        pendingEchoes.addLast(text);
    }


    void rejectEcho(String text) {
        outputLock.lock();
        try {
            pendingEchoes.removeLastOccurrence(text);
            flushDeferredOutput();
        } finally {
            outputLock.unlock();
        }
    }


    private void output(Runnable action) {
        outputLock.lock();
        try {
            enqueueOutput(action);
        } finally {
            outputLock.unlock();
        }
    }


    private void enqueueOutput(Runnable action) {
        if (pendingEchoes.isEmpty()) {
            action.run();
        } else {
            deferredOutput.addLast(action);
        }
    }


    private void flushDeferredOutput() {
        while (pendingEchoes.isEmpty() && !deferredOutput.isEmpty()) {
            deferredOutput.removeFirst().run();
        }
    }


    private void renderEvent(ClientEvent event) {
        switch (event) {
            case ClientEvent.ChannelChanged changed -> {
                if (changed.joined()) {
                    writeBlock("-->", GREEN, List.of("Ви увійшли в канал " + changed.channel() + "."));
                } else {
                    writeBlock("<--", GRAY, List.of("Ви залишили канал " + changed.channel() + "."));
                }
            }
            case ClientEvent.NicknameChanged changed ->
                    writeRow(Instant.now(), "--", PURPLE, "Ваш нік змінено: " + changed.previousNickname() + " → " + changed.nickname() + ".");
            case ClientEvent.ServerMessage received -> showServerReply(received);
            case ClientEvent.HistoryResult history -> showHistory(history);
            case ClientEvent.ChannelInfoResult info -> showChannelInfo(info.result());
            case ClientEvent.NickProtectionWarning ignored ->
                    writeRow(Instant.now(), "!!", RED, "NickServ попереджає про захист ніку. "
                            + "Якщо це ваш акаунт, виконайте /login. Інакше оберіть інший нік через /nick.");
            case ClientEvent.NickServResult result -> showNickServResult(result.outcome());
            default -> {
            }
        }
    }


    private AttributedStyle nicknameStyle(String nickname) {
        String canonical = networkRules.normalizeName(nickname);
        int color = NICK_COLORS.get(Math.floorMod(canonical.hashCode(), NICK_COLORS.size()));
        return AttributedStyle.DEFAULT.foreground(color).bold();
    }


    private void showChat(Instant time, String sender, AttributedStyle style, String text) {
        writeRow(time, sender, style, text);
    }


    private void showHistory(ClientEvent.HistoryResult history) {
        if (history.warning() != null) {
            writeBlock("!!", RED, List.of(history.warning()));
        } else if (history.messages().isEmpty()) {
            writeBlock("--", PURPLE, List.of("Історія каналу " + history.channel() + " порожня."));
        } else {
            separateBlock();
            blockEnded = false;
            writeRow(Instant.now(), "--", PURPLE, "Історія каналу " + history.channel() + " (UTC):");
            for (ReceivedMessage message : history.messages()) {
                writeRow(message.receivedAt(), "--", PURPLE,
                        message.receivedAt().toString() + " " + message.sender() + ": " + message.body());
            }
            blockEnded = true;
        }
    }


    private void showChannelInfo(ChannelInfoRequest.Result info) {
        List<String> lines = new ArrayList<>();
        lines.add("Канал: " + info.channel());
        switch (info.topicStatus()) {
            case SET -> lines.add("Тема: " + info.topic());
            case ABSENT -> lines.add("Тему не встановлено.");
            case UNAVAILABLE -> lines.add("Тема недоступна.");
            case WAITING -> {
            }
        }
        String names = info.nicknames().isEmpty() ? "—" : String.join(", ", info.nicknames());
        switch (info.namesStatus()) {
            case COMPLETE -> lines.add("Видимі учасники (" + info.nicknames().size() + "): " + names);
            case PARTIAL -> lines.add("Неповний список. Отримано видимих ніків: " + info.nicknames().size() + ". " + names);
            case UNAVAILABLE -> lines.add("Список учасників недоступний.");
            case WAITING -> {
            }
        }
        writeBlock("--", PURPLE, lines);
    }


    private void showNickServResult(Outcome outcome) {
        String message = switch (outcome) {
            case EMAIL_SENT -> "NickServ надіслав лист із кодом. Для підтвердження введіть /verify.";
            case VERIFIED -> "NickServ підтвердив реєстрацію.";
            case IDENTIFIED -> "NickServ підтвердив вхід до акаунта.";
            case REFUSED -> "NickServ відхилив запит. Перевірте введені дані.";
            case UNAVAILABLE -> "Служба NickServ недоступна.";
            case TIMEOUT -> "Час очікування відповіді NickServ вичерпано.";
        };
        switch (outcome) {
            case REFUSED, UNAVAILABLE, TIMEOUT -> writeBlock("!!", RED, List.of(message));
            default -> writeBlock("--", PURPLE, List.of(message));
        }
    }


    private void showServerReply(ClientEvent.ServerMessage received) {
        switch (received.replyType()) {
            case WELCOME -> writeBlock("-->", GREEN, List.of("Підключення підтверджено. Для входу введіть /join <канал>."));
            case NICKNAME_IN_USE ->
                    writeRow(Instant.now(), "!!", RED, "Цей нік зайнятий. Виберіть інший через /nick <нік>.");
            case NUMERIC_ERROR -> writeRow(Instant.now(), "!!", RED, numericErrorMessage(received.message().command()));
            case ERROR -> writeRow(Instant.now(), "!!", RED, "Сервер IRC повідомив про помилку з’єднання.");
            case TOPIC -> {
                if (!received.message().middleParams().isEmpty() && received.message().trailingParam() != null) {
                    writeBlock("--", PURPLE, List.of("Тема каналу " + received.message().middleParams().getFirst()
                            + " — " + received.message().trailingParam()));
                }
            }
            default -> {
            }
        }
    }


    private void writeBlock(String prefix, AttributedStyle style, List<String> lines) {
        separateBlock();
        blockEnded = false;
        for (String line : lines) {
            writeRow(Instant.now(), prefix, style, line);
        }
        blockEnded = true;
    }


    private void separateBlock() {
        if (hasOutput && !lastRowBlank) {
            printRow(AttributedString.EMPTY);
            lastRowBlank = true;
        }
    }


    private void writeRow(Instant time, String prefix, AttributedStyle style, String text) {
        if (blockEnded) {
            separateBlock();
            blockEnded = false;
        }
        printRow(formatRow(time, prefix, style, text));
        hasOutput = true;
        lastRowBlank = false;
    }


    private AttributedString formatRow(Instant time, String prefix, AttributedStyle style, String text) {
        AttributedString clipped = new AttributedString(sanitize(prefix)).columnSubSequence(0, PREFIX_WIDTH);
        String column = " ".repeat(PREFIX_WIDTH - clipped.columnLength()) + clipped;
        return new AttributedStringBuilder()
                .style(GRAY).append(TIME.format(time.atZone(ZoneId.systemDefault()))).append(" | ")
                .style(style).append(column)
                .style(GRAY).append(" | ")
                .style(style == RED ? RED : AttributedStyle.DEFAULT).append(sanitize(text))
                .toAttributedString();
    }


    private void printRow(AttributedString row) {
        if (spinnerTask != null) {
            eraseSpinnerRow();
        }
        if (lineReader.isReading()) {
            lineReader.printAbove(row);
        } else {
            terminal.writer().println(row.toAnsi(terminal));
            terminal.writer().flush();
        }
        if (spinnerTask != null) {
            drawSpinner();
        }
    }


    private String numericErrorMessage(String code) {
        return switch (code) {
            case "401" -> "Такого ніка або служби немає.";
            case "403" -> "Не вдалося знайти канал або його назва недійсна.";
            case "404" -> "Сервер заборонив надсилати повідомлення до каналу.";
            case "405" -> "Досягнуто ліміту каналів на сервері.";
            case "421" -> "Сервер IRC не підтримує цю команду.";
            case "432" -> "Сервер відхилив формат ніка.";
            case "437" -> "Вибраний нік або канал тимчасово недоступний.";
            case "442" -> "Ви не перебуваєте в цьому каналі.";
            case "461" -> "Серверу бракує параметрів команди.";
            case "464" -> "Сервер відхилив дані для входу.";
            case "471" -> "Канал заповнений.";
            case "473" -> "Для входу в канал потрібне запрошення.";
            case "474" -> "Вхід у канал заблоковано.";
            case "475" -> "Для входу в канал потрібен правильний ключ.";
            case "476", "479" -> "Сервер відхилив назву або маску каналу.";
            case "477", "489" -> "Поточна сесія не відповідає вимогам каналу для входу.";
            case "482" -> "Для цієї дії потрібні права оператора каналу.";
            case "FAIL" -> "Сервер відхилив запит входу в канал.";
            default -> "Сервер відхилив дію IRC (" + code + ").";
        };
    }


    private String sanitize(String text) {
        String safeText = OSC.matcher(text).replaceAll("");
        safeText = TERMINAL_STRINGS.matcher(safeText).replaceAll("");
        safeText = ESCAPE_SEQUENCES.matcher(safeText).replaceAll("");
        return CONTROL_CHARACTERS.matcher(safeText).replaceAll("");
    }
}
