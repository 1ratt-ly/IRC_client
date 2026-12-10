package ua.kpi.comsys.ircclient.irc;

import org.junit.jupiter.api.Test;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;
import ua.kpi.comsys.ircclient.irc.NickServClient.Outcome;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NickServClientTest {
    private final IrcCodec codec = new IrcCodec();
    private final IrcNetworkRules rules = new IrcNetworkRules();
    private final NickServClient client = new NickServClient();

    @Test
    void buildsExactFramesAndWaitsForAuthenticatedServiceReplies() {
        assertTrue(client.allowsProfile("IRC.Libera.Chat", 6697));
        assertTrue(client.allowsProfile("irc.libera.chat", 7000));
        assertFalse(client.allowsProfile("irc.libera.chat", 6667));
        assertFalse(client.allowsProfile("irc.libera.chat.example", 6697));

        assertFrame("PRIVMSG NickServ :REGISTER password-marker user@example.test\r\n",
                client.begin(Operation.REGISTER, "user@example.test", "password-marker", "tester"));
        assertThrows(IllegalStateException.class, client::requireAvailable);
        assertNull(reply("NickServ!user@elsewhere", "An email containing nickname activation instructions"));
        assertEquals(Outcome.EMAIL_SENT, reply("NickServ!NickServ@services.libera.chat",
                "An email containing nickname activation instructions has been sent to user@example.test."));

        assertFrame("PRIVMSG NickServ :VERIFY REGISTER tester code-marker\r\n",
                client.begin(Operation.VERIFY, "tester", "code-marker", "tester"));
        assertEquals(Outcome.VERIFIED, reply("NickServ!NickServ@services.libera.chat", "\002tester\002 has now been verified."));

        assertFrame("PRIVMSG NickServ :IDENTIFY tester password-marker\r\n",
                client.begin(Operation.LOGIN, "tester", "password-marker", "tester"));
        assertNull(reply("NickServ!NickServ@services.libera.chat", "You are now identified for someone."));
        assertEquals(Outcome.IDENTIFIED, reply("NickServ!NickServ@services.libera.chat", "You are now identified for tester."));
    }


    @Test
    void reportsRefusalUnavailabilityAndTimeoutWithoutReusingLateResults() {
        assertThrows(IllegalArgumentException.class,
                () -> client.begin(Operation.LOGIN, "tester", "secret\r\nmarker", "tester"));
        client.begin(Operation.LOGIN, "tester", "password-marker", "tester");
        assertEquals(Outcome.REFUSED, reply("NickServ!NickServ@services.libera.chat", "Invalid password for tester."));

        client.begin(Operation.LOGIN, "tester", "password-marker", "tester");
        IrcMessage unavailable = codec.parseRawLine(":server 401 tester NickServ :unavailable-marker");
        assertTrue(client.isPrivateServiceReply(unavailable, rules));
        assertEquals(Outcome.UNAVAILABLE, client.accept(unavailable, "tester", rules));

        client.begin(Operation.LOGIN, "tester", "password-marker", "tester");
        assertNull(client.expire(client.requestId() - 1));
        assertEquals(Outcome.TIMEOUT, client.expire(client.requestId()));
        assertThrows(IllegalStateException.class, client::requireAvailable);
        assertNull(reply("NickServ!NickServ@services.libera.chat", "You are now identified for tester."));
        client.begin(Operation.LOGIN, "tester", "password-marker", "tester");
    }


    @Test
    void recognizesProtectionNoticeWithoutLoginOnlyForTheCurrentNickFromTheService() {
        String notice = " NOTICE TESTER :You have 30 seconds to identify to your nickname before it is changed.";
        assertTrue(client.isProtectionWarning(
                codec.parseRawLine(":NickServ!NickServ@services.libera.chat" + notice), "tester", rules));
        assertFalse(client.isProtectionWarning(
                codec.parseRawLine(":NickServ!user@elsewhere" + notice), "tester", rules));
        assertFalse(client.isProtectionWarning(
                codec.parseRawLine(":NickServ!NickServ@services.libera.chat" + notice), "someone", rules));
        assertTrue(client.isProtectionWarning(codec.parseRawLine(
                ":NickServ!NickServ@services.libera.chat NOTICE tester :This nickname is registered. Please choose a different nickname."),
                "tester", rules));
    }


    private Outcome reply(String prefix, String body) {
        return client.accept(codec.parseRawLine(":" + prefix + " NOTICE tester :" + body), "tester", rules);
    }


    private void assertFrame(String expected, IrcMessage message) {
        assertArrayEquals(expected.getBytes(UTF_8), codec.encode(message));
    }
}
