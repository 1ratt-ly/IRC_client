package ua.kpi.comsys.ircclient.irc;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IrcFrameReaderTest {
    @Test
    void readsFrameAcrossSmallInputChunks() throws IOException {
        byte[] data = "PING :їж!\r\n".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream input = new ByteArrayInputStream(data) {
            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                return super.read(buffer, offset, Math.min(length, 3));
            }
        };
        IrcFrameReader reader = new IrcFrameReader(input);

        assertEquals("PING :їж!", reader.readFrame());
        assertNull(reader.readFrame());
    }


    @Test
    void readsSeveralFramesFromOneInputRead() throws IOException {
        byte[] data = "PING :one\r\n\r\nPONG :two\r\n".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream input = new ByteArrayInputStream(data);
        IrcFrameReader reader = new IrcFrameReader(input);

        assertEquals("PING :one", reader.readFrame());
        assertEquals(0, input.available());
        assertEquals("PONG :two", reader.readFrame());
        assertNull(reader.readFrame());
    }


    @Test
    void rejectsOversizedFrameAndFindsTheNextFrame() throws IOException {
        String atLimit = "PING :" + "a".repeat(504);
        String overLimit = atLimit + "a";
        IrcFrameReader reader = readerFor(atLimit + "\r\n" + overLimit + "\r\nPONG :ok\r\n");

        assertEquals(atLimit, reader.readFrame());
        assertThrows(IOException.class, reader::readFrame);
        assertEquals("PONG :ok", reader.readFrame());
    }


    @Test
    void rejectsEofInsideFrame() {
        IrcFrameReader reader = readerFor("PING :one\r");

        assertThrows(EOFException.class, reader::readFrame);
    }


    private IrcFrameReader readerFor(String input) {
        return new IrcFrameReader(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
    }
}
