package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class JoinCommand implements Command {
    private final SessionController controller;

    JoinCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.joinChannel(arguments.getFirst()).join();
        return null;
    }
}
