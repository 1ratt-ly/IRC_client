package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.CommandDispatcher.FormInput;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;

final class VerifyCommand extends NickServCommand {
    VerifyCommand(SessionController controller, FormInput input) {
        super(controller, input, Operation.VERIFY, "Ім’я акаунта: ", "Код з листа: ");
    }
}
