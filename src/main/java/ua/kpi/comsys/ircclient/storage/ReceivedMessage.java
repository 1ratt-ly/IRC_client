package ua.kpi.comsys.ircclient.storage;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

public record ReceivedMessage(
        String host,
        int port,
        String channelKey,
        String channelName,
        Instant receivedAt,
        String sender,
        String body
) {
    public ReceivedMessage {
        host = canonicalHost(host);
        receivedAt = receivedAt.truncatedTo(ChronoUnit.MILLIS);
    }


    static String canonicalHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        return normalized.endsWith(".") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }
}
