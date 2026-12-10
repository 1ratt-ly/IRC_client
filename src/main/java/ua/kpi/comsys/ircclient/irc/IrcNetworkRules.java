package ua.kpi.comsys.ircclient.irc;

import java.util.ArrayList;
import java.util.List;

public final class IrcNetworkRules {
    private static final String DEFAULT_CASE_MAPPING = "rfc1459";
    private static final String DEFAULT_ROLE_MODES = "ov";
    private static final String DEFAULT_ROLE_PREFIXES = "@+";

    public record ChannelMember(String nickname, List<Character> roleModes) {
        public ChannelMember {
            roleModes = List.copyOf(roleModes);
        }
    }

    private String caseMapping = DEFAULT_CASE_MAPPING;
    private String roleModes = DEFAULT_ROLE_MODES;
    private String rolePrefixes = DEFAULT_ROLE_PREFIXES;

    public void applyISupport(IrcMessage message) {
        for (int index = 1; index < message.middleParams().size(); index++) {
            String token = message.middleParams().get(index);
            switch (token) {
                case "CASEMAPPING=ascii" -> caseMapping = "ascii";
                case "CASEMAPPING=rfc1459-strict", "CASEMAPPING=strict-rfc1459" -> caseMapping = "rfc1459-strict";
                case "CASEMAPPING=rfc1459", "-CASEMAPPING" -> caseMapping = DEFAULT_CASE_MAPPING;
                case "-PREFIX" -> {
                    roleModes = DEFAULT_ROLE_MODES;
                    rolePrefixes = DEFAULT_ROLE_PREFIXES;
                }
                default -> {
                    if (token.startsWith("PREFIX=")) {
                        setRolePrefixes(token.substring("PREFIX=".length()));
                    }
                }
            }
        }
    }


    public String normalizeName(String name) {
        StringBuilder normalized = new StringBuilder(name.length());
        for (int index = 0; index < name.length(); index++) {
            char character = name.charAt(index);
            if (character >= 'A' && character <= 'Z') {
                character = (char) (character + ('a' - 'A'));
            }
            if (!"ascii".equals(caseMapping)) {
                character = switch (character) {
                    case '[' -> '{';
                    case ']' -> '}';
                    case '\\' -> '|';
                    case '^' -> DEFAULT_CASE_MAPPING.equals(caseMapping) ? '~' : character;
                    default -> character;
                };
            }
            normalized.append(character);
        }
        return normalized.toString();
    }


    public boolean namesMatch(String first, String second) {
        return first != null && second != null && normalizeName(first).equals(normalizeName(second));
    }


    public String senderNickname(String prefix) {
        if (prefix == null) {
            return null;
        }
        int end = 0;
        while (end < prefix.length() && prefix.charAt(end) != '!' && prefix.charAt(end) != '@') {
            end++;
        }
        return end == 0 ? null : prefix.substring(0, end);
    }


    public ChannelMember parseChannelMember(String nameWithPrefixes) {
        List<Character> memberRoles = new ArrayList<>();
        int position = 0;
        while (position < nameWithPrefixes.length()) {
            int prefixIndex = rolePrefixes.indexOf(nameWithPrefixes.charAt(position));
            if (prefixIndex == -1) {
                break;
            }
            memberRoles.add(roleModes.charAt(prefixIndex));
            position++;
        }
        String nickname = senderNickname(nameWithPrefixes.substring(position));
        return new ChannelMember(nickname == null ? "" : nickname, memberRoles);
    }


    private void setRolePrefixes(String value) {
        if (value.isEmpty()) {
            roleModes = "";
            rolePrefixes = "";
            return;
        }
        int closingParenthesis = value.indexOf(')');
        if (!value.startsWith("(") || closingParenthesis < 1) {
            return;
        }

        String modes = value.substring(1, closingParenthesis);
        String prefixes = value.substring(closingParenthesis + 1);
        if (modes.length() == prefixes.length()) {
            roleModes = modes;
            rolePrefixes = prefixes;
        }
    }
}
