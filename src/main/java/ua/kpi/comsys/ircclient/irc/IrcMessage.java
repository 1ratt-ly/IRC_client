package ua.kpi.comsys.ircclient.irc;

import java.util.List;
import java.util.Objects;

public record IrcMessage(
        String prefix,
        String command,
        List<String> middleParams,
        String trailingParam
) {
    public IrcMessage {
        Objects.requireNonNull(command);
        middleParams = List.copyOf(middleParams);
    }
}
