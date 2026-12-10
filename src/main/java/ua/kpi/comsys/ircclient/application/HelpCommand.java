package ua.kpi.comsys.ircclient.application;

import java.util.List;

final class HelpCommand implements Command {
    private static final String CONNECT_SYNTAX = "/connect <хост> <порт>";
    private static final String COMMAND_ROW = "  %-" + CONNECT_SYNTAX.length() + "s  %s\n";

    @Override
    public String execute(List<String> arguments) {
        StringBuilder help = new StringBuilder();
        help.append("Підключення та сесія:\n");
        help.append(COMMAND_ROW.formatted(CONNECT_SYNTAX, "Підключитися через TLS"));
        help.append(COMMAND_ROW.formatted("/nick <нік>", "Задати або змінити нік"));
        help.append(COMMAND_ROW.formatted("/help", "Показати довідку"));
        help.append(COMMAND_ROW.formatted("/exit", "Вийти з клієнта"));
        help.append('\n');

        help.append("Канал та історія:\n");
        help.append(COMMAND_ROW.formatted("/create <канал>", "Створити канал або увійти в нього"));
        help.append(COMMAND_ROW.formatted("/join <канал>", "Увійти в канал"));
        help.append(COMMAND_ROW.formatted("/leave", "Вийти з поточного каналу"));
        help.append(COMMAND_ROW.formatted("/info", "Показати тему та учасників каналу"));
        help.append(COMMAND_ROW.formatted("/history", "Показати останні 20 повідомлень із локальної БД"));
        help.append('\n');

        help.append("Обліковий запис (NickServ):\n");
        help.append(COMMAND_ROW.formatted("/register", "Зареєструвати поточний нік"));
        help.append(COMMAND_ROW.formatted("/verify", "Підтвердити реєстрацію кодом із листа"));
        help.append(COMMAND_ROW.formatted("/login", "Увійти до наявного акаунта"));
        help.append("""

                Примітка:
                  Звичайний текст надсилається в активний канал. Одночасно активний один канал.
                  TLS обов’язковий. NickServ доступний на irc.libera.chat через TLS на портах 6697 і 7000.
                  Приклад: /nick MyNick → /connect irc.libera.chat 6697 → /create ##trpz-ia43-demo; співрозмовник вводить /join ##trpz-ia43-demo.
                """);
        return help.toString();
    }
}
