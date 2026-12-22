package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.core.ClientTls;
import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.core.SocketConnection;
import dev.todaka.summarloom.postgres.MessageChannel.Message;
import dev.todaka.summarloom.postgres.PostgresOptions.ChannelBinding;
import dev.todaka.summarloom.postgres.SessionState.Phase;
import dev.todaka.summarloom.postgres.SessionState.TlsMode;
import dev.todaka.summarloom.postgres.SessionState.Transaction;
import dev.todaka.summarloom.sql.CannotGetConnectionException;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import dev.todaka.summarloom.sql.Isolation;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import dev.todaka.summarloom.sql.ResultSet;
import dev.todaka.summarloom.sql.UpdateResult;
import java.io.EOFException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** One session with the server. All statements use the extended protocol, which allows only one at a time. */
final class PostgresConnection implements Connection {

    private static final int PROTOCOL_VERSION = 3 << 16;
    private static final int CANCEL_REQUEST = 80877102;
    private static final int TLS_REQUEST = 80877103;

    private static final int MAX_CACHED_STATEMENTS = 256;
    private static final int MAX_AUTHENTICATION_STEPS = 10;
    private static final int MAX_PARAMETERS = 65535;
    /** The server refuses longer messages. */
    private static final int MAX_REQUEST = 0x3fffffff;
    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CANCEL_TIMEOUT = Duration.ofSeconds(5);

    private static final System.Logger LOG = System.getLogger(PostgresConnection.class.getName());

    /** The same text can have different meanings depending on the types of the parameters. */
    private record StatementKey(String sql, List<Integer> types) {}

    /** @param columns the columns of the result, or null if the statement returns no rows */
    private record Prepared(String name, List<Column> columns) {}

    private final PostgresOptions options;
    private final SslMode sslMode;
    private final SocketConnection socket;
    private final SessionState state;
    private final MessageChannel channel;

    private final Map<StatementKey, Prepared> statements = new LinkedHashMap<>(16, 0.75f, true);
    private final List<String> closedStatements = new ArrayList<>();
    private int statementCount;
    private byte[] cancelKey;
    /** The tag with which the server has described the last completed statement, such as INSERT 0 1. */
    private String tag = "";

    private PostgresConnection(PostgresOptions options, SocketConnection socket) {
        this.options = options;
        this.socket = socket;
        // By default, verifies every server except those on the same machine
        this.sslMode = options.sslMode() != null ? options.sslMode()
                : socket.socket().getInetAddress().isLoopbackAddress() ? SslMode.PREFER : SslMode.VERIFY_FULL;
        this.state = new SessionState(switch (sslMode) {
            case DISABLE -> TlsMode.DISABLED;
            case PREFER -> TlsMode.PREFERRED;
            default -> TlsMode.REQUIRED;
        });
        this.channel = new MessageChannel(socket, options.maxMessageSize());
    }

    static PostgresConnection connect(PostgresOptions options, Deadline limit) {
        Duration timeout = limit.remaining().compareTo(options.connectTimeout()) < 0
                ? limit.remaining() : options.connectTimeout();
        Deadline deadline = Deadline.after(timeout);
        try {
            var connection = new PostgresConnection(options,
                    SocketConnection.open(options.host(), options.port(), deadline, WRITE_TIMEOUT));
            try {
                connection.socket.readBy(deadline);
                connection.negotiateTls(deadline);
                connection.authenticate();
                connection.start();
                return connection;
            } catch (IllegalStateException e) {
                throw new MalformedMessageException("Unexpected message: " + e.getMessage());
            } finally {
                if (connection.state.phase() != Phase.READY) {
                    connection.state.abort();
                    connection.socket.abort();
                }
            }
        } catch (IOException e) {
            throw new CannotGetConnectionException("Cannot connect to PostgreSQL at " + options + ": " + e, e);
        }
    }

    private void negotiateTls(Deadline deadline) throws IOException {
        if (state.phase() != Phase.REQUESTING) {
            return;
        }
        channel.write(new MessageWriter().beginUntyped().integer(TLS_REQUEST, 4).end());
        boolean supported = switch (channel.readByte()) {
            case 'S' -> true;
            case 'N' -> false;
            // Possibly an error message, which is not shown because anybody could have sent it
            default -> throw new MalformedMessageException("The server refuses the connection");
        };
        if (!state.tlsAnswer(supported)) {
            throw new IOException("The server does not support TLS, which sslmode=" + sslMode + " requires");
        }
        if (!supported) {
            return;
        }
        boolean encryptOnly = sslMode == SslMode.PREFER || sslMode == SslMode.REQUIRE;
        var context = encryptOnly ? ClientTls.trustingEveryone() : ClientTls.verifying(options.trust());
        try {
            socket.startClientTls(context.getSocketFactory(), options.host(), sslMode == SslMode.VERIFY_FULL,
                    deadline.remaining());
        } catch (SSLException e) {
            if (encryptOnly) {
                throw e;
            }
            throw new IOException("Cannot verify the server with sslmode=" + sslMode + ". Set sslrootcert to the "
                    + "certificate of its authority. sslmode=require would only encrypt, and not protect against "
                    + "servers that impersonate the real one", e);
        }
        state.tlsEstablished();
    }

    private void authenticate() throws IOException {
        var startup = new MessageWriter().beginUntyped().integer(PROTOCOL_VERSION, 4)
                .string("user").string(options.username())
                .string("database").string(options.database())
                .string("application_name").string(options.applicationName())
                .string("client_encoding").string("UTF8")
                // Makes dates and times independent of the settings of the server
                .string("TimeZone").string("UTC")
                // Placeholders are recognized accordingly
                .string("standard_conforming_strings").string("on");
        if (options.schema() != null) {
            startup.string("search_path").string(options.schema());
        }
        channel.write(startup.integer(0, 1).end());

        Scram scram = null;
        boolean bound = false;
        for (int step = 0; step < MAX_AUTHENTICATION_STEPS; step++) {
            Message message = channel.read();
            if (message.type() == 'E') {
                throw PostgresErrors.translate(PostgresErrors.read(message.body()));
            } else if (message.type() == 'N') {
                // For example, a warning about the authentication method
                continue;
            } else if (message.type() != 'R') {
                throw new MalformedMessageException("Unexpected message during authentication");
            }
            var in = new MessageReader(message.body());
            int method = in.int32();
            if (method != 10 && !bound && options.channelBinding() == ChannelBinding.REQUIRE) {
                throw new IOException("The server does not use channel binding, which channelBinding=require demands");
            }
            if (options.password().isEmpty() && method != 0) {
                throw new IOException("The server requires a password");
            }
            switch (method) {
                case 0 -> {
                    if (!state.accepted()) {
                        throw new IOException("The server has not proved that it knows the password");
                    }
                    return;
                }
                case 3 -> {
                    if (!state.passwordRequested()) {
                        throw new IOException("The server asks for the password, which is not sent without TLS");
                    }
                    channel.write(new MessageWriter().begin('p').string(options.password()).end());
                }
                case 5 -> channel.write(new MessageWriter().begin('p').string(md5(in.bytes(4))).end());
                case 10 -> {
                    var mechanisms = new ArrayList<String>();
                    for (String name = in.string(); !name.isEmpty(); name = in.string()) {
                        mechanisms.add(name);
                    }
                    byte[] endPoint = endPoint();
                    bound = endPoint != null && mechanisms.contains(Scram.MECHANISM_WITH_BINDING);
                    if (options.channelBinding() == ChannelBinding.REQUIRE && !bound) {
                        throw new IOException("Channel binding is required, but not possible. It needs TLS and "
                                + "SCRAM-SHA-256");
                    }
                    if (!bound && !mechanisms.contains(Scram.MECHANISM)) {
                        throw new IOException("Unsupported authentication methods " + mechanisms);
                    }
                    state.scramStarted();
                    scram = new Scram(options.password(), bound ? "p=tls-server-end-point,," : endPoint != null ? "y,," : "n,,",
                            bound ? endPoint : new byte[0]);
                    byte[] first = scram.first().getBytes(StandardCharsets.UTF_8);
                    channel.write(new MessageWriter().begin('p')
                            .string(bound ? Scram.MECHANISM_WITH_BINDING : Scram.MECHANISM)
                            .integer(first.length, 4).bytes(first).end());
                }
                case 11 -> {
                    if (scram == null) {
                        throw new MalformedMessageException("Unexpected SCRAM message");
                    }
                    channel.write(new MessageWriter().begin('p')
                            .bytes(scram.respond(in.rest()).getBytes(StandardCharsets.UTF_8)).end());
                }
                case 12 -> {
                    if (scram == null) {
                        throw new MalformedMessageException("Unexpected SCRAM message");
                    }
                    scram.verify(in.rest());
                    state.scramVerified();
                }
                default -> throw new IOException("Unsupported authentication method " + method);
            }
        }
        throw new MalformedMessageException("The authentication does not end");
    }

    /** Returns what identifies the TLS connection for channel binding, or null if this is not possible. */
    private byte[] endPoint() throws IOException {
        if (!state.isTls() || options.channelBinding() == ChannelBinding.DISABLE) {
            return null;
        }
        try {
            var certificate = ((SSLSocket) socket.socket()).getSession().getPeerCertificates()[0];
            return Scram.endPoint((X509Certificate) certificate);
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot read the certificate of the server", e);
        }
    }

    private String md5(byte[] salt) throws IOException {
        try {
            var digest = MessageDigest.getInstance("MD5");
            var hex = HexFormat.of();
            digest.update(options.password().getBytes(StandardCharsets.UTF_8));
            String hash = hex.formatHex(digest.digest(options.username().getBytes(StandardCharsets.UTF_8)));
            digest.update(hash.getBytes(StandardCharsets.US_ASCII));
            return "md5" + hex.formatHex(digest.digest(salt));
        } catch (GeneralSecurityException e) {
            throw new IOException("MD5 is not available", e);
        }
    }

    private void start() throws IOException {
        while (true) {
            Message message = read();
            switch (message.type()) {
                case 'K' -> cancelKey = message.body();
                case 'Z' -> {
                    ready(message);
                    return;
                }
                case 'E' -> throw PostgresErrors.translate(PostgresErrors.read(message.body()));
                default -> throw new MalformedMessageException("Unexpected message " + message.type());
            }
        }
    }

    /** Returns the next message that belongs to a request. */
    private Message read() throws IOException {
        while (true) {
            Message message = channel.read();
            switch (message.type()) {
                // Notices and notifications
                case 'N', 'A' -> { }
                case 'S' -> checkSetting(new MessageReader(message.body()));
                default -> {
                    return message;
                }
            }
        }
    }

    private static void checkSetting(MessageReader in) throws IOException {
        String name = in.string();
        String value = in.string();
        if (name.equals("client_encoding") && !value.equals("UTF8")
                || name.equals("standard_conforming_strings") && !value.equals("on")) {
            throw new IOException("The setting " + name + " must not be changed");
        }
    }

    private void ready(Message message) throws IOException {
        state.ready(switch (new MessageReader(message.body()).uint8()) {
            case 'I' -> Transaction.IDLE;
            case 'T' -> Transaction.ACTIVE;
            case 'E' -> Transaction.FAILED;
            default -> throw new MalformedMessageException("Unknown state of the transaction");
        });
    }

    @Override
    public ResultSet query(String sql, List<?> parameters, Duration timeout) {
        return query(sql, parameters, timeout == null ? null : Deadline.after(timeout));
    }

    private PostgresResultSet query(String sql, List<?> parameters, Deadline deadline) {
        return run(sql, parameters, true, deadline);
    }

    @Override
    public UpdateResult update(String sql, List<?> parameters, Duration timeout) {
        run(sql, parameters, false, timeout == null ? null : Deadline.after(timeout));
        return new UpdateResult(updateCount(), List.of());
    }

    @Override
    public UpdateResult updateReturningKeys(String sql, List<?> parameters, List<String> keyColumns, Duration timeout) {
        String columns = keyColumns.isEmpty() ? "*" : keyColumns.stream()
                .map(name -> '"' + name.replace("\"", "\"\"") + '"').collect(Collectors.joining(", "));
        // On a new line, because the statement could end with a comment
        String returning = sql.stripTrailing().replaceFirst(";$", "") + "\nRETURNING " + columns;
        var keys = new ArrayList<Map<String, Object>>();
        try (var rows = query(returning, parameters, timeout == null ? null : Deadline.after(timeout))) {
            while (rows.next()) {
                var row = new LinkedHashMap<String, Object>();
                for (int column = 1; column <= rows.getColumnCount(); column++) {
                    row.put(rows.getColumnLabel(column), rows.getObject(column));
                }
                keys.add(row);
            }
        }
        return new UpdateResult(updateCount(), keys);
    }

    /** Returns the number at the end of the last tag. */
    private long updateCount() {
        String last = tag.substring(tag.lastIndexOf(' ') + 1);
        return !last.isEmpty() && last.length() < 19 && last.chars().allMatch(c -> c >= '0' && c <= '9')
                ? Long.parseLong(last) : 0;
    }

    /** Runs a statement. Returns null if it returns no rows. */
    private PostgresResultSet run(String sql, List<?> parameters, boolean expectRows, Deadline deadline) {
        var statement = Placeholders.parse(sql);
        if (statement.count() != parameters.size()) {
            throw new InvalidDataAccessApiUsageException("The statement has " + statement.count()
                    + " parameters, but " + parameters.size() + " values were given", null);
        }
        if (parameters.size() > MAX_PARAMETERS) {
            throw new InvalidDataAccessApiUsageException("A statement can have at most " + MAX_PARAMETERS
                    + " parameters", null);
        }
        if (sql.indexOf('\0') >= 0) {
            throw new InvalidDataAccessApiUsageException("The statement contains a NUL character", null);
        }
        // Encoded first, so that unsupported values do not cause any communication
        var encoded = parameters.stream().map(Parameter::of).toList();
        var key = new StatementKey(statement.sql(), encoded.stream().map(Parameter::oid).toList());
        boolean cached = statements.containsKey(key);
        try {
            return execute(prepare(key, deadline), encoded, expectRows, deadline);
        } catch (DataAccessException e) {
            if (!cached || !PostgresErrors.isStaleStatement(e)) {
                throw e;
            }
            closedStatements.add(statements.remove(key).name());
            if (state.phase() != Phase.READY || state.transaction() != Transaction.IDLE) {
                throw e;
            }
            // The server has not run anything yet
            return execute(prepare(key, deadline), encoded, expectRows, deadline);
        }
    }

    private PostgresResultSet execute(Prepared statement, List<Parameter> parameters, boolean expectRows,
            Deadline deadline) {
        if (expectRows && statement.columns == null) {
            throw new InvalidDataAccessApiUsageException("The statement returns no rows. Use update()", null);
        } else if (!expectRows && statement.columns != null) {
            throw new InvalidDataAccessApiUsageException("The statement returns rows. Use query()", null);
        }
        long size = parameters.stream().mapToLong(parameter -> parameter.value() == null ? 0 : parameter.value().length)
                .sum();
        if (size > MAX_REQUEST - 1_000_000) {
            throw new InvalidDataAccessApiUsageException("The parameters have " + size
                    + " bytes, which is more than PostgreSQL accepts", null);
        }
        var request = new MessageWriter().begin('B').string("").string(statement.name).integer(parameters.size(), 2);
        parameters.forEach(parameter -> request.integer(parameter.binary() ? 1 : 0, 2));
        request.integer(parameters.size(), 2);
        for (Parameter parameter : parameters) {
            request.integer(parameter.value() == null ? -1 : parameter.value().length, 4);
            if (parameter.value() != null) {
                request.bytes(parameter.value());
            }
        }
        List<Column> columns = statement.columns == null ? List.of() : statement.columns;
        request.integer(columns.size(), 2);
        columns.forEach(column -> request.integer(column.isBinary() ? 1 : 0, 2));
        request.end().begin('E').string("").integer(0, 4).end().begin('S').end();

        return exchange(request, false, deadline, () -> {
            expect('2');
            if (statement.columns != null) {
                state.rows();
                return new PostgresResultSet(this, columns, deadline);
            }
            complete(read());
            return null;
        });
    }

    private Prepared prepare(StatementKey key, Deadline deadline) {
        Prepared cached = statements.get(key);
        if (cached != null) {
            return cached;
        }
        String name = "s" + ++statementCount;
        var request = new MessageWriter().begin('P').string(name).string(key.sql).integer(key.types.size(), 2);
        key.types.forEach(type -> request.integer(type, 4));
        request.end().begin('D').integer('S', 1).string(name).end().begin('S').end();
        Prepared prepared = exchange(request, false, deadline, () -> {
            expect('1');
            expect('t');
            Message description = read();
            List<Column> columns = switch (description.type()) {
                case 'T' -> readColumns(new MessageReader(description.body()));
                case 'n' -> null;
                case 'E' -> throw fail(description);
                default -> throw new MalformedMessageException("Unexpected message " + description.type());
            };
            finish();
            return new Prepared(name, columns);
        });
        statements.put(key, prepared);
        if (statements.size() > MAX_CACHED_STATEMENTS) {
            var eldest = statements.entrySet().iterator();
            closedStatements.add(eldest.next().getValue().name);
            eldest.remove();
        }
        return prepared;
    }

    private static List<Column> readColumns(MessageReader in) throws MalformedMessageException {
        var columns = new ArrayList<Column>();
        for (int count = in.uint16(); count > 0; count--) {
            String label = in.string();
            in.bytes(6);
            columns.add(new Column(label, in.int32()));
            in.bytes(8);
        }
        return List.copyOf(columns);
    }

    /** Runs a statement without parameters or result, such as COMMIT, in a single round trip. */
    private void execute(String sql, boolean commit, Duration timeout) {
        Deadline deadline = timeout == null ? null : Deadline.after(timeout);
        exchange(new MessageWriter().begin('Q').string(sql).end(), commit, deadline, () -> {
            complete(read());
            return null;
        });
    }

    @FunctionalInterface
    private interface Response<T> {
        T read() throws IOException;
    }

    /** Sends a request and reads the response, or its beginning. Closes the session if this fails. */
    private <T> T exchange(MessageWriter request, boolean commit, Deadline deadline, Response<T> response) {
        switch (state.phase()) {
            case READY -> state.send(commit);
            case CLOSED -> throw new DataAccessResourceFailureException("The connection is closed", null);
            default -> throw new InvalidDataAccessApiUsageException(
                    "The result of the previous query must be closed first", null);
        }
        return guard(deadline, () -> {
            if (!closedStatements.isEmpty()) {
                var close = new MessageWriter();
                closedStatements.forEach(name -> close.begin('C').integer('S', 1).string(name).end());
                closedStatements.clear();
                channel.write(close);
            }
            channel.write(request);
            return response.read();
        });
    }

    private <T> T guard(Deadline deadline, Response<T> response) {
        if (deadline == null) {
            socket.readTimeout(options.socketTimeout());
        } else {
            socket.readBy(deadline);
        }
        try {
            return response.read();
        } catch (SocketTimeoutException e) {
            abort();
            throw new QueryTimeoutException(deadline != null ? "The statement has exceeded its time limit"
                    : "The server has sent nothing within the socketTimeout of " + options.socketTimeout(), e);
        } catch (EOFException e) {
            // Nothing is left to stop
            abandon();
            throw new DataAccessResourceFailureException(e.getMessage(), e);
        } catch (IOException e) {
            abort();
            throw new DataAccessResourceFailureException("The connection to the server was lost: " + e.getMessage(), e);
        } catch (IllegalStateException e) {
            // Also if another thread has closed the connection
            abort();
            throw new DataAccessResourceFailureException("The connection was closed or received an unexpected message", e);
        } catch (DataAccessException e) {
            // Reported by the server, after which the session continues
            throw e;
        } catch (Throwable e) {
            abort();
            throw e;
        }
    }

    /** Reads a message of the type, skipping the confirmations of closed statements. */
    private void expect(char type) throws IOException {
        Message message;
        do {
            message = read();
        } while (message.type() == '3');
        if (message.type() == 'E') {
            throw fail(message);
        } else if (message.type() != type) {
            throw new MalformedMessageException("Unexpected message " + message.type());
        }
    }

    /** Processes the message that ends the result of a request, and everything after it. */
    private void complete(Message message) throws IOException {
        while (message.type() == '3') {
            message = read();
        }
        switch (message.type()) {
            case 'C' -> tag = new MessageReader(message.body()).string();
            // An empty statement
            case 'I' -> tag = "";
            case 'E' -> throw fail(message);
            // The server waits for data, or is about to send it
            case 'G', 'H', 'W' -> throw new IOException("COPY with the client as source or target is not supported");
            default -> throw new MalformedMessageException("Unexpected message " + message.type());
        }
        finish();
    }

    /** Waits until the server is ready for the next request. */
    private void finish() throws IOException {
        state.completed();
        Message message = read();
        if (message.type() == 'E') {
            // For example, a constraint that is checked at the end of the transaction
            throw failFinishing(message);
        } else if (message.type() != 'Z') {
            throw new MalformedMessageException("Unexpected message " + message.type());
        }
        ready(message);
    }

    /** Processes an error and everything after it. Returns the exception to throw. */
    private DataAccessException fail(Message error) throws IOException {
        state.completed();
        return failFinishing(error);
    }

    private DataAccessException failFinishing(Message error) throws IOException {
        var fields = PostgresErrors.read(error.body());
        DataAccessException exception = PostgresErrors.translate(fields);
        if (PostgresErrors.isFatal(fields)) {
            abandon();
            return exception;
        }
        Message message = read();
        if (message.type() != 'Z') {
            throw new MalformedMessageException("Unexpected message " + message.type());
        }
        ready(message);
        return exception;
    }

    /** Returns the values of the next row, or null after the last one. */
    byte[][] readRow(int columnCount, Deadline deadline) {
        if (state.phase() != Phase.ROWS) {
            throw new DataAccessResourceFailureException("The connection is closed", null);
        }
        return guard(deadline, () -> {
            Message message = read();
            if (message.type() != 'D') {
                complete(message);
                return null;
            }
            var in = new MessageReader(message.body());
            if (in.uint16() != columnCount) {
                throw new MalformedMessageException("Unexpected number of columns");
            }
            var values = new byte[columnCount][];
            for (int i = 0; i < columnCount; i++) {
                values[i] = in.value();
            }
            return values;
        });
    }

    @Override
    public void begin(Isolation isolation, boolean readOnly) {
        if (state.transaction() != Transaction.IDLE) {
            throw new InvalidDataAccessApiUsageException("A transaction is already in progress", null);
        }
        execute("BEGIN" + (isolation == Isolation.DEFAULT ? "" : " ISOLATION LEVEL " + isolation.name().replace('_', ' '))
                + (readOnly ? " READ ONLY" : ""), false, null);
    }

    @Override
    public void commit() {
        switch (state.transaction()) {
            // The server would roll back, but report success
            case FAILED -> throw new DataAccessException("The transaction cannot be committed because of an earlier error",
                    null);
            case IDLE -> throw new InvalidDataAccessApiUsageException("There is no transaction to commit", null);
            case ACTIVE -> execute("COMMIT", true, null);
        }
        if (!tag.equals("COMMIT")) {
            throw new DataAccessException("The server has rolled back the transaction instead of committing it", null);
        }
    }

    @Override
    public void rollback() {
        execute("ROLLBACK", false, null);
    }

    @Override
    public boolean isReusable() {
        return state.isReusable();
    }

    @Override
    public boolean isValid(Duration timeout) {
        try {
            execute("", false, timeout);
            return true;
        } catch (DataAccessException _) {
            return false;
        }
    }

    @Override
    public void abort() {
        Phase previous = state.abort();
        socket.abort();
        if (previous == Phase.AWAITING || previous == Phase.ROWS || previous == Phase.FINISHING) {
            // The server does not notice by itself that nobody waits for the statement anymore
            Thread.ofVirtual().name("postgres-cancel").start(this::cancel);
        }
    }

    /**
     * Stops the statement that this closed session was running. This cannot hit any other statement,
     * because the session will not run another one, and other sessions have a different key.
     */
    private void cancel() {
        if (cancelKey == null) {
            return;
        }
        Deadline deadline = Deadline.after(CANCEL_TIMEOUT);
        try {
            var other = new PostgresConnection(options, SocketConnection.open(
                    socket.socket().getInetAddress().getHostAddress(), options.port(), deadline, WRITE_TIMEOUT));
            try {
                other.socket.readBy(deadline);
                other.negotiateTls(deadline);
                other.channel.write(new MessageWriter().beginUntyped().integer(CANCEL_REQUEST, 4).bytes(cancelKey).end());
                // The server closes the connection after processing the request
                other.socket.reader().awaitData();
            } finally {
                other.socket.abort();
            }
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "Cannot stop a statement", e);
        }
    }

    /** Closes the session when nobody wants the rest of the rows. The server notices that while sending them. */
    void abandon() {
        state.abort();
        socket.abort();
    }

    @Override
    public void close() {
        if (state.abort() == Phase.READY) {
            try {
                channel.write(new MessageWriter().begin('X').end());
            } catch (IOException _) {
                // Closing is enough
            }
        }
        socket.close();
    }
}
