package ua.kpi.comsys.ircclient.irc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IrcCodecTest {
    private final IrcCodec codec = new IrcCodec();

    @Test
    void parsesAndEncodesUkrainianMessage() {
        String rawLine = ":nick!user@host PRIVMSG #channel :Привіт, світе!  ";
        IrcMessage message = codec.parseRawLine(rawLine);

        assertEquals(new IrcMessage("nick!user@host", "PRIVMSG", List.of("#channel"), "Привіт, світе!  "),
                message);
        assertArrayEquals((rawLine + "\r\n").getBytes(StandardCharsets.UTF_8), codec.encode(message));
    }


    @Test
    void preservesEmptyTrailingParameter() {
        IrcMessage emptyTrailing = codec.parseRawLine("TOPIC  #channel :");
        IrcMessage absentTrailing = codec.parseRawLine("TOPIC #channel");

        assertEquals("", emptyTrailing.trailingParam());
        assertNull(absentTrailing.trailingParam());
        assertArrayEquals("TOPIC #channel :\r\n".getBytes(StandardCharsets.UTF_8), codec.encode(emptyTrailing));
    }


    @Test
    void copiesMiddleParametersAndKeepsThemImmutable() {
        List<String> parameters = new ArrayList<>(List.of("#channel"));
        IrcMessage message = new IrcMessage(null, "JOIN", parameters, null);

        parameters.clear();

        assertEquals(List.of("#channel"), message.middleParams());
        assertThrows(UnsupportedOperationException.class, () -> message.middleParams().clear());
    }


    @Test
    void enforcesFrameLimitInUtf8BytesIncludingCrlf() {
        String trailingAtLimit = "і".repeat(252);
        String trailingOverLimit = trailingAtLimit + "a";
        IrcMessage atLimit = new IrcMessage(null, "PING", List.of(), trailingAtLimit);
        IrcMessage overLimit = new IrcMessage(null, "PING", List.of(), trailingOverLimit);

        assertEquals(512, codec.encode(atLimit).length);
        assertEquals(atLimit, codec.parseRawLine("PING :" + trailingAtLimit));
        assertThrows(IllegalArgumentException.class, () -> codec.encode(overLimit));
        assertThrows(IllegalArgumentException.class, () -> codec.parseRawLine("PING :" + trailingOverLimit));
    }


    @ParameterizedTest
    @ValueSource(chars = {'\r', '\n', '\0'})
    void rejectsControlCharactersInMessageFields(char controlCharacter) {
        String invalidValue = "name" + controlCharacter + "value";

        assertThrows(IllegalArgumentException.class, () -> codec.parseRawLine("NOTICE :" + invalidValue));
        assertThrows(IllegalArgumentException.class,
                () -> codec.encode(new IrcMessage(invalidValue, "PING", List.of(), null)));
        assertThrows(IllegalArgumentException.class,
                () -> codec.encode(new IrcMessage(null, invalidValue, List.of(), null)));
        assertThrows(IllegalArgumentException.class,
                () -> codec.encode(new IrcMessage(null, "JOIN", List.of(invalidValue), null)));
        assertThrows(IllegalArgumentException.class,
                () -> codec.encode(new IrcMessage(null, "NOTICE", List.of(), invalidValue)));
    }
}
