package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.irc.IrcMessage;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;
import ua.kpi.comsys.ircclient.irc.NickServClient.Outcome;

import ua.kpi.comsys.ircclient.storage.ReceivedMessage;

import java.io.IOException;
import java.util.List;

public sealed interface ClientEvent {
    long sessionId();

    record Connecting(long sessionId, String host, int port, String nickname) implements ClientEvent {
    }

    record NicknameRequested(long sessionId, String nickname) implements ClientEvent {
    }

    record ServerMessage(long sessionId, IrcMessage message, ReplyType replyType) implements ClientEvent {
    }

    record Disconnected(long sessionId, DisconnectReason reason, IOException cause) implements ClientEvent {
    }

    record ChannelRequested(long sessionId, String channel, boolean joining) implements ClientEvent {
    }

    record ChannelChanged(long sessionId, String channel, boolean joined) implements ClientEvent {
    }

    record NicknameChanged(long sessionId, String previousNickname, String nickname) implements ClientEvent {
    }

    record ChannelMessage(long sessionId, ReceivedMessage received) implements ClientEvent {
        public String channel() {
            return received.channelName();
        }


        public String sender() {
            return received.sender();
        }


        public String text() {
            return received.body();
        }
    }

    record HistoryResult(long sessionId, String channel, List<ReceivedMessage> messages, String warning)
            implements ClientEvent {
    }

    record MessageSent(long sessionId, String channel, String sender, String text) implements ClientEvent {
    }

    record ChannelInfoResult(long sessionId, ChannelInfoRequest.Result result) implements ClientEvent {
    }

    record NickProtectionWarning(long sessionId) implements ClientEvent {
    }

    record NickServResult(long sessionId, Outcome outcome) implements ClientEvent {
    }

    enum DisconnectReason {
        USER_EXIT("Сесію завершено."),
        TCP_FAILED("Не вдалося встановити TCP-з’єднання."),
        TLS_FAILED("Не вдалося встановити захищене TLS-з’єднання."),
        REGISTRATION_REFUSED("Сервер відхилив реєстрацію IRC."),
        REGISTRATION_TIMEOUT("Час очікування реєстрації IRC вичерпано."),
        SERVER_ERROR("Сервер завершив сесію через помилку."),
        READ_FAILED("Помилка читання з’єднання IRC."),
        WRITE_FAILED("Помилка запису в з’єднання IRC."),
        EOF("Сервер закрив з’єднання IRC.");

        private final String message;

        DisconnectReason(String message) {
            this.message = message;
        }


        public String message() {
            return message;
        }
    }
}
