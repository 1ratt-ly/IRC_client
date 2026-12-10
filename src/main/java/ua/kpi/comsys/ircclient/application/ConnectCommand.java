package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.CommandDispatcher.FormInput;

import java.util.List;

final class ConnectCommand implements Command {
    private final SessionController controller;

    private final FormInput input;

    ConnectCommand(SessionController controller, FormInput input) {
        this.controller = controller;
        this.input = input;
    }


    @Override
    public String execute(List<String> arguments) {
        String port = arguments.get(1);
        if (!port.matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("Порт має бути числом від 1 до 65535.");
        }
        String host = arguments.getFirst();
        int portNumber = Integer.parseInt(port);
        controller.validateHostAndPort(host, portNumber);

        SessionSnapshot session = controller.snapshot();
        if (session.state() == SessionState.DISCONNECTED && session.requestedNickname() == null) {
            controller.setNickname(input.read("Введіть нік: ", false)).join();
        }
        controller.connect(host, portNumber).join();
        return null;
    }
}
