CREATE DATABASE IF NOT EXISTS irc_client CHARACTER SET utf8mb4;
USE irc_client;

CREATE TABLE IF NOT EXISTS received_message (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    host VARCHAR(253) COLLATE utf8mb4_bin NOT NULL,
    port SMALLINT UNSIGNED NOT NULL,
    channel_key VARBINARY(512) NOT NULL,
    channel_name VARCHAR(512) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    sender VARCHAR(255) NOT NULL,
    body TEXT NOT NULL,
    INDEX ix_received_message_channel (host, port, channel_key, id)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4;
