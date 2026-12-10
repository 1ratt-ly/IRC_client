package ua.kpi.comsys.ircclient.irc;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IrcNetworkRulesTest {
    @Test
    void usesDefaultAndAdvertisedCaseMappingsAndPrefixes() {
        IrcCodec codec = new IrcCodec();
        IrcNetworkRules rules = new IrcNetworkRules();

        assertTrue(rules.namesMatch("#Chat[\\^", "#chat{|~"));
        assertEquals(new IrcNetworkRules.ChannelMember("Nick", List.of('o', 'v')), rules.parseChannelMember("@+Nick"));

        rules.applyISupport(codec.parseRawLine(":server 005 nick CASEMAPPING=ascii PREFIX=(qaohv)~&@%+ :Supported"));
        assertFalse(rules.namesMatch("Nick[", "nick{"));
        assertFalse(rules.namesMatch("НІК", "нік"));
        assertEquals(new IrcNetworkRules.ChannelMember("Nick", List.of('q', 'h')), rules.parseChannelMember("~%Nick"));

        rules.applyISupport(codec.parseRawLine(":server 005 nick CASEMAPPING=rfc1459-strict -PREFIX :Supported"));
        assertTrue(rules.namesMatch("Nick[", "nick{"));
        assertFalse(rules.namesMatch("Nick^", "nick~"));
        assertEquals(new IrcNetworkRules.ChannelMember("Nick", List.of('v')), rules.parseChannelMember("+Nick"));
    }
}
