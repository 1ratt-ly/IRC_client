package ua.kpi.comsys.ircclient.application;

import ua.kpi.comsys.ircclient.application.ClientEvent.DisconnectReason;
import ua.kpi.comsys.ircclient.irc.IrcCodec;
import ua.kpi.comsys.ircclient.irc.IrcConnection;
import ua.kpi.comsys.ircclient.irc.IrcMessage;
import ua.kpi.comsys.ircclient.irc.IrcNetworkRules;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder;
import ua.kpi.comsys.ircclient.irc.IrcReplyDecoder.ReplyType;
import ua.kpi.comsys.ircclient.irc.NickServClient;
import ua.kpi.comsys.ircclient.irc.NickServClient.Operation;
import ua.kpi.comsys.ircclient.irc.NickServClient.Outcome;

import javax.net.ssl.SSLSocketFactory;
import ua.kpi.comsys.ircclient.storage.HistoryWorker;
import ua.kpi.comsys.ircclient.storage.MessageHistoryStore;
import ua.kpi.comsys.ircclient.storage.ReceivedMessage;

import java.io.IOException;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class SessionController implements IrcConnection.Listener, AutoCloseable {
    private static final Duration REGISTRATION_TIMEOUT = Duration.ofSeconds(60);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final SSLSocketFactory socketFactory;
    private final Duration requestTimeout;
    private final Duration registrationTimeout;
    private final HistoryWorker history;
    private long channelMembership;
    private final ChannelInfoTracker channelInfo = new ChannelInfoTracker();
    private final NickServClient nickServ = new NickServClient();
    private boolean nickProtectionReported;
    private final ScheduledThreadPoolExecutor sessionLoop;
    private final EventPublisher events = new EventPublisher();
    private final SessionObserver sessionObserver = new SessionObserver();
    private final IrcCodec codec = new IrcCodec();
    private final IrcReplyDecoder decoder = new IrcReplyDecoder();
    private final AtomicBoolean closeRequested = new AtomicBoolean();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private volatile Thread sessionThread;
    private long nextSessionId;
    private IrcConnection activeConnection;
    private ScheduledFuture<?> registrationDeadline;
    private ScheduledFuture<?> infoDeadline;
    private ScheduledFuture<?> nickServDeadline;
    private long securedSessionId;

    public SessionController() {
        this((SSLSocketFactory) SSLSocketFactory.getDefault());
    }


    public SessionController(HistoryWorker history) {
        this((SSLSocketFactory) SSLSocketFactory.getDefault(), REQUEST_TIMEOUT, history);
    }


    SessionController(SSLSocketFactory socketFactory) {
        this(socketFactory, REQUEST_TIMEOUT);
    }


    SessionController(SSLSocketFactory socketFactory, Duration requestTimeout) {
        this(socketFactory, requestTimeout, null);
    }


    SessionController(SSLSocketFactory socketFactory, Duration requestTimeout, HistoryWorker history) {
        this(socketFactory, requestTimeout, history, REGISTRATION_TIMEOUT);
    }


    SessionController(SSLSocketFactory socketFactory, Duration requestTimeout, HistoryWorker history,
                      Duration registrationTimeout) {
        this.socketFactory = socketFactory;
        this.registrationTimeout = registrationTimeout;
        this.history = history;
        this.requestTimeout = requestTimeout;
        sessionLoop = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = Thread.ofPlatform().daemon().name("irc-session").unstarted(task);
            sessionThread = thread;
            return thread;
        });
        sessionLoop.setRemoveOnCancelPolicy(true);
        sessionLoop.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }


    public SessionSnapshot snapshot() {
        return sessionObserver.snapshot();
    }


    public void addObserver(ClientObserver observer) {
        events.addObserver(observer);
    }


    public void removeObserver(ClientObserver observer) {
        events.removeObserver(observer);
    }


    public CompletableFuture<Void> setNickname(String nickname) {
        validateToken(nickname, "Нік має бути непорожнім і без пробілів або керівних символів.");
        IrcMessage nick = createNicknameMessage(nickname);
        codec.encode(nick);
        codec.encode(createUserMessage(nickname));
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() == SessionState.CONNECTING && !current.nicknameRetryAllowed()) {
                throw new IllegalStateException("Дочекайтеся відповіді сервера на реєстрацію.");
            }
            if (activeConnection != null) {
                activeConnection.send(nick);
                if (current.state() == SessionState.CONNECTING) {
                    restartRegistrationDeadline(current.sessionId());
                }
            }
            if (current.state() == SessionState.DISCONNECTED || current.state() == SessionState.CONNECTING) {
                publishEvent(new ClientEvent.NicknameRequested(current.sessionId(), nickname));
            }
            return null;
        });
    }


    public CompletableFuture<Long> connect(String host, int port) {
        validateHostAndPort(host, port);
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() != SessionState.DISCONNECTED) {
                throw new IllegalStateException("Поточне з’єднання вже відкрите або встановлюється.");
            }
            String nickname = current.requestedNickname();
            if (nickname == null) {
                throw new IllegalStateException("Спочатку оберіть нік.");
            }

            long sessionId = ++nextSessionId;
            activeConnection = new IrcConnection(sessionId, socketFactory, sessionLoop, this);
            publishEvent(new ClientEvent.Connecting(sessionId, host, port, nickname));
            activeConnection.start(host, port, List.of(createNicknameMessage(nickname), createUserMessage(nickname)));
            return sessionId;
        });
    }


    public CompletableFuture<Void> joinChannel(String channel) {
        validateChannelName(channel);
        IrcMessage join = new IrcMessage(null, "JOIN", List.of(channel), null);
        codec.encode(join);
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() == SessionState.IN_CHANNEL) {
                throw new IllegalStateException("Спочатку виконайте /leave і дочекайтеся підтвердження виходу.");
            }
            if (current.state() != SessionState.CONNECTED_NO_CHANNEL) {
                throw new IllegalStateException("Спочатку підключіться до сервера і дочекайтеся реєстрації.");
            }
            if (current.pendingJoin() != null) {
                throw new IllegalStateException("Дочекайтеся відповіді сервера на попередній запит входу.");
            }

            activeConnection.send(join);
            publishEvent(new ClientEvent.ChannelRequested(current.sessionId(), channel, true));
            return null;
        });
    }


    public CompletableFuture<Void> leaveChannel() {
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() != SessionState.IN_CHANNEL) {
                throw new IllegalStateException("Ви ще не в каналі. Для входу введіть /join <канал>.");
            }
            if (current.partPending()) {
                throw new IllegalStateException("Дочекайтеся підтвердження виходу з каналу.");
            }

            IrcMessage part = new IrcMessage(null, "PART", List.of(current.channel()), null);
            activeConnection.send(part);
            publishEvent(new ClientEvent.ChannelRequested(current.sessionId(), current.channel(), false));
            return null;
        });
    }


    public CompletableFuture<Void> sendChannelText(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Повідомлення має містити текст.");
        }
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() != SessionState.IN_CHANNEL) {
                throw new IllegalStateException("Щоб надіслати повідомлення, увійдіть через /join <канал>.");
            }
            if (current.partPending()) {
                throw new IllegalStateException("Дочекайтеся підтвердження виходу з каналу.");
            }

            IrcMessage message = new IrcMessage(null, "PRIVMSG", List.of(current.channel()), text);
            activeConnection.send(message).thenRun(() -> post(() -> {
                if (isCurrentSession(current.sessionId())) {
                    publishEvent(new ClientEvent.MessageSent(
                            current.sessionId(), current.channel(), current.nickname(), text));
                }
            }));
            return null;
        });
    }


    public CompletableFuture<Long> requestChannelInfo() {
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() != SessionState.IN_CHANNEL || current.partPending()) {
                throw new IllegalStateException("Команда /info доступна в активному каналі.");
            }

            long requestId = channelInfo.start(current.channel(), sessionObserver.networkRules(), activeConnection::send);
            infoDeadline = sessionLoop.schedule(() -> {
                if (isCurrentSession(current.sessionId())) {
                    channelInfo.expire(requestId, sessionObserver.networkRules());
                    publishCompletedInfo(current.sessionId());
                }
            }, requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            publishCompletedInfo(current.sessionId());
            return requestId;
        });
    }


    CompletableFuture<Long> prepareNickServ() {
        return submit(() -> {
            SessionSnapshot current = snapshot();
            requireNickServProfile(current);
            nickServ.requireAvailable();
            return current.sessionId();
        });
    }


    CompletableFuture<Void> sendNickServ(long sessionId, Operation operation, String identity, String secret) {
        return submit(() -> {
            if (!isCurrentSession(sessionId)) {
                throw new IllegalStateException("Сесія змінилася під час заповнення форми NickServ.");
            }
            SessionSnapshot current = snapshot();
            requireNickServProfile(current);
            IrcMessage message = nickServ.begin(operation, identity, secret, current.nickname());
            activeConnection.send(message);
            long requestId = nickServ.requestId();
            nickServDeadline = sessionLoop.schedule(() -> {
                if (isCurrentSession(sessionId)) {
                    Outcome outcome = nickServ.expire(requestId);
                    if (outcome != null) {
                        publishEvent(new ClientEvent.NickServResult(sessionId, outcome));
                    }
                }
            }, requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return null;
        });
    }


    CompletableFuture<Void> requestHistory() {
        return submit(() -> {
            SessionSnapshot current = snapshot();
            if (current.state() != SessionState.IN_CHANNEL || current.partPending()) {
                throw new IllegalStateException("Команда /history доступна в активному каналі.");
            }
            if (history == null) {
                publishEvent(new ClientEvent.HistoryResult(current.sessionId(), current.channel(), List.of(),
                        "Локальну історію вимкнено. Для роботи з MySQL запустіть клієнт через start.bat."));
                return null;
            }

            long membership = channelMembership;
            String key = sessionObserver.networkRules().normalizeName(current.channel());
            history.read(current.host(), current.port(), key).whenComplete((messages, failure) -> post(() -> {
                SessionSnapshot latest = snapshot();
                if (isCurrentSession(current.sessionId()) && membership == channelMembership
                        && latest.state() == SessionState.IN_CHANNEL
                        && key.equals(sessionObserver.networkRules().normalizeName(latest.channel()))) {
                    publishHistory(current, messages, failure);
                }
            }));
            return null;
        });
    }


    private void publishHistory(SessionSnapshot session, List<ReceivedMessage> messages, Throwable failure) {
        String warning = failure == null ? null : "Історія недоступна. " + MessageHistoryStore.describeFailure(failure);
        publishEvent(new ClientEvent.HistoryResult(session.sessionId(), session.channel(),
                failure == null ? messages : List.of(), warning));
    }


    public CompletableFuture<Void> disconnect() {
        return submit(() -> {
            disconnectByUser();
            return null;
        });
    }


    @Override
    public void onSecured(long sessionId) {
        post(() -> {
            if (isCurrentSession(sessionId) && snapshot().state() == SessionState.CONNECTING) {
                securedSessionId = sessionId;
                restartRegistrationDeadline(sessionId);
            }
        });
    }


    @Override
    public void onMessage(long sessionId, IrcMessage message) {
        Instant receivedAt = Instant.now();
        post(() -> processMessage(sessionId, message, receivedAt));
    }


    @Override
    public void onClosed(long sessionId, IrcConnection.EndReason reason, IOException cause) {
        post(() -> {
            DisconnectReason disconnectReason = switch (reason) {
                case CONNECT_FAILED -> DisconnectReason.TCP_FAILED;
                case TLS_FAILED -> DisconnectReason.TLS_FAILED;
                case READ_FAILED -> DisconnectReason.READ_FAILED;
                case WRITE_FAILED -> DisconnectReason.WRITE_FAILED;
                case EOF -> DisconnectReason.EOF;
            };
            endSession(sessionId, disconnectReason, cause);
        });
    }


    @Override
    public void close() {
        if (closeRequested.compareAndSet(false, true)) {
            sessionLoop.execute(() -> {
                try {
                    disconnectByUser();
                } finally {
                    sessionLoop.shutdown();
                    closed.complete(null);
                }
            });
        }
        if (Thread.currentThread() != sessionThread) {
            closed.join();
        }
    }


    private void processMessage(long sessionId, IrcMessage message, Instant receivedAt) {
        if (!isCurrentSession(sessionId)) {
            return;
        }

        IrcNetworkRules rules = sessionObserver.networkRules();
        if (nickServ.isPrivateServiceReply(message, rules)) {
            SessionSnapshot current = snapshot();
            String nickname = current.nickname() == null ? current.requestedNickname() : current.nickname();
            if (!nickProtectionReported && nickServ.allowsProfile(current.host(), current.port())
                    && nickServ.isProtectionWarning(message, nickname, rules)) {
                nickProtectionReported = true;
                publishEvent(new ClientEvent.NickProtectionWarning(sessionId));
            }
            Outcome outcome = nickServ.accept(message, nickname, rules);
            if (outcome != null) {
                cancelNickServDeadline();
                publishEvent(new ClientEvent.NickServResult(sessionId, outcome));
            }
            return;
        }

        ReplyType replyType = decoder.decode(message);
        if ("FAIL".equalsIgnoreCase(message.command()) && !message.middleParams().isEmpty()
                && "JOIN".equalsIgnoreCase(message.middleParams().getFirst())) {
            replyType = ReplyType.NUMERIC_ERROR;
        }
        if (replyType == ReplyType.NOTICE) {
            return;
        }
        if (replyType == ReplyType.PRIVMSG) {
            publishChannelMessage(sessionId, message, receivedAt);
            return;
        }

        SessionSnapshot before = snapshot();
        if (replyType == ReplyType.JOIN && leaveUnexpectedChannel(before, message)) {
            return;
        }
        channelInfo.observe(message, replyType, before.channel(), before.partPending(), rules);
        if (replyType == ReplyType.TOPIC_REPLY || replyType == ReplyType.NO_TOPIC
                || replyType == ReplyType.NAMES_REPLY || replyType == ReplyType.END_OF_NAMES) {
            publishCompletedInfo(sessionId);
            return;
        }

        ClientEvent.ServerMessage event = new ClientEvent.ServerMessage(sessionId, message, replyType);
        if (replyType == ReplyType.NUMERIC_ERROR || replyType == ReplyType.ERROR
                || replyType == ReplyType.NICKNAME_IN_USE) {
            sessionObserver.onEvent(event);
            IrcMessage safeError = new IrcMessage(null, message.command(), List.of(), null);
            events.publish(new ClientEvent.ServerMessage(sessionId, safeError, replyType));
        } else {
            publishEvent(event);
        }
        SessionSnapshot after = snapshot();
        updateInfoMembership(before, after, rules);
        publishSessionChanges(before, after, replyType);
        publishCompletedInfo(sessionId);
        if (replyType == ReplyType.ERROR) {
            endSession(sessionId, DisconnectReason.SERVER_ERROR, null);
        } else if (replyType == ReplyType.NUMERIC_ERROR && snapshot().state() == SessionState.CONNECTING) {
            endSession(sessionId, DisconnectReason.REGISTRATION_REFUSED, null);
        } else if (replyType == ReplyType.WELCOME && snapshot().state() == SessionState.CONNECTED_NO_CHANNEL) {
            cancelRegistrationDeadline();
        }
    }


    private void publishEvent(ClientEvent event) {
        sessionObserver.onEvent(event);
        events.publish(event);
    }


    private void requireNickServProfile(SessionSnapshot current) {
        if (current.state() != SessionState.CONNECTED_NO_CHANNEL && current.state() != SessionState.IN_CHANNEL) {
            throw new IllegalStateException("Команди NickServ доступні після підтвердження підключення.");
        }
        if (securedSessionId != current.sessionId() || !nickServ.allowsProfile(current.host(), current.port())) {
            throw new IllegalStateException("NickServ доступний через TLS на irc.libera.chat, порт 6697 або 7000.");
        }
    }


    private void updateInfoMembership(SessionSnapshot before, SessionSnapshot after, IrcNetworkRules rules) {
        if (before.channel() == null && after.channel() != null) {
            channelMembership++;
            channelInfo.joined(after.channel(), rules);
        } else if (before.channel() != null && after.channel() == null) {
            channelMembership++;
            channelInfo.left(before.channel(), rules);
            cancelInfoDeadline();
        }
    }


    private void publishCompletedInfo(long sessionId) {
        ChannelInfoRequest.Result result = channelInfo.takeCompleted();
        if (result != null) {
            cancelInfoDeadline();
            if (isCurrentSession(sessionId) && sessionObserver.networkRules().namesMatch(result.channel(), snapshot().channel())) {
                publishEvent(new ClientEvent.ChannelInfoResult(sessionId, result));
            }
        }
    }


    private void cancelInfoDeadline() {
        if (infoDeadline != null) {
            infoDeadline.cancel(false);
            infoDeadline = null;
        }
    }


    private void cancelNickServDeadline() {
        if (nickServDeadline != null) {
            nickServDeadline.cancel(false);
            nickServDeadline = null;
        }
    }


    private boolean leaveUnexpectedChannel(SessionSnapshot current, IrcMessage message) {
        String joined = message.middleParams().isEmpty() ? message.trailingParam() : message.middleParams().getFirst();
        IrcNetworkRules rules = sessionObserver.networkRules();
        if (current.channel() != null && joined != null && !rules.namesMatch(current.channel(), joined)
                && rules.namesMatch(current.nickname(), rules.senderNickname(message.prefix()))) {
            activeConnection.send(new IrcMessage(null, "PART", List.of(joined), null));
            return true;
        }
        return false;
    }


    private void publishChannelMessage(long sessionId, IrcMessage message, Instant receivedAt) {
        SessionSnapshot current = snapshot();
        IrcNetworkRules rules = sessionObserver.networkRules();
        if (current.channel() == null || message.middleParams().isEmpty()
                || !rules.namesMatch(current.channel(), message.middleParams().getFirst())) {
            return;
        }

        String sender = rules.senderNickname(message.prefix());
        if (sender == null || rules.namesMatch(current.nickname(), sender)) {
            return;
        }
        String text = message.trailingParam();
        if (text == null && message.middleParams().size() == 2) {
            text = message.middleParams().get(1);
        }
        if (text != null) {
            ReceivedMessage received = new ReceivedMessage(current.host(), current.port(),
                    rules.normalizeName(current.channel()), current.channel(), receivedAt, sender, text);
            publishEvent(new ClientEvent.ChannelMessage(sessionId, received));
        }
    }


    private void publishSessionChanges(SessionSnapshot before, SessionSnapshot after, ReplyType replyType) {
        if (before.channel() == null && after.channel() != null) {
            publishEvent(new ClientEvent.ChannelChanged(after.sessionId(), after.channel(), true));
        } else if (before.channel() != null && after.channel() == null) {
            publishEvent(new ClientEvent.ChannelChanged(after.sessionId(), before.channel(), false));
        }
        if (replyType == ReplyType.NICK && !Objects.equals(before.nickname(), after.nickname())) {
            nickProtectionReported = false;
            publishEvent(new ClientEvent.NicknameChanged(after.sessionId(), before.nickname(), after.nickname()));
        }
    }


    private void disconnectByUser() {
        if (activeConnection != null) {
            activeConnection.quitAndClose();
            endSession(snapshot().sessionId(), DisconnectReason.USER_EXIT, null);
        }
    }


    private void endSession(long sessionId, DisconnectReason reason, IOException cause) {
        if (!isCurrentSession(sessionId)) {
            return;
        }
        cancelRegistrationDeadline();
        cancelInfoDeadline();
        cancelNickServDeadline();
        channelInfo.reset();
        nickServ.reset();
        nickProtectionReported = false;
        securedSessionId = 0;
        activeConnection.close();
        activeConnection = null;
        publishEvent(new ClientEvent.Disconnected(sessionId, reason, cause));
    }


    private boolean isCurrentSession(long sessionId) {
        return activeConnection != null && snapshot().sessionId() == sessionId;
    }


    private void restartRegistrationDeadline(long sessionId) {
        cancelRegistrationDeadline();
        registrationDeadline = sessionLoop.schedule(
                () -> endSession(sessionId, DisconnectReason.REGISTRATION_TIMEOUT, null),
                registrationTimeout.toMillis(), TimeUnit.MILLISECONDS);
    }


    private void cancelRegistrationDeadline() {
        if (registrationDeadline != null) {
            registrationDeadline.cancel(false);
            registrationDeadline = null;
        }
    }


    private IrcMessage createNicknameMessage(String nickname) {
        return new IrcMessage(null, "NICK", List.of(nickname), null);
    }


    private IrcMessage createUserMessage(String nickname) {
        return new IrcMessage(null, "USER", List.of(nickname, "0", "*"), "IRC client");
    }


    private void validateChannelName(String channel) {
        String error = "Вкажіть одну назву каналу, наприклад ##trpz-ia43-demo.";
        validateToken(channel, error);
        if (channel.length() < 2 || "#&+!".indexOf(channel.charAt(0)) < 0
                || channel.indexOf(',') >= 0 || channel.indexOf(':') >= 0) {
            throw new IllegalArgumentException(error);
        }
    }


    void validateHostAndPort(String host, int port) {
        validateToken(host, "Адреса сервера має бути непорожньою і без пробілів або керівних символів.");
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Порт має бути числом від 1 до 65535.");
        }
    }


    private void validateToken(String value, String errorMessage) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorMessage);
        }
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                throw new IllegalArgumentException(errorMessage);
            }
        }
    }


    private <Result> CompletableFuture<Result> submit(Supplier<Result> action) {
        CompletableFuture<Result> result = new CompletableFuture<>();
        try {
            sessionLoop.execute(() -> {
                try {
                    if (closeRequested.get()) {
                        throw new IllegalStateException("Керування IRC-сесією завершено.");
                    }
                    result.complete(action.get());
                } catch (RuntimeException exception) {
                    result.completeExceptionally(exception);
                }
            });
        } catch (RejectedExecutionException exception) {
            result.completeExceptionally(new IllegalStateException("Керування IRC-сесією завершено.", exception));
        }
        return result;
    }


    private void post(Runnable action) {
        try {
            sessionLoop.execute(action);
        } catch (RejectedExecutionException exception) {
            if (!closeRequested.get()) {
                throw exception;
            }
        }
    }
}
