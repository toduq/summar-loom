package dev.todaka.summarloom.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TypesTest {

    interface Repository<T, K> {}

    static class Base<T> implements Repository<T, Long> {}

    static class Users extends Base<String> {}

    @Test
    void findsArgumentsThroughTheHierarchy() {
        assertEquals(String.class, Types.argument(Users.class, Repository.class, 0));
        assertEquals(Long.class, Types.argument(Users.class, Repository.class, 1));
        assertEquals(String.class, Types.argument(Types.parameterized(ArrayList.class, String.class), Iterable.class, 0));
        assertEquals(Object.class, Types.argument(List.class, Iterable.class, 0));
    }

    @Test
    void comparesTypeArguments() {
        assertTrue(Types.isAssignable(Types.parameterized(Repository.class, String.class, Long.class), Users.class));
        assertFalse(Types.isAssignable(Types.parameterized(Repository.class, Integer.class, Long.class), Users.class));
        var listOfString = Types.parameterized(List.class, String.class);
        assertTrue(Types.isAssignable(Types.parameterized(Collection.class, String.class), listOfString));
        assertFalse(Types.isAssignable(Types.parameterized(Collection.class, Object.class), listOfString));
        assertFalse(Types.isAssignable(Map.class, listOfString));
    }
}
