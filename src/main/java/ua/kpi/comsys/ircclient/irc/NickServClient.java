package ua.kpi.comsys.ircclient.irc;

import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class NickServClient {
    private static final String SERVICE_NICK = "NickServ";
    private static final String SERVICE_PREFIX = "NickServ!NickServ@services.libera.chat";
    private static final Set<String> DELIVERY_ERRORS = Set.of("401", "404", "407", "439", "440");

    public enum Operation {
        REGISTER, VERIFY, LOGIN
    }

    public enum Outcome {
        EMAIL_SENT, VERIFIED, IDENTIFIED, REFUSED, UNAVAILABLE, TIMEOUT
    }

    private final IrcCodec codec = new IrcCodec();
    private long requestId;
    private Operation pending;
    private String account;
    private boolean expired;

    public boolean allowsProfile(String host, int port) {
        return "irc.libera.chat".equalsIgnoreCase(host) && (port == 6697 || port == 7000);
    }


    public void requireAvailable() {
        if (expired) {
            throw new IllegalStateException("Ще очікується попередня відповідь NickServ. За потреби перепідключіться.");
        }
        if (pending != null) {
            throw new IllegalStateException("Дочекайтеся відповіді на попередню команду NickServ.");
        }
    }


    public IrcMessage begin(Operation operation, String identity, String secret, String nickname) {
        requireAvailable();
        validateField(identity);
        validateField(secret);
        if (operation == Operation.REGISTER && !identity.matches("[^@]+@[^@]+")) {
            throw new IllegalArgumentException("Вкажіть коректну адресу електронної пошти.");
        }

        String text = switch (operation) {
            case REGISTER -> "REGISTER " + secret + " " + identity;
            case VERIFY -> "VERIFY REGISTER " + identity + " " + secret;
            case LOGIN -> "IDENTIFY " + identity + " " + secret;
        };
        IrcMessage message = new IrcMessage(null, "PRIVMSG", List.of(SERVICE_NICK), text);
        codec.encode(message);
        requestId++;
        pending = operation;
        account = operation == Operation.REGISTER ? nickname : identity;
        return message;
    }


    public long requestId() {
        return requestId;
    }


    public boolean isPrivateServiceReply(IrcMessage message, IrcNetworkRules rules) {
        if ("900".equals(message.command()) || "901".equals(message.command())) {
            return true;
        }
        if (isDeliveryError(message)) {
            return true;
        }
        return isPrivateMessage(message)
                && rules.namesMatch(SERVICE_NICK, rules.senderNickname(message.prefix()));
    }


    public boolean isProtectionWarning(IrcMessage message, String nickname, IrcNetworkRules rules) {
        if (!"NOTICE".equalsIgnoreCase(message.command()) || !SERVICE_PREFIX.equalsIgnoreCase(message.prefix())
                || message.middleParams().size() != 1 || !rules.namesMatch(nickname, message.middleParams().getFirst())
                || message.trailingParam() == null) {
            return false;
        }
        String text = message.trailingParam().replaceAll("[\\x00-\\x1F\\x7F-\\x9F]", "").strip()
                .toLowerCase(Locale.ROOT);
        return text.startsWith("this nickname is registered.")
                || text.matches("you have [0-9]+ seconds? to identify to your nickname before it is changed\\.");
    }


    public Outcome accept(IrcMessage message, String nickname, IrcNetworkRules rules) {
        if (pending == null) {
            return null;
        }
        Outcome outcome = null;
        if (isDeliveryError(message) && rules.namesMatch(nickname, message.middleParams().getFirst())) {
            outcome = Outcome.UNAVAILABLE;
        } else if (isPrivateMessage(message) && SERVICE_PREFIX.equalsIgnoreCase(message.prefix())
                && !message.middleParams().isEmpty()
                && rules.namesMatch(nickname, message.middleParams().getFirst())
                && message.trailingParam() != null) {
            outcome = interpretReply(message.trailingParam(), rules);
        }
        if (outcome == null) {
            return null;
        }
        boolean wasExpired = expired;
        reset();
        return wasExpired ? null : outcome;
    }


    public Outcome expire(long id) {
        if (pending == null || expired || id != requestId) {
            return null;
        }
        expired = true;
        return Outcome.TIMEOUT;
    }


    public void reset() {
        pending = null;
        account = null;
        expired = false;
    }


    private Outcome interpretReply(String text, IrcNetworkRules rules) {
        String reply = rules.normalizeName(text.replaceAll("[\\x00-\\x1F\\x7F-\\x9F]", "").strip());
        String target = rules.normalizeName(account);
        if (pending == Operation.REGISTER && reply.startsWith("an email containing nickname activation instructions")) {
            return Outcome.EMAIL_SENT;
        }
        if (pending == Operation.VERIFY && reply.equals(target + " has now been verified.")) {
            return Outcome.VERIFIED;
        }
        if (pending == Operation.LOGIN && (reply.equals("you are now identified for " + target + ".")
                || reply.equals("you are now logged in as " + target + ".")
                || reply.equals("you are already logged in as " + target + "."))) {
            return Outcome.IDENTIFIED;
        }
        if (reply.startsWith("invalid password") || reply.startsWith("verification failed")
                || reply.startsWith("sending email failed") || reply.startsWith("invalid parameters")
                || reply.startsWith("there was an error setting your password")
                || reply.startsWith("you cannot ") || reply.startsWith("you are already logged in as ")
                || reply.contains(" has been frozen") || reply.contains(" is already registered")
                || reply.contains("not a registered nickname") || reply.contains("not registered")
                || reply.contains("not awaiting verification") || reply.contains("not a valid e-mail")
                || reply.contains("too busy to process your registration") || reply.contains("too many accounts")
                || reply.contains("password authentication is disabled") || reply.contains("maximum allowed:")) {
            return Outcome.REFUSED;
        }
        return null;
    }


    private boolean isPrivateMessage(IrcMessage message) {
        String command = message.command().toUpperCase(Locale.ROOT);
        return "NOTICE".equals(command) || "PRIVMSG".equals(command);
    }


    private boolean isDeliveryError(IrcMessage message) {
        return DELIVERY_ERRORS.contains(message.command()) && message.middleParams().size() >= 2
                && SERVICE_NICK.equalsIgnoreCase(message.middleParams().get(1));
    }


    private void validateField(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Заповніть усі поля форми NickServ.");
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isWhitespace(character) || Character.isSpaceChar(character) || Character.isISOControl(character)) {
                throw new IllegalArgumentException("Поля NickServ мають бути без пробілів або керівних символів.");
            }
        }
    }
}
