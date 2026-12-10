package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.CommandDispatcher.FormInput;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;

final class RegisterCommand extends NickServCommand {
    RegisterCommand(SessionController controller, FormInput input) {
        super(controller, input, Operation.REGISTER, "Електронна пошта: ", "Пароль: ");
    }
}
