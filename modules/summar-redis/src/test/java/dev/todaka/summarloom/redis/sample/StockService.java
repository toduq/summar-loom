package dev.todaka.summarloom.redis.sample;

import dev.todaka.summarloom.context.Service;
import dev.todaka.summarloom.redis.StringRedisTemplate;

@Service
public class StockService {

    private final StringRedisTemplate template;

    public StockService(StringRedisTemplate template) {
        this.template = template;
    }

    public void add(String product, int count) {
        template.opsForValue().increment(product, count);
    }

    /** Returns false if there is nothing left. */
    public boolean take(String product) {
        if (template.opsForValue().decrement(product) >= 0) {
            return true;
        }
        template.opsForValue().increment(product);
        return false;
    }
}
