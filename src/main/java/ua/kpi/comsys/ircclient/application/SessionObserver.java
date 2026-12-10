package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.irc.IrcMessage;
import ua.kpi.comsys.ircclient.irc.IrcNetworkRules;

import java.util.List;
import java.util.Set;

public final class SessionObserver implements ClientObserver {
    private static final Set<String> JOIN_REFUSALS = Set.of(
            "403", "405", "437", "471", "473", "474", "475", "476", "477", "479", "489", "495");

    private long sessionId;
    private SessionState state = SessionState.DISCONNECTED;
    private String host;
    private int port;
    private String nickname;
    private String requestedNickname;
    private boolean nicknameRetryAllowed;
    private String channel;
    private String pendingJoin;
    private boolean partPending;
    private IrcNetworkRules networkRules = new IrcNetworkRules();
    private volatile SessionSnapshot snapshot = buildSnapshot();

    public SessionSnapshot snapshot() {
        return snapshot;
    }


    IrcNetworkRules networkRules() {
        return networkRules;
    }


    @Override
    public void onEvent(ClientEvent event) {
        switch (event) {
            case ClientEvent.Connecting connecting -> beginSession(connecting);
            case ClientEvent.NicknameRequested requested -> {
                requestedNickname = requested.nickname();
                nicknameRetryAllowed = false;
            }
            case ClientEvent.ChannelRequested requested -> {
                if (requested.joining()) {
                    pendingJoin = requested.channel();
                } else {
                    partPending = true;
                }
            }
            case ClientEvent.ServerMessage received -> applyServerMessage(received);
            case ClientEvent.Disconnected ignored -> clearSession();
            default -> {
                return;
            }
        }
        snapshot = buildSnapshot();
    }


    private void beginSession(ClientEvent.Connecting event) {
        sessionId = event.sessionId();
        host = event.host();
        port = event.port();
        requestedNickname = event.nickname();
        state = SessionState.CONNECTING;
    }


    private void applyServerMessage(ClientEvent.ServerMessage event) {
        IrcMessage message = event.message();
        switch (event.replyType()) {
            case WELCOME -> {
                if (state == SessionState.CONNECTING && !message.middleParams().isEmpty()) {
                    confirmNickname(message.middleParams().getFirst());
                    state = SessionState.CONNECTED_NO_CHANNEL;
                }
            }
            case NICKNAME_IN_USE -> {
                if (state == SessionState.CONNECTING) {
                    nicknameRetryAllowed = true;
                }
            }
            case ISUPPORT -> networkRules.applyISupport(message);
            case NICK -> {
                if (isOwnSender(message)) {
                    String newNickname = firstArgument(message);
                    if (newNickname != null && !newNickname.isEmpty()) {
                        confirmNickname(newNickname);
                    }
                }
            }
            case JOIN -> {
                String joinedChannel = firstArgument(message);
                if (state == SessionState.CONNECTED_NO_CHANNEL && isOwnSender(message)
                        && joinedChannel != null && !joinedChannel.isEmpty()) {
                    channel = joinedChannel;
                    pendingJoin = null;
                    state = SessionState.IN_CHANNEL;
                }
            }
            case PART -> {
                if (isOwnSender(message) && networkRules.namesMatch(channel, firstArgument(message))) {
                    clearChannel();
                }
            }
            case KICK -> {
                if (message.middleParams().size() >= 2 && networkRules.namesMatch(channel, firstArgument(message))
                        && networkRules.namesMatch(nickname, message.middleParams().get(1))) {
                    clearChannel();
                }
            }
            case NUMERIC_ERROR -> applyChannelError(message);
            default -> {
            }
        }
    }


    private void applyChannelError(IrcMessage message) {
        List<String> parameters = message.middleParams();
        String command = message.command();
        String target = parameters.size() >= 2 ? parameters.get(1) : null;
        boolean missingJoinTarget = target == null && JOIN_REFUSALS.contains(command);
        boolean namesJoin = "JOIN".equalsIgnoreCase(target) || ("FAIL".equalsIgnoreCase(command)
                && !parameters.isEmpty() && "JOIN".equalsIgnoreCase(parameters.getFirst()));
        if (pendingJoin != null && !"470".equals(command) && (networkRules.namesMatch(pendingJoin, target)
                || namesJoin || missingJoinTarget)) {
            pendingJoin = null;
        }

        if ((("403".equals(command) || "442".equals(command)) && networkRules.namesMatch(channel, target))
                || ("461".equals(command) && "PART".equalsIgnoreCase(target))) {
            partPending = false;
        }
    }


    private boolean isOwnSender(IrcMessage message) {
        return networkRules.namesMatch(nickname, networkRules.senderNickname(message.prefix()));
    }


    private String firstArgument(IrcMessage message) {
        return message.middleParams().isEmpty() ? message.trailingParam() : message.middleParams().getFirst();
    }


    private void confirmNickname(String confirmedNickname) {
        nickname = confirmedNickname;
        requestedNickname = confirmedNickname;
        nicknameRetryAllowed = false;
    }


    private void clearChannel() {
        state = SessionState.CONNECTED_NO_CHANNEL;
        channel = null;
        partPending = false;
    }


    private void clearSession() {
        clearChannel();
        state = SessionState.DISCONNECTED;
        host = null;
        port = 0;
        nickname = null;
        nicknameRetryAllowed = false;
        pendingJoin = null;
        networkRules = new IrcNetworkRules();
    }


    private SessionSnapshot buildSnapshot() {
        return new SessionSnapshot(sessionId, state, host, port, nickname, requestedNickname, nicknameRetryAllowed,
                channel, pendingJoin, partPending);
    }
}
