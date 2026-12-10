package ua.kpi.comsys.ircclient.irc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class IrcCodec {
    static final int MAX_FRAME_BYTES = 512;
    private static final String FRAME_END = "\r\n";
    private static final Pattern COMMAND_FORMAT = Pattern.compile("[A-Za-z]+|[0-9]{3}");

    public IrcMessage parseRawLine(String rawLine) {
        validateNoControlCharacters(rawLine);
        validateFrameLength(rawLine.getBytes(StandardCharsets.UTF_8).length + FRAME_END.length());

        String prefix = null;
        int position = 0;
        if (rawLine.startsWith(":")) {
            int prefixEnd = rawLine.indexOf(' ');
            if (prefixEnd <= 1) {
                throw new IllegalArgumentException("Некоректний префікс IRC.");
            }
            prefix = rawLine.substring(1, prefixEnd);
            validateToken(prefix);
            position = skipSpaces(rawLine, prefixEnd);
        }

        int commandEnd = findTokenEnd(rawLine, position);
        String command = rawLine.substring(position, commandEnd);
        validateCommand(command);

        List<String> middleParams = new ArrayList<>();
        String trailingParam = null;
        position = skipSpaces(rawLine, commandEnd);
        while (position < rawLine.length()) {
            if (rawLine.charAt(position) == ':') {
                trailingParam = rawLine.substring(position + 1);
                break;
            }

            int parameterEnd = findTokenEnd(rawLine, position);
            middleParams.add(rawLine.substring(position, parameterEnd));
            position = skipSpaces(rawLine, parameterEnd);
        }

        return new IrcMessage(prefix, command, middleParams, trailingParam);
    }


    public byte[] encode(IrcMessage message) {
        StringBuilder frame = new StringBuilder();
        if (message.prefix() != null) {
            validateToken(message.prefix());
            frame.append(':').append(message.prefix()).append(' ');
        }

        validateCommand(message.command());
        frame.append(message.command());

        for (String middleParam : message.middleParams()) {
            validateToken(middleParam);
            frame.append(' ').append(middleParam);
        }

        if (message.trailingParam() != null) {
            validateNoControlCharacters(message.trailingParam());
            frame.append(" :").append(message.trailingParam());
        }

        frame.append(FRAME_END);
        byte[] bytes = frame.toString().getBytes(StandardCharsets.UTF_8);
        validateFrameLength(bytes.length);
        return bytes;
    }


    private int skipSpaces(String line, int position) {
        while (position < line.length() && line.charAt(position) == ' ') {
            position++;
        }
        return position;
    }


    private int findTokenEnd(String line, int position) {
        int nextSpace = line.indexOf(' ', position);
        return nextSpace == -1 ? line.length() : nextSpace;
    }


    private void validateCommand(String command) {
        if (!COMMAND_FORMAT.matcher(command).matches()) {
            throw new IllegalArgumentException("Некоректна команда IRC.");
        }
    }


    private void validateToken(String token) {
        validateNoControlCharacters(token);
        if (token.isEmpty() || token.startsWith(":") || token.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("Некоректний префікс або середній параметр IRC.");
        }
    }


    private void validateNoControlCharacters(String value) {
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Рядок IRC містить недозволений символ CR, LF або NUL.");
        }
    }


    private void validateFrameLength(int byteCount) {
        if (byteCount > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException("Кадр IRC перевищує 512 байт разом із CRLF.");
        }
    }
}
