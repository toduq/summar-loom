package dev.todaka.summarloom.redis;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Iterates over many elements in small steps. Elements that change meanwhile may be missing, and some
 * can be returned more than once. Occupies no connection between the steps.
 */
public final class Cursor<T> implements Iterator<T>, AutoCloseable {

    /** One scan, which begins and ends with the cursor 0. */
    interface Source {
        List<?> next(byte[] cursor);
    }

    private static final byte[] START = {'0'};

    private final Iterator<Source> sources;
    private final Function<List<?>, List<T>> converter;
    private final Deque<T> elements = new ArrayDeque<>();
    private Source source;
    private byte[] position = START;

    Cursor(List<Source> sources, Function<List<?>, List<T>> converter) {
        this.sources = sources.iterator();
        this.converter = converter;
    }

    @Override
    public boolean hasNext() {
        while (elements.isEmpty()) {
            if (source == null) {
                if (!sources.hasNext()) {
                    return false;
                }
                source = sources.next();
                position = START;
            }
            List<?> reply = source.next(position);
            position = (byte[]) reply.get(0);
            elements.addAll(converter.apply((List<?>) reply.get(1)));
            if (position.length == 1 && position[0] == '0') {
                source = null;
            }
        }
        return true;
    }

    @Override
    public T next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        return elements.pop();
    }

    public Stream<T> stream() {
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(this, Spliterator.ORDERED), false);
    }

    @Override
    public void close() {
        elements.clear();
        source = null;
        while (sources.hasNext()) {
            sources.next();
        }
    }
}
