package ua.kpi.comsys.ircclient.storage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;

public final class MessageHistoryStore {
    private static final int STATEMENT_TIMEOUT_SECONDS = 5;
    private static final String INSERT = """
            INSERT INTO received_message (host, port, channel_key, channel_name, received_at, sender, body)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT = """
            SELECT channel_name, received_at, sender, body
            FROM received_message
            WHERE host = ? AND port = ? AND channel_key = ?
            ORDER BY id DESC LIMIT 20
            """;

    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    private final ConnectionFactory connections;

    public MessageHistoryStore(Path configPath) {
        this(() -> DatabaseConfig.load(configPath).openConnection());
    }


    public MessageHistoryStore(Optional<DatabaseConfig> config) {
        this(() -> config.orElseThrow(() -> new DatabaseConfig.ConfigurationFailure("Конфігурація локальної MySQL недоступна."))
                .openConnection());
    }


    public MessageHistoryStore(ConnectionFactory connections) {
        this.connections = connections;
    }


    public void insert(ReceivedMessage message) throws SQLException {
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(INSERT)) {
            bindChannel(statement, message.host(), message.port(), message.channelKey());
            statement.setString(4, message.channelName());
            statement.setObject(5, LocalDateTime.ofInstant(message.receivedAt(), ZoneOffset.UTC));
            statement.setString(6, message.sender());
            statement.setString(7, message.body());
            statement.executeUpdate();
        }
    }


    public List<ReceivedMessage> readRecent(String host, int port, String channelKey) throws SQLException {
        List<ReceivedMessage> messages = new ArrayList<>();
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(SELECT)) {
            bindChannel(statement, ReceivedMessage.canonicalHost(host), port, channelKey);
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    LocalDateTime receivedAt = results.getObject("received_at", LocalDateTime.class);
                    messages.add(new ReceivedMessage(host, port, channelKey, results.getString("channel_name"),
                            receivedAt.toInstant(ZoneOffset.UTC), results.getString("sender"), results.getString("body")));
                }
            }
        }
        Collections.reverse(messages);
        return List.copyOf(messages);
    }


    public static String describeFailure(Throwable failure) {
        if (failure instanceof RejectedExecutionException) {
            return "Черга журналу переповнена або закрита.";
        }
        if (failure instanceof DatabaseConfig.ConfigurationFailure configuration) {
            return configuration.getMessage();
        }
        if (failure instanceof SQLException sql) {
            String state = sql.getSQLState() == null ? "" : sql.getSQLState();
            if (sql.getErrorCode() == 1045 || state.startsWith("28")) {
                return "MySQL відхилила вхід. Перевірте ім’я користувача та пароль.";
            }
            if (state.startsWith("42") || state.startsWith("3D")
                    || sql.getErrorCode() == 1044 || sql.getErrorCode() == 1049
                    || sql.getErrorCode() == 1142 || sql.getErrorCode() == 1143) {
                return "Перевірте схему журналу MySQL і права доступу до таблиці.";
            }
            if (state.startsWith("08") || sql instanceof SQLTimeoutException) {
                return "Сервер MySQL недоступний або не відповів вчасно.";
            }
        }
        return "Не вдалося виконати операцію з журналом MySQL.";
    }


    private void bindChannel(PreparedStatement statement, String host, int port, String channelKey)
            throws SQLException {
        statement.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
        statement.setString(1, host);
        statement.setInt(2, port);
        statement.setBytes(3, channelKey.getBytes(StandardCharsets.UTF_8));
    }
}
