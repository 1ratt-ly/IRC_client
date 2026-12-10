package ua.kpi.comsys.ircclient.storage;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.jar.JarFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackagedDriverIT {
    @Test
    void fatJarIncludesTheDriverAndJdbcServiceRegistration() throws Exception {
        try (JarFile jar = new JarFile(Path.of("target", "irc-client.jar").toFile())) {
            assertNotNull(jar.getJarEntry("com/mysql/cj/jdbc/Driver.class"));
            var provider = jar.getJarEntry("META-INF/services/java.sql.Driver");
            assertNotNull(provider);
            try (var input = jar.getInputStream(provider)) {
                assertTrue(new String(input.readAllBytes(), UTF_8).lines().anyMatch("com.mysql.cj.jdbc.Driver"::equals));
            }
        }
    }
}
