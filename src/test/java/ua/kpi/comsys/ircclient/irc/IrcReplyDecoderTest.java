package ua.kpi.comsys.ircclient.irc;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IrcReplyDecoderTest {
    private final IrcCodec codec = new IrcCodec();
    private final IrcReplyDecoder decoder = new IrcReplyDecoder();

    @ParameterizedTest
    @CsvSource({
            "001, WELCOME",
            "005, ISUPPORT",
            "331, NO_TOPIC",
            "332, TOPIC_REPLY",
            "353, NAMES_REPLY",
            "366, END_OF_NAMES",
            "433, NICKNAME_IN_USE",
            "403, NUMERIC_ERROR",
            "464, NUMERIC_ERROR",
            "473, NUMERIC_ERROR",
            "482, NUMERIC_ERROR",
            "ping, PING",
            "JOIN, JOIN",
            "PRIVMSG, PRIVMSG",
            "ERROR, ERROR",
            "777, UNKNOWN",
            "FUTURECOMMAND, UNKNOWN"
    })
    void recognizesReplyWithoutLosingTheOriginalCommand(String command, ReplyType expectedType) {
        IrcMessage message = codec.parseRawLine(":server " + command + " nick :text");

        assertEquals(command, message.command());
        assertEquals(expectedType, decoder.decode(message));
    }
}
