package ua.kpi.comsys.ircclient.application;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

final class LocalTlsServer implements AutoCloseable {
    private static final String CERTIFICATE = "MIIBNzCB3qADAgECAggB8DXMo8Z2dDAKBggqhkjOPQQDAjAUMRIwEAYDVQQDEwlsb2NhbGhvc3QwIBcNMjAwMTAxMDAwMDAwWhgPMjA2MDAxMDEwMDAwMDBaMBQxEjAQBgNVBAMTCWxvY2FsaG9zdDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABIyPIYaQyuIovtzBhy6nzreQydudzinjyZ68vUXvbk3RHGg9ctML4uzCxIYviXdss9Qyg0DeHwLlpsTo0V6vBqujGDAWMBQGA1UdEQQNMAuCCWxvY2FsaG9zdDAKBggqhkjOPQQDAgNIADBFAiEAyHbQqOkrmK/C6thAKD+MISjl3vgW02SiMZRj18n7vN4CIAx5BaadKtRTBMrwm8JU8yFyJL1SeEkp7l2kmbb93fGU";
    private static final String PRIVATE_KEY = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgsrUx/W1aRVru4WfH8qPRv5pAD/27dur6aFKcqY8RsrihRANCAASMjyGGkMriKL7cwYcup863kMnbnc4p48mevL1F725N0RxoPXLTC+LswsSGL4l3bLPUMoNA3h8C5abE6NFerwar";

    private final Certificate certificate;
    private final SSLServerSocket server;

    LocalTlsServer() throws GeneralSecurityException, IOException {
        byte[] certificateBytes = Base64.getDecoder().decode(CERTIFICATE);
        certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certificateBytes));

        byte[] keyBytes = Base64.getDecoder().decode(PRIVATE_KEY);
        PrivateKey privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        char[] keyPassword = new char[0];
        KeyStore serverKeys = KeyStore.getInstance("PKCS12");
        serverKeys.load(null, null);
        serverKeys.setKeyEntry("localhost", privateKey, keyPassword, new Certificate[]{certificate});

        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(serverKeys, keyPassword);
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);

        server = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 4, InetAddress.getByName("localhost"));
        server.setSoTimeout(5_000);
    }


    SSLSocketFactory trustingClientFactory() throws GeneralSecurityException, IOException {
        KeyStore trustedCertificates = KeyStore.getInstance("PKCS12");
        trustedCertificates.load(null, null);
        trustedCertificates.setCertificateEntry("localhost", certificate);

        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustedCertificates);
        SSLContext clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, trustManagers.getTrustManagers(), null);
        return clientContext.getSocketFactory();
    }


    SSLSocket accept() throws IOException {
        SSLSocket socket = (SSLSocket) server.accept();
        socket.setSoTimeout(5_000);
        return socket;
    }


    int port() {
        return server.getLocalPort();
    }


    String ipAddress() {
        return server.getInetAddress().getHostAddress();
    }


    void setAcceptTimeout(int milliseconds) throws IOException {
        server.setSoTimeout(milliseconds);
    }


    @Override
    public void close() throws IOException {
        server.close();
    }
}
