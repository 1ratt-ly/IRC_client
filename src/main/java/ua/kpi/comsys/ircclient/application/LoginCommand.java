package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.CommandDispatcher.FormInput;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;

final class LoginCommand extends NickServCommand {
    LoginCommand(SessionController controller, FormInput input) {
        super(controller, input, Operation.LOGIN, "Ім’я акаунта: ", "Пароль: ");
    }
}
