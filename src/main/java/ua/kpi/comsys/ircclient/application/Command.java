package ua.kpi.comsys.ircclient.application;

import java.util.List;

public interface Command {
    String execute(List<String> arguments);


    default boolean rememberInHistory() {
        return true;
    }


    default boolean exits() {
        return false;
    }
}
