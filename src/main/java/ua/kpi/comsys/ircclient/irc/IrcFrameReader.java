package ua.kpi.comsys.ircclient.irc;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public final class IrcFrameReader {
    private final BufferedInputStream input;
    private final byte[] frame = new byte[IrcCodec.MAX_FRAME_BYTES];
    private int oversizedFrameLastByte = -1;

    public IrcFrameReader(InputStream input) {
        this.input = new BufferedInputStream(input);
    }


    public String readFrame() throws IOException {
        if (oversizedFrameLastByte != -1) {
            discardOversizedFrame();
        }

        int frameLength = 0;
        int previousByte = -1;
        int nextByte;
        while ((nextByte = input.read()) != -1) {
            frame[frameLength] = (byte) nextByte;
            frameLength++;

            if (previousByte == '\r' && nextByte == '\n') {
                int contentLength = frameLength - 2;
                if (contentLength > 0) {
                    return StandardCharsets.UTF_8.newDecoder()
                            .decode(ByteBuffer.wrap(frame, 0, contentLength))
                            .toString();
                }
                frameLength = 0;
                previousByte = -1;
                continue;
            }

            if (frameLength == frame.length) {
                oversizedFrameLastByte = nextByte;
                throw new IOException("Кадр IRC перевищує 512 байт разом із CRLF.");
            }

            previousByte = nextByte;
        }

        if (frameLength > 0) {
            throw new EOFException("Потік завершився посеред кадру IRC.");
        }
        return null;
    }


    private void discardOversizedFrame() throws IOException {
        int nextByte;
        while ((nextByte = input.read()) != -1) {
            if (oversizedFrameLastByte == '\r' && nextByte == '\n') {
                break;
            }
            oversizedFrameLastByte = nextByte;
        }
        oversizedFrameLastByte = -1;
    }
}
