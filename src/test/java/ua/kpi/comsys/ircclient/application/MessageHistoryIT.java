package ua.kpi.comsys.ircclient.application;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.irc.IrcNetworkRules;
import ua.kpi.comsys.ircclient.storage.DatabaseConfig;
import ua.kpi.comsys.ircclient.storage.HistoryObserver;
import ua.kpi.comsys.ircclient.storage.HistoryWorker;
import ua.kpi.comsys.ircclient.storage.MessageHistoryStore;
import ua.kpi.comsys.ircclient.storage.ReceivedMessage;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

class MessageHistoryIT {
    private static final Instant FIXED_TIME = Instant.parse("2026-07-01T12:34:56.123987Z");

    private final String prefix = "#it-" + UUID.randomUUID().toString().substring(0, 12);
    private final IrcNetworkRules rules = new IrcNetworkRules();
    private MessageHistoryStore store;
    private String url;
    private Properties credentials;

    @BeforeEach
    void openDedicatedTestSchema() throws SQLException {
        url = System.getenv("IRC_MYSQL_IT_URL");
        String user = System.getenv("IRC_MYSQL_IT_USER");
        String password = System.getenv("IRC_MYSQL_IT_PASSWORD");
        if (url == null || !url.endsWith("/irc_client_it") || user == null || password == null) {
            throw new IllegalStateException("Для mysql-it вкажіть окрему схему irc_client_it і тестовий обліковий запис.");
        }
        DatabaseConfig config = new DatabaseConfig(url, user, password);
        credentials = new Properties();
        credentials.setProperty("user", user);
        credentials.setProperty("password", password);
        credentials.setProperty("connectTimeout", "3000");
        credentials.setProperty("socketTimeout", "5000");
        try (Connection connection = connect()) {
            assertTrue(connection.getMetaData().getDatabaseProductVersion().startsWith("8.4."));
        }
        store = new MessageHistoryStore(Optional.of(config));
    }


    @AfterEach
    void removeOnlyThisTestsRows() throws SQLException {
        if (store == null) {
            return;
        }
        try (Connection connection = connect();
             var statement = connection.prepareStatement("DELETE FROM received_message WHERE channel_key LIKE ?")) {
            statement.setQueryTimeout(5);
            statement.setBytes(1, (prefix + "%").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            statement.executeUpdate();
        }
    }


    @Test
    void keepsLastTwentyInOrderAcrossConnectionsAndTimeZones() throws Exception {
        String channel = prefix + "[Room]";
        String key = rules.normalizeName(channel);
        assertTrue(store.readRecent("irc.example.test", 6697, key).isEmpty());
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            store.insert(message("IRC.EXAMPLE.TEST.", 6697, channel, "Рядок 1"));
            assertEquals(List.of("Рядок 1"), bodies(store.readRecent("irc.example.test", 6697, key)));

            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Kyiv"));
            for (int index = 2; index <= 25; index++) {
                store.insert(message("irc.example.test", 6697, channel, "Рядок " + index));
            }
            store.insert(message("other.example.test", 6697, channel, "інший хост"));
            store.insert(message("irc.example.test", 7000, channel, "інший порт"));
            store.insert(message("irc.example.test", 6697, prefix + "-elsewhere", "інший канал"));

            var last = store.readRecent("irc.example.test", 6697, rules.normalizeName(prefix + "{rOOM}"));
            assertEquals(IntStream.rangeClosed(6, 25).mapToObj(index -> "Рядок " + index).toList(), bodies(last));
            assertEquals(Instant.parse("2026-07-01T12:34:56.123Z"), last.getFirst().receivedAt());
            assertRawDateTime(key);

            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            assertEquals(last, store.readRecent("irc.example.test", 6697, key));
        } finally {
            TimeZone.setDefault(original);
        }
    }


    @Test
    void savesOnlyIncomingChannelMessagesAndReadsThemAfterClientRestart() throws Exception {
        String channel = prefix + "-chat";
        var warnings = new CopyOnWriteArrayList<String>();
        try (LocalTlsServer server = new LocalTlsServer()) {
            try (HistoryWorker worker = new HistoryWorker(store);
                 HistorySessionTest.Peer peer = new HistorySessionTest.Peer(worker, server)) {
                peer.session.addObserver(new HistoryObserver(worker, warnings::add, warnings::add));
                peer.join(channel);
                peer.commands.dispatch("own-outgoing-marker");
                assertEquals("PRIVMSG " + channel + " :own-outgoing-marker", peer.reader.readFrame());
                assertFalse(peer.commands.dispatch("/login account inline-secret-marker").addToHistory());
                peer.send(":ME!user@host PRIVMSG " + channel + " :own-echo-marker",
                        ":NickServ!NickServ@services.libera.chat NOTICE me :private-marker",
                        ":server 401 me NickServ :private-error-marker",
                        ":other!user@host PRIVMSG me :secret-marker",
                        ":other!user@host PRIVMSG " + channel + " :Видимий рядок");
                peer.await(ClientEvent.ChannelMessage.class);
                assertHistory(peer);
            }

            try (HistoryWorker restartedWorker = new HistoryWorker(store);
                 HistorySessionTest.Peer restartedPeer = new HistorySessionTest.Peer(restartedWorker, server)) {
                restartedPeer.join(channel);
                assertHistory(restartedPeer);
            }
        }
        assertEquals(1, storedRows(rules.normalizeName(channel)));
        assertTrue(warnings.isEmpty());
    }


    private void assertHistory(HistorySessionTest.Peer peer) throws InterruptedException {
        assertTrue(peer.commands.dispatch("/history").addToHistory());
        var history = peer.await(ClientEvent.HistoryResult.class);
        assertEquals(List.of("Видимий рядок"), bodies(history.messages()));
        assertNull(history.warning());
    }


    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, credentials);
    }


    private ReceivedMessage message(String host, int port, String name, String body) {
        return new ReceivedMessage(host, port, rules.normalizeName(name), name, FIXED_TIME, "Учасник", body);
    }


    private List<String> bodies(List<ReceivedMessage> messages) {
        return messages.stream().map(ReceivedMessage::body).toList();
    }


    private int storedRows(String key) throws SQLException {
        try (Connection connection = connect();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM received_message WHERE channel_key = ?")) {
            statement.setQueryTimeout(5);
            statement.setBytes(1, key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }


    private void assertRawDateTime(String key) throws SQLException {
        String query = """
                SELECT DISTINCT DATE_FORMAT(received_at, '%Y-%m-%d %H:%i:%s.%f')
                FROM received_message WHERE host = 'irc.example.test' AND port = 6697 AND channel_key = ?
                """;
        try (Connection connection = connect(); var statement = connection.prepareStatement(query)) {
            statement.setQueryTimeout(5);
            statement.setBytes(1, key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("2026-07-01 12:34:56.123000", rows.getString(1));
                assertFalse(rows.next());
            }
        }
    }
}
