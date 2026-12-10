package ua.kpi.comsys.ircclient.ui;

import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import ua.kpi.comsys.ircclient.application.SessionController;
import ua.kpi.comsys.ircclient.storage.HistoryObserver;
import ua.kpi.comsys.ircclient.storage.HistoryWorker;
import ua.kpi.comsys.ircclient.storage.MessageHistoryStore;

import java.io.IOException;
import java.nio.file.Path;

public final class Main {
    private Main() {
    }


    public static void main(String[] arguments) {
        try (Terminal terminal = openTerminal()) {
            boolean withoutDatabase = arguments.length == 1 && "--no-db".equals(arguments[0]);
            try (HistoryWorker history = withoutDatabase ? null
                    : new HistoryWorker(new MessageHistoryStore(Path.of("config/database.properties")));
                 SessionController controller = new SessionController(history)) {
                ConsoleUi ui = new ConsoleUi(terminal, controller);
                ConsoleObserver console = ui.console();
                controller.addObserver(console);
                if (withoutDatabase) {
                    console.showNotice("Режим без бази даних. Локальну історію вимкнено.");
                } else {
                    controller.addObserver(new HistoryObserver(history, console::showError, console::showNotice));
                }
                ui.run();
            }
        } catch (IOException | IllegalStateException | LinkageError exception) {
            System.err.println("Не вдалося запустити або закрити системний JNI-термінал."
                    + " Запустіть клієнт в інтерактивній консолі, наприклад Windows CMD.");
            System.exit(1);
        }
    }


    private static Terminal openTerminal() throws IOException {
        Terminal terminal = TerminalBuilder.builder()
                .system(true)
                .provider(TerminalBuilder.PROP_PROVIDER_JNI)
                .dumb(false)
                .build();
        if (Terminal.TYPE_DUMB.equals(terminal.getType())) {
            terminal.close();
            throw new IOException("Системний JNI-термінал недоступний.");
        }
        return terminal;
    }
}
