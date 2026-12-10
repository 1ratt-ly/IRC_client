package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class CreateCommand implements Command {
    private final SessionController controller;

    CreateCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.joinChannel(arguments.getFirst()).join();
        return "Перший вхід за вільною назвою створює канал. Якщо канал існує, ви приєднаєтесь до нього."
                + " Ім’я може бути вже зайняте. Перший вхід не дає постійного володіння.";
    }
}
