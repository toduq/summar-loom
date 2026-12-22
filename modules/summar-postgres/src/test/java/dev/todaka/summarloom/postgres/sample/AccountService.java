package dev.todaka.summarloom.postgres.sample;

import dev.todaka.summarloom.context.Service;
import dev.todaka.summarloom.sql.JdbcClient;
import dev.todaka.summarloom.sql.Transactional;

@Service
public class AccountService {

    public record Account(String name, long balance) {}

    private final JdbcClient jdbcClient;

    public AccountService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional
    public void transfer(String from, String to, long amount) {
        add(from, -amount);
        add(to, amount);
        if (find(from).balance() < 0) {
            throw new IllegalStateException("Not enough money");
        }
    }

    public Account find(String name) {
        return jdbcClient.sql("SELECT * FROM account WHERE name = :name").param("name", name)
                .query(Account.class).single();
    }

    private void add(String name, long amount) {
        jdbcClient.sql("UPDATE account SET balance = balance + :amount WHERE name = :name")
                .param("name", name).param("amount", amount).update();
    }
}
