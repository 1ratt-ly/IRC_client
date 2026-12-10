package ua.kpi.comsys.ircclient.application;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionException;

public final class CommandDispatcher {
    @FunctionalInterface
    public interface FormInput {
        String read(String prompt, boolean masked);
    }

    public record Result(boolean addToHistory, boolean exitRequested, String output) {
    }

    private record RegisteredCommand(Command command, int argumentCount, String syntax) {
    }

    private final SessionController controller;
    private final Map<String, RegisteredCommand> commands;

    public CommandDispatcher(SessionController controller) {
        this(controller, (prompt, masked) -> {
            throw new IllegalStateException("Введення даних доступне в інтерактивній консолі.");
        });
    }


    public CommandDispatcher(SessionController controller, FormInput input) {
        this.controller = controller;
        commands = Map.ofEntries(
                Map.entry("/help", new RegisteredCommand(new HelpCommand(), 0, "/help")),
                Map.entry("/connect", new RegisteredCommand(new ConnectCommand(controller, input), 2, "/connect <хост> <порт>")),
                Map.entry("/nick", new RegisteredCommand(new NickCommand(controller), 1, "/nick <нік>")),
                Map.entry("/create", new RegisteredCommand(new CreateCommand(controller), 1, "/create <канал>")),
                Map.entry("/join", new RegisteredCommand(new JoinCommand(controller), 1, "/join <канал>")),
                Map.entry("/leave", new RegisteredCommand(new LeaveCommand(controller), 0, "/leave")),
                Map.entry("/exit", new RegisteredCommand(new ExitCommand(controller), 0, "/exit")),
                Map.entry("/history", new RegisteredCommand(new HistoryCommand(controller), 0, "/history")),
                Map.entry("/info", new RegisteredCommand(new InfoCommand(controller), 0, "/info")),
                Map.entry("/register", new RegisteredCommand(new RegisterCommand(controller, input), 0, "/register")),
                Map.entry("/verify", new RegisteredCommand(new VerifyCommand(controller, input), 0, "/verify")),
                Map.entry("/login", new RegisteredCommand(new LoginCommand(controller, input), 0, "/login"))
        );
    }


    public List<String> commandNames() {
        return commands.keySet().stream().sorted().toList();
    }


    public Result dispatch(String line) {
        if (line.isBlank()) {
            return new Result(false, false, null);
        }
        try {
            String trimmed = line.strip();
            if (!trimmed.startsWith("/")) {
                controller.sendChannelText(line).join();
                return new Result(false, false, null);
            }
            return executeCommand(trimmed);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return reject(exception.getMessage());
        } catch (CompletionException exception) {
            if (exception.getCause() instanceof IllegalArgumentException
                    || exception.getCause() instanceof IllegalStateException) {
                return reject(exception.getCause().getMessage());
            }
            return reject("Не вдалося виконати дію IRC.");
        }
    }


    private Result executeCommand(String line) {
        String[] parts = line.split("(?U)\\s+");
        RegisteredCommand registered = commands.get(parts[0].toLowerCase(Locale.ROOT));
        if (registered == null) {
            return reject("Невідома команда. Для довідки введіть /help.");
        }
        if (parts.length != registered.argumentCount() + 1) {
            return reject("Синтаксис команди: " + registered.syntax());
        }

        List<String> arguments = Arrays.asList(parts).subList(1, parts.length);
        Command command = registered.command();
        String output = command.execute(arguments);
        return new Result(command.rememberInHistory(), command.exits(), output);
    }


    private Result reject(String output) {
        return new Result(false, false, output);
    }
}
