package ua.kpi.comsys.ircclient.irc;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class IrcConnection implements AutoCloseable {
    private static final int CONNECT_TIMEOUT_MILLIS = 10_000;
    private static final int HANDSHAKE_TIMEOUT_MILLIS = 10_000;
    private static final int QUIT_TIMEOUT_MILLIS = 1_000;

    public enum EndReason {
        CONNECT_FAILED,
        TLS_FAILED,
        READ_FAILED,
        WRITE_FAILED,
        EOF
    }

    public interface Listener {
        void onSecured(long sessionId);


        void onMessage(long sessionId, IrcMessage message);


        void onClosed(long sessionId, EndReason reason, IOException cause);
    }

    private record PendingWrite(byte[] frame, boolean quit, CompletableFuture<Void> completion) {
    }

    private final long sessionId;
    private final SSLSocketFactory socketFactory;
    private final ScheduledExecutorService timer;
    private final Listener listener;
    private final Socket tcpSocket = new Socket();
    private final IrcCodec codec = new IrcCodec();
    private final Object writeLock = new Object();
    private final ArrayDeque<PendingWrite> priorityWrites = new ArrayDeque<>();
    private final ArrayDeque<PendingWrite> ordinaryWrites = new ArrayDeque<>();
    private boolean started;
    private boolean secured;
    private boolean quitting;
    private boolean closed;

    public IrcConnection(long sessionId, SSLSocketFactory socketFactory,
                         ScheduledExecutorService timer, Listener listener) {
        this.sessionId = sessionId;
        this.socketFactory = socketFactory;
        this.timer = timer;
        this.listener = listener;
    }


    public void start(String host, int port, List<IrcMessage> registrationMessages) {
        synchronized (writeLock) {
            if (started || closed) {
                throw new IllegalStateException("З’єднання IRC уже запускалося або закрите.");
            }
            for (IrcMessage message : registrationMessages) {
                ordinaryWrites.addLast(new PendingWrite(codec.encode(message), false, new CompletableFuture<>()));
            }
            started = true;
        }
        Thread.ofVirtual().name("irc-reader-" + sessionId).start(() -> connectAndRead(host, port));
    }


    public CompletableFuture<Void> send(IrcMessage message) {
        PendingWrite write = new PendingWrite(codec.encode(message), false, new CompletableFuture<>());
        synchronized (writeLock) {
            if (closed || quitting || !started) {
                write.completion().completeExceptionally(new IOException("З’єднання IRC недоступне для запису."));
            } else {
                ArrayDeque<PendingWrite> queue = message.command().equalsIgnoreCase("PONG")
                        ? priorityWrites : ordinaryWrites;
                queue.addLast(write);
                writeLock.notifyAll();
            }
        }
        return write.completion();
    }


    public void quitAndClose() {
        PendingWrite quit = new PendingWrite(
                codec.encode(new IrcMessage(null, "QUIT", List.of(), "Завершення роботи")),
                true, new CompletableFuture<>());
        try {
            synchronized (writeLock) {
                if (!secured || closed || quitting) {
                    return;
                }
                quitting = true;
                priorityWrites.addLast(quit);
                writeLock.notifyAll();
            }
            quit.completion().get(QUIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException exception) {
            return;
        } finally {
            close();
        }
    }


    @Override
    public void close() {
        closeTransport();
    }


    private void connectAndRead(String host, int port) {
        EndReason failureReason = EndReason.CONNECT_FAILED;
        try {
            tcpSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS);
            failureReason = EndReason.TLS_FAILED;
            try (SSLSocket tlsSocket = (SSLSocket) socketFactory.createSocket(tcpSocket, host, port, true)) {
                if (!performHandshake(tlsSocket)) {
                    return;
                }
                synchronized (writeLock) {
                    if (closed) {
                        return;
                    }
                    secured = true;
                }
                failureReason = EndReason.READ_FAILED;
                listener.onSecured(sessionId);
                Thread.ofVirtual().name("irc-writer-" + sessionId).start(() -> writeFrames(tlsSocket));
                try {
                    readFrames(tlsSocket);
                    finish(EndReason.EOF, null);
                } catch (IOException exception) {
                    finish(EndReason.READ_FAILED, exception);
                }
            }
        } catch (IOException exception) {
            finish(failureReason, exception);
        } catch (RejectedExecutionException exception) {
            finish(failureReason, new IOException("Не вдалося запланувати перевірку TLS.", exception));
        }
    }


    private boolean performHandshake(SSLSocket socket) throws IOException {
        SSLParameters parameters = socket.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        socket.setSSLParameters(parameters);
        socket.setSoTimeout(HANDSHAKE_TIMEOUT_MILLIS);

        AtomicBoolean handshakePending = new AtomicBoolean(true);
        ScheduledFuture<?> deadline = timer.schedule(() -> {
            if (handshakePending.compareAndSet(true, false)) {
                finish(EndReason.TLS_FAILED, new SocketTimeoutException("Час очікування TLS вичерпано."));
            }
        }, HANDSHAKE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        try {
            socket.startHandshake();
            if (!handshakePending.compareAndSet(true, false)) {
                return false;
            }
            socket.setSoTimeout(0);
            return true;
        } finally {
            handshakePending.set(false);
            deadline.cancel(false);
        }
    }


    private void readFrames(SSLSocket socket) throws IOException {
        IrcFrameReader reader = new IrcFrameReader(socket.getInputStream());
        String frame;
        while ((frame = reader.readFrame()) != null) {
            IrcMessage message;
            try {
                message = codec.parseRawLine(frame);
            } catch (IllegalArgumentException exception) {
                throw new IOException("Сервер надіслав некоректний кадр IRC.", exception);
            }

            if (message.command().equalsIgnoreCase("PING")) {
                send(new IrcMessage(null, "PONG", message.middleParams(), message.trailingParam()));
            }
            listener.onMessage(sessionId, message);
        }
    }


    private void writeFrames(SSLSocket socket) {
        PendingWrite write = null;
        try {
            OutputStream output = socket.getOutputStream();
            while ((write = takeNextWrite()) != null) {
                output.write(write.frame());
                output.flush();
                if (write.quit()) {
                    socket.shutdownOutput();
                    write.completion().complete(null);
                    return;
                }
                write.completion().complete(null);
            }
        } catch (IOException exception) {
            if (write != null) {
                write.completion().completeExceptionally(exception);
            }
            finish(EndReason.WRITE_FAILED, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            finish(EndReason.WRITE_FAILED, new IOException("Записувач IRC перервано.", exception));
        }
    }


    private PendingWrite takeNextWrite() throws InterruptedException {
        synchronized (writeLock) {
            while (!closed && priorityWrites.isEmpty() && ordinaryWrites.isEmpty()) {
                writeLock.wait();
            }
            if (closed) {
                return null;
            }
            if (!priorityWrites.isEmpty()) {
                return priorityWrites.removeFirst();
            }
            return ordinaryWrites.removeFirst();
        }
    }


    private void finish(EndReason reason, IOException cause) {
        if (closeTransport()) {
            listener.onClosed(sessionId, reason, cause);
        }
    }


    private boolean closeTransport() {
        ArrayDeque<PendingWrite> abandonedWrites = new ArrayDeque<>();
        synchronized (writeLock) {
            if (closed) {
                return false;
            }
            closed = true;
            abandonedWrites.addAll(priorityWrites);
            abandonedWrites.addAll(ordinaryWrites);
            priorityWrites.clear();
            ordinaryWrites.clear();
            writeLock.notifyAll();
        }

        try {
            tcpSocket.close();
        } catch (IOException exception) {
            System.getLogger(IrcConnection.class.getName())
                    .log(System.Logger.Level.WARNING, "Не вдалося закрити сокет IRC.");
        }
        for (PendingWrite write : abandonedWrites) {
            write.completion().completeExceptionally(new IOException("З’єднання IRC закрито."));
        }
        return true;
    }
}
