package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.ChannelInfoRequest.NamesStatus;
import ua.kpi.comsys.ircclient.application.ChannelInfoRequest.TopicStatus;
import ua.kpi.comsys.ircclient.irc.IrcMessage;
import ua.kpi.comsys.ircclient.irc.IrcNetworkRules;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class ChannelInfoTracker {
    private record MembershipChange(String previousNick, String nextNick) {
    }

    private static final class NamesCollection {
        private final boolean automatic;
        private final LinkedHashSet<String> entries = new LinkedHashSet<>();
        private final List<MembershipChange> changes = new ArrayList<>();
        private boolean namesStarted;
        private boolean abandoned;
        private long owner;

        private NamesCollection(boolean automatic) {
            this.automatic = automatic;
        }


        private List<String> nicknames(IrcNetworkRules rules) {
            Map<String, String> visible = new LinkedHashMap<>();
            for (String entry : entries) {
                String nick = rules.parseChannelMember(entry).nickname();
                if (!nick.isEmpty()) {
                    visible.putIfAbsent(rules.normalizeName(nick), nick);
                }
            }
            for (MembershipChange change : changes) {
                String previous = change.previousNick();
                String next = change.nextNick();
                if (previous != null && visible.remove(rules.normalizeName(previous)) == null) {
                    continue;
                }
                if (next != null) {
                    visible.put(rules.normalizeName(next), next);
                }
            }
            return List.copyOf(visible.values());
        }


        private void abandon() {
            abandoned = true;
            owner = 0;
            entries.clear();
            changes.clear();
        }
    }

    private static final class ChannelReplies {
        private final String channel;
        private final ArrayDeque<NamesCollection> names = new ArrayDeque<>();
        private long topicOwner;

        private ChannelReplies(String channel) {
            this.channel = channel;
        }
    }

    private final List<ChannelReplies> channels = new ArrayList<>();
    private long nextRequestId;
    private ChannelInfoRequest active;

    void joined(String channel, IrcNetworkRules rules) {
        repliesFor(channel, rules).names.addLast(new NamesCollection(true));
    }


    void left(String channel, IrcNetworkRules rules) {
        if (active != null) {
            detach(active.requestId, repliesFor(active.channel, rules));
            active = null;
        }
        for (NamesCollection names : repliesFor(channel, rules).names) {
            names.abandon();
        }
        discardIdleChannels();
    }


    void reset() {
        active = null;
        channels.clear();
    }


    long start(String channel, IrcNetworkRules rules, Consumer<IrcMessage> send) {
        if (active != null) {
            throw new IllegalStateException("Зачекайте на результат попереднього запиту /info.");
        }
        active = new ChannelInfoRequest(++nextRequestId, channel);
        ChannelReplies replies = repliesFor(channel, rules);

        if (replies.topicOwner != 0) {
            active.topicStatus = TopicStatus.UNAVAILABLE;
        } else {
            replies.topicOwner = active.requestId;
            send.accept(new IrcMessage(null, "TOPIC", List.of(channel), null));
        }

        NamesCollection names = replies.names.peekFirst();
        if (names == null) {
            names = new NamesCollection(false);
            names.owner = active.requestId;
            replies.names.addLast(names);
            send.accept(new IrcMessage(null, "NAMES", List.of(channel), null));
        } else if (names.automatic && !names.abandoned && replies.names.size() == 1) {
            names.owner = active.requestId;
        } else {
            active.namesStatus = NamesStatus.UNAVAILABLE;
        }
        return active.requestId;
    }


    ChannelInfoRequest.Result takeCompleted() {
        if (active == null || !active.isComplete()) {
            return null;
        }
        ChannelInfoRequest.Result result = active.result();
        active = null;
        discardIdleChannels();
        return result;
    }


    void expire(long requestId, IrcNetworkRules rules) {
        if (active == null || active.requestId != requestId) {
            return;
        }
        ChannelReplies replies = repliesFor(active.channel, rules);
        if (active.topicStatus == TopicStatus.WAITING) {
            active.topicStatus = TopicStatus.UNAVAILABLE;
        }
        if (active.namesStatus == NamesStatus.WAITING) {
            NamesCollection names = replies.names.getFirst();
            active.namesStatus = NamesStatus.PARTIAL;
            active.nicknames = names.nicknames(rules);
        }
        detach(requestId, replies);
    }


    void observe(IrcMessage message, ReplyType type, String currentChannel, boolean partPending,
                 IrcNetworkRules rules) {
        List<String> parameters = message.middleParams();
        switch (type) {
            case TOPIC_REPLY, NO_TOPIC -> {
                if (parameters.size() >= 2) {
                    TopicStatus status = type == ReplyType.NO_TOPIC ? TopicStatus.ABSENT : TopicStatus.SET;
                    ChannelReplies replies = findReplies(parameters.get(1), rules);
                    if (type == ReplyType.NO_TOPIC || !isAutomaticJoinTopic(replies)) {
                        finishTopic(replies, status, lastTextParameter(message, 2));
                    }
                }
            }
            case NAMES_REPLY -> {
                String names = lastTextParameter(message, 3);
                if (parameters.size() >= 3 && names != null) {
                    addNames(findReplies(parameters.get(2), rules), names);
                }
            }
            case END_OF_NAMES -> {
                if (parameters.size() >= 2) {
                    finishNames(findReplies(parameters.get(1), rules), NamesStatus.COMPLETE, rules);
                }
            }
            case NUMERIC_ERROR -> resolveRefusal(message, partPending, rules);
            case JOIN, PART, KICK, QUIT, NICK -> recordMembership(message, type, currentChannel, rules);
            default -> {
            }
        }
        if (type == ReplyType.TOPIC_REPLY || type == ReplyType.NO_TOPIC || type == ReplyType.END_OF_NAMES
                || type == ReplyType.NUMERIC_ERROR) {
            discardIdleChannels();
        }
    }


    private String lastTextParameter(IrcMessage message, int requiredMiddleCount) {
        if (message.trailingParam() != null) {
            return message.trailingParam();
        }
        List<String> parameters = message.middleParams();
        return parameters.size() > requiredMiddleCount ? parameters.getLast() : null;
    }


    private void recordMembership(IrcMessage message, ReplyType type, String channel, IrcNetworkRules rules) {
        ChannelReplies replies = findReplies(channel, rules);
        if (replies == null || replies.names.isEmpty() || replies.names.getFirst().abandoned) {
            return;
        }
        List<String> parameters = message.middleParams();
        String first = parameters.isEmpty() ? message.trailingParam() : parameters.getFirst();
        if (type != ReplyType.QUIT && type != ReplyType.NICK && !rules.namesMatch(channel, first)) {
            return;
        }
        String sender = rules.senderNickname(message.prefix());
        if (sender == null) {
            return;
        }
        MembershipChange change = switch (type) {
            case JOIN -> new MembershipChange(null, sender);
            case PART, QUIT -> new MembershipChange(sender, null);
            case KICK -> parameters.size() >= 2 ? new MembershipChange(parameters.get(1), null) : null;
            case NICK -> first == null || first.isEmpty() ? null : new MembershipChange(sender, first);
            default -> null;
        };
        if (change != null) {
            replies.names.getFirst().changes.add(change);
        }
    }


    private void resolveRefusal(IrcMessage message, boolean partPending, IrcNetworkRules rules) {
        if (message.middleParams().size() < 2) {
            return;
        }
        String target = message.middleParams().get(1);
        if ("461".equals(message.command()) || "421".equals(message.command())) {
            if ("TOPIC".equalsIgnoreCase(target)) {
                finishTopic(uniqueWaitingChannel(true), TopicStatus.UNAVAILABLE, null);
            } else if ("NAMES".equalsIgnoreCase(target)) {
                finishNames(uniqueWaitingChannel(false), NamesStatus.UNAVAILABLE, rules);
            }
        } else if (!partPending && List.of("403", "442", "482").contains(message.command())) {
            ChannelReplies waiting = findReplies(target, rules);
            if (waiting == null) {
                return;
            }
            boolean waitsForTopic = waiting.topicOwner != 0;
            boolean waitsForNames = !waiting.names.isEmpty();
            if (waitsForTopic && (!waitsForNames || !"403".equals(message.command()))) {
                finishTopic(waiting, TopicStatus.UNAVAILABLE, null);
            } else if (waitsForNames && !waitsForTopic) {
                finishNames(waiting, NamesStatus.UNAVAILABLE, rules);
            }
        }
    }


    private ChannelReplies uniqueWaitingChannel(boolean topic) {
        ChannelReplies waiting = null;
        for (ChannelReplies replies : channels) {
            boolean hasReply = topic ? replies.topicOwner != 0 : !replies.names.isEmpty();
            if (hasReply) {
                if (waiting != null || (!topic && replies.names.size() > 1)) {
                    return null;
                }
                waiting = replies;
            }
        }
        return waiting;
    }


    private void finishTopic(ChannelReplies replies, TopicStatus status, String topic) {
        if (replies == null || replies.topicOwner == 0) {
            return;
        }
        if (active != null && active.requestId == replies.topicOwner) {
            if (status == TopicStatus.SET && topic == null) {
                status = TopicStatus.UNAVAILABLE;
            }
            active.topicStatus = status;
            active.topic = status == TopicStatus.SET ? topic : null;
        }
        replies.topicOwner = 0;
    }


    private void finishNames(ChannelReplies replies, NamesStatus status, IrcNetworkRules rules) {
        if (replies == null || replies.names.isEmpty()) {
            return;
        }
        NamesCollection names = replies.names.removeFirst();
        if (active != null && active.requestId == names.owner) {
            active.nicknames = names.nicknames(rules);
            active.namesStatus = status == NamesStatus.UNAVAILABLE && !active.nicknames.isEmpty()
                    ? NamesStatus.PARTIAL : status;
        }
    }


    private boolean isAutomaticJoinTopic(ChannelReplies replies) {
        NamesCollection names = replies == null ? null : replies.names.peekFirst();
        return names != null && names.automatic && !names.namesStarted;
    }


    private void addNames(ChannelReplies replies, String line) {
        if (replies == null || replies.names.isEmpty() || replies.names.getFirst().abandoned) {
            return;
        }
        replies.names.getFirst().namesStarted = true;
        for (String entry : line.split(" +")) {
            if (!entry.isEmpty()) {
                replies.names.getFirst().entries.add(entry);
            }
        }
    }


    private void detach(long requestId, ChannelReplies replies) {
        if (replies.topicOwner == requestId) {
            replies.topicOwner = -1;
        }
        NamesCollection names = replies.names.peekFirst();
        if (names != null && names.owner == requestId) {
            names.abandon();
        }
    }


    private void discardIdleChannels() {
        channels.removeIf(replies -> replies.topicOwner == 0 && replies.names.isEmpty());
    }


    private ChannelReplies findReplies(String channel, IrcNetworkRules rules) {
        for (ChannelReplies replies : channels) {
            if (rules.namesMatch(replies.channel, channel)) {
                return replies;
            }
        }
        return null;
    }


    private ChannelReplies repliesFor(String channel, IrcNetworkRules rules) {
        ChannelReplies replies = findReplies(channel, rules);
        if (replies == null) {
            replies = new ChannelReplies(channel);
            channels.add(replies);
        }
        return replies;
    }
}
