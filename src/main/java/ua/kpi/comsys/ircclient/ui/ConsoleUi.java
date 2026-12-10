package ua.kpi.comsys.ircclient.ui;

import org.jline.reader.Candidate;
import org.jline.reader.Completer;
import org.jline.reader.EndOfFileException;
import org.jline.reader.LineReader;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.reader.UserInterruptException;
import org.jline.terminal.Terminal;
import org.jline.utils.AttributedString;
import ua.kpi.comsys.ircclient.application.CommandDispatcher;
import ua.kpi.comsys.ircclient.application.SessionController;
import ua.kpi.comsys.ircclient.application.SessionState;

import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

public final class ConsoleUi {
    private static final String PROMPT = "irc> ";

    private final LineReader lineReader;
    private final CommandDispatcher dispatcher;
    private final ConsoleObserver console;
    private final LongSupplier sessionId;
    private boolean formOpen;

    public ConsoleUi(LineReader lineReader, CommandDispatcher dispatcher, ConsoleObserver console) {
        this.lineReader = lineReader;
        this.dispatcher = dispatcher;
        this.console = console;
        this.sessionId = () -> -1;
    }


    public ConsoleUi(Terminal terminal, SessionController controller) {
        this.dispatcher = new CommandDispatcher(controller, this::readFormField);
        ChatLineReader reader = new ChatLineReader(terminal);
        this.lineReader = reader;
        this.console = new ConsoleObserver(terminal, reader);
        this.sessionId = () -> controller.snapshot().sessionId();
        reader.setCompleter(commandCompleter(dispatcher));
        reader.configureEcho(console, () -> controller.snapshot().state() == SessionState.IN_CHANNEL);
    }


    ConsoleObserver console() {
        return console;
    }


    static Completer commandCompleter(CommandDispatcher dispatcher) {
        return (reader, line, candidates) -> {
            if (line.wordIndex() != 0 || !line.line().startsWith("/") || !line.word().startsWith("/")) {
                return;
            }
            String prefix = line.word().substring(0, line.wordCursor()).toLowerCase(Locale.ROOT);
            for (String command : dispatcher.commandNames()) {
                if (command.startsWith(prefix)) {
                    candidates.add(new Candidate(command));
                }
            }
        };
    }


    public void run() {
        console.showNotice("Для довідки введіть /help.");
        try {
            runCommands();
        } catch (EndOfFileException exception) {
            return;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            console.shutdownAnimation();
        }
    }


    private void runCommands() throws InterruptedException {
        while (true) {
            try {
                String line = readCommand();
                CommandDispatcher.Result result = dispatch(line);
                if (result.addToHistory()) {
                    rememberCommand(line);
                }
                String command = line.strip().split("(?U)\\s+", 2)[0];
                showResult(command, result);
                if (result.exitRequested()) {
                    return;
                }
                if (result.addToHistory() && "/connect".equalsIgnoreCase(command)) {
                    awaitConnection(sessionId.getAsLong());
                }
            } catch (UserInterruptException exception) {
                console.showNotice("Ввід скасовано. Для завершення введіть /exit.");
            }
        }
    }


    private void showResult(String command, CommandDispatcher.Result result) {
        if (result.output() != null) {
            if (!result.addToHistory()) {
                console.showError(result.output());
            } else if ("/help".equalsIgnoreCase(command)) {
                console.showHelp(result.output());
            } else {
                console.showNotice(result.output());
            }
        }
    }


    private void awaitConnection(long id) throws InterruptedException {
        Terminal terminal = lineReader.getTerminal();
        Thread inputThread = Thread.currentThread();
        Terminal.SignalHandler previous = terminal.handle(Terminal.Signal.INT, signal -> inputThread.interrupt());
        try {
            console.awaitConnection(id);
        } finally {
            terminal.handle(Terminal.Signal.INT, previous);
        }
    }


    String readCommand() {
        ChatLineReader reader = lineReader instanceof ChatLineReader chatReader ? chatReader : null;
        if (reader != null) {
            reader.commandPrompt = true;
            reader.echoReserved = false;
        }
        String styledPrompt = new AttributedString("irc>", ConsoleObserver.BLUE).toAnsi(lineReader.getTerminal()) + " ";
        try {
            return readLine(styledPrompt, null);
        } finally {
            if (reader != null) {
                reader.commandPrompt = false;
            }
        }
    }


    private CommandDispatcher.Result dispatch(String line) {
        try {
            CommandDispatcher.Result result = dispatcher.dispatch(line);
            if (result.output() != null && lineReader instanceof ChatLineReader reader && reader.echoReserved) {
                console.rejectEcho(line);
            }
            return result;
        } finally {
            if (formOpen) {
                formOpen = false;
                console.finishForm();
            }
        }
    }


    String readLine(String prompt, Character mask) {
        lineReader.setVariable(LineReader.DISABLE_HISTORY, true);
        return lineReader.readLine(prompt, mask);
    }


    private String readFormField(String prompt, boolean masked) {
        if (!formOpen) {
            formOpen = true;
            console.startForm();
        }
        lineReader.setVariable(LineReader.DISABLE_COMPLETION, true);
        try {
            return readLine(console.formPrompt(prompt), masked ? '*' : null);
        } finally {
            lineReader.setVariable(LineReader.DISABLE_COMPLETION, false);
        }
    }


    private void rememberCommand(String line) {
        lineReader.setVariable(LineReader.DISABLE_HISTORY, false);
        try {
            lineReader.getHistory().add(line);
        } finally {
            lineReader.setVariable(LineReader.DISABLE_HISTORY, true);
        }
    }

    static final class ChatLineReader extends LineReaderImpl {
        private ConsoleObserver console;
        private BooleanSupplier inChannel;
        private boolean commandPrompt;
        private boolean echoReserved;
        private boolean eraseSingleLine;

        ChatLineReader(Terminal terminal) {
            super(terminal, "IRC client", null);
        }


        ReentrantLock outputLock() {
            return lock;
        }


        void configureEcho(ConsoleObserver console, BooleanSupplier inChannel) {
            this.console = console;
            this.inChannel = inChannel;
        }


        @Override
        protected String finishBuffer() {
            String displayed = getBuffer().toString();
            String text = super.finishBuffer();
            if (commandPrompt && !text.isBlank() && !text.stripLeading().startsWith("/")
                    && inChannel.getAsBoolean()) {
                int columns = new AttributedString(PROMPT + displayed).columnLength();
                eraseSingleLine = displayed.codePoints().noneMatch(Character::isISOControl)
                        && columns < getTerminal().getWidth();
                console.reserveEcho(text);
                echoReserved = true;
            }
            return text;
        }


        @Override
        protected void cleanup() {
            boolean eraseOption = isSet(Option.ERASE_LINE_ON_FINISH);
            try {
                if (commandPrompt && echoReserved) {
                    option(Option.ERASE_LINE_ON_FINISH, !eraseSingleLine);
                }
                super.cleanup();
                if (commandPrompt && echoReserved && eraseSingleLine) {
                    getTerminal().writer().write("\033[1A\033[2K\r");
                    getTerminal().writer().flush();
                }
            } finally {
                option(Option.ERASE_LINE_ON_FINISH, eraseOption);
            }
        }
    }
}
