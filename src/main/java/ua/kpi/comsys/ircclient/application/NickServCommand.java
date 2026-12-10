package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.CommandDispatcher.FormInput;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;

import java.util.List;

abstract class NickServCommand implements Command {
    private final SessionController controller;
    private final FormInput input;
    private final Operation operation;
    private final String identityPrompt;
    private final String secretPrompt;

    NickServCommand(SessionController controller, FormInput input, Operation operation,
                    String identityPrompt, String secretPrompt) {
        this.controller = controller;
        this.input = input;
        this.operation = operation;
        this.identityPrompt = identityPrompt;
        this.secretPrompt = secretPrompt;
    }


    @Override
    public final String execute(List<String> arguments) {
        long sessionId = controller.prepareNickServ().join();
        String identity = input.read(identityPrompt, false);
        String secret = input.read(secretPrompt, true);
        controller.sendNickServ(sessionId, operation, identity, secret).join();
        return null;
    }


    @Override
    public final boolean rememberInHistory() {
        return false;
    }
}
