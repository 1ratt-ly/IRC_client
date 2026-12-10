package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class InfoCommand implements Command {
    private final SessionController controller;

    InfoCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.requestChannelInfo().join();
        return null;
    }
}
