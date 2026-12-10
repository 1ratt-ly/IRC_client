package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class NickCommand implements Command {
    private final SessionController controller;

    NickCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.setNickname(arguments.getFirst()).join();
        return null;
    }
}
