package ua.kpi.comsys.ircclient.storage;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.regex.Pattern;

public final class DatabaseConfig {
    private static final Pattern LOCAL_URL = Pattern.compile(
            "jdbc:mysql://(?:127\\.0\\.0\\.1|localhost|\\[::1\\]):([0-9]{1,5})/[a-zA-Z0-9_]+");

    static final class ConfigurationFailure extends SQLException {
        ConfigurationFailure(String safeMessage) {
            super(safeMessage);
        }
    }

    private final String url;
    private final String user;
    private final String password;

    public DatabaseConfig(String url, String user, String password) {
        var address = LOCAL_URL.matcher(url == null ? "" : url);
        if (!address.matches() || Integer.parseInt(address.group(1)) < 1 || Integer.parseInt(address.group(1)) > 65535
                || user == null || user.isBlank() || password == null) {
            throw new IllegalArgumentException("Некоректні налаштування локальної MySQL.");
        }
        this.url = url;
        this.user = user;
        this.password = password;
    }


    static DatabaseConfig load(Path path) throws ConfigurationFailure {
        Path absolutePath = path.toAbsolutePath().normalize();
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(absolutePath, StandardCharsets.UTF_8)) {
            properties.load(reader);
            return new DatabaseConfig(properties.getProperty("url"), properties.getProperty("user"),
                    properties.getProperty("password"));
        } catch (NoSuchFileException exception) {
            throw new ConfigurationFailure("Не знайдено файл налаштувань MySQL: " + absolutePath + ".");
        } catch (IOException | IllegalArgumentException exception) {
            throw new ConfigurationFailure("Некоректний або недоступний файл налаштувань MySQL: " + absolutePath + ".");
        }
    }


    Connection openConnection() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "3000");
        properties.setProperty("socketTimeout", "5000");
        properties.setProperty("autoReconnect", "false");
        return DriverManager.getConnection(url, properties);
    }
}
