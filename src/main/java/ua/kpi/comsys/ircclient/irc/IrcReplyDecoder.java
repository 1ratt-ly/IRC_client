package ua.kpi.comsys.ircclient.irc;

import java.util.Locale;

public final class IrcReplyDecoder {
    public enum ReplyType {
        WELCOME,
        ISUPPORT,
        NO_TOPIC,
        TOPIC_REPLY,
        NAMES_REPLY,
        END_OF_NAMES,
        NICKNAME_IN_USE,
        NUMERIC_ERROR,
        ERROR,
        PING,
        PONG,
        JOIN,
        PART,
        KICK,
        NICK,
        QUIT,
        PRIVMSG,
        NOTICE,
        TOPIC,
        UNKNOWN
    }


    public ReplyType decode(IrcMessage message) {
        String command = message.command().toUpperCase(Locale.ROOT);
        return switch (command) {
            case "001" -> ReplyType.WELCOME;
            case "005" -> ReplyType.ISUPPORT;
            case "331" -> ReplyType.NO_TOPIC;
            case "332" -> ReplyType.TOPIC_REPLY;
            case "353" -> ReplyType.NAMES_REPLY;
            case "366" -> ReplyType.END_OF_NAMES;
            case "433" -> ReplyType.NICKNAME_IN_USE;
            case "ERROR" -> ReplyType.ERROR;
            case "PING" -> ReplyType.PING;
            case "PONG" -> ReplyType.PONG;
            case "JOIN" -> ReplyType.JOIN;
            case "PART" -> ReplyType.PART;
            case "KICK" -> ReplyType.KICK;
            case "NICK" -> ReplyType.NICK;
            case "QUIT" -> ReplyType.QUIT;
            case "PRIVMSG" -> ReplyType.PRIVMSG;
            case "NOTICE" -> ReplyType.NOTICE;
            case "TOPIC" -> ReplyType.TOPIC;
            default -> command.matches("[45][0-9]{2}") ? ReplyType.NUMERIC_ERROR : ReplyType.UNKNOWN;
        };
    }
}
