package ua.kpi.comsys.ircclient.application;

import java.util.List;

public final class ChannelInfoRequest {
    public enum TopicStatus {
        WAITING, SET, ABSENT, UNAVAILABLE
    }

    public enum NamesStatus {
        WAITING, COMPLETE, PARTIAL, UNAVAILABLE
    }

    public record Result(long requestId, String channel, TopicStatus topicStatus, String topic,
                         NamesStatus namesStatus, List<String> nicknames) {
        public Result {
            nicknames = List.copyOf(nicknames);
        }
    }

    final long requestId;
    final String channel;
    TopicStatus topicStatus = TopicStatus.WAITING;
    String topic;
    NamesStatus namesStatus = NamesStatus.WAITING;
    List<String> nicknames = List.of();

    ChannelInfoRequest(long requestId, String channel) {
        this.requestId = requestId;
        this.channel = channel;
    }


    boolean isComplete() {
        return topicStatus != TopicStatus.WAITING && namesStatus != NamesStatus.WAITING;
    }


    Result result() {
        return new Result(requestId, channel, topicStatus, topic, namesStatus, nicknames);
    }
}
