package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class HistoryCommand implements Command {
    private final SessionController controller;

    HistoryCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.requestHistory().join();
        return null;
    }
}
