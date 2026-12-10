package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class LeaveCommand implements Command {
    private final SessionController controller;

    LeaveCommand(SessionController controller) {
        this.controller = controller;
    }


    @Override
    public String execute(List<String> arguments) {
        controller.leaveChannel().join();
        return null;
    }
}
