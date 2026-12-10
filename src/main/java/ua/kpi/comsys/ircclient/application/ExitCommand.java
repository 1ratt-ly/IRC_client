package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class ExitCommand implements Command {
    private final SessionController controller;

    ExitCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.close();
        return null;
    }


    @Override
    public boolean exits() {
        return true;
    }
}
