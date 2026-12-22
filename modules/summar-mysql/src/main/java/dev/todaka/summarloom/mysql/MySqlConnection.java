package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.core.SocketConnection;
import dev.todaka.summarloom.mysql.PacketReader.MalformedPacketException;
import dev.todaka.summarloom.mysql.SessionState.Phase;
import dev.todaka.summarloom.mysql.SessionState.TlsMode;
import dev.todaka.summarloom.sql.CannotGetConnectionException;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import dev.todaka.summarloom.sql.Isolation;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import dev.todaka.summarloom.sql.ResultSet;
import dev.todaka.summarloom.sql.UpdateResult;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.net.ssl.SSLException;

/** One session with the server. */
final class MySqlConnection implements Connection {

    // Capabilities that both sides declare
    private static final int CLIENT_LONG_PASSWORD = 1;
    private static final int CLIENT_FOUND_ROWS = 1 << 1;
    private static final int CLIENT_LONG_FLAG = 1 << 2;
    private static final int CLIENT_CONNECT_WITH_DB = 1 << 3;
    private static final int CLIENT_PROTOCOL_41 = 1 << 9;
    private static final int CLIENT_SSL = 1 << 11;
    private static final int CLIENT_TRANSACTIONS = 1 << 13;
    private static final int CLIENT_SECURE_CONNECTION = 1 << 15;
    private static final int CLIENT_PLUGIN_AUTH = 1 << 19;
    private static final int CLIENT_PLUGIN_AUTH_LENENC = 1 << 21;
    private static final int CLIENT_DEPRECATE_EOF = 1 << 24;
    // In particular not CLIENT_LOCAL_FILES, with which the server could read files of the client, and
    // not CLIENT_MULTI_STATEMENTS, which makes SQL injections worse
    private static final int REQUIRED_CAPABILITIES = CLIENT_LONG_PASSWORD | CLIENT_LONG_FLAG | CLIENT_PROTOCOL_41
            | CLIENT_TRANSACTIONS | CLIENT_SECURE_CONNECTION | CLIENT_PLUGIN_AUTH | CLIENT_PLUGIN_AUTH_LENENC
            | CLIENT_DEPRECATE_EOF;

    private static final int SERVER_STATUS_IN_TRANS = 1;
    private static final int SERVER_STATUS_AUTOCOMMIT = 1 << 1;
    private static final int SERVER_MORE_RESULTS_EXISTS = 1 << 3;

    private static final int UTF8MB4_0900_AI_CI = 255;

    private static final int COM_QUIT = 0x01;
    private static final int COM_QUERY = 0x03;
    private static final int COM_PING = 0x0e;
    private static final int COM_STMT_PREPARE = 0x16;
    private static final int COM_STMT_EXECUTE = 0x17;
    private static final int COM_STMT_CLOSE = 0x19;

    private static final int OK = 0x00;
    private static final int LOCAL_INFILE = 0xfb;
    private static final int END_OF_ROWS = 0xfe;
    private static final int ERROR = 0xff;

    private static final int MAX_CACHED_STATEMENTS = 256;
    private static final int MAX_AUTHENTICATION_STEPS = 10;
    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(5);

    private static final System.Logger LOG = System.getLogger(MySqlConnection.class.getName());

    private record Prepared(int id, int parameterCount) {}

    private final MySqlOptions options;
    private final SocketConnection socket;
    private final SessionState state;
    private final PacketChannel channel;

    private final Map<String, Prepared> statements = new LinkedHashMap<>(16, 0.75f, true);
    private final List<Integer> closedStatements = new ArrayList<>();

    private long connectionId;
    private int serverMaxPacket = Integer.MAX_VALUE;
    private String serverId = "";
    private boolean rollsBackOnLockTimeout;
    /** Whether the server has ended the transaction because of an error, which the user must notice. */
    private boolean transactionLost;

    private MySqlConnection(MySqlOptions options, Socket socket) throws IOException {
        this.options = options;
        this.socket = new SocketConnection(socket, WRITE_TIMEOUT);
        this.state = new SessionState(switch (sslMode()) {
            case DISABLED -> TlsMode.DISABLED;
            case PREFERRED -> TlsMode.PREFERRED;
            default -> TlsMode.REQUIRED;
        });
        this.channel = new PacketChannel(this.socket, options.maxAllowedPacket());
    }

    static MySqlConnection connect(MySqlOptions options, Deadline limit) {
        Duration timeout = limit.remaining().compareTo(options.connectTimeout()) < 0
                ? limit.remaining() : options.connectTimeout();
        Deadline deadline = Deadline.after(timeout);
        IOException failure = null;
        try {
            for (InetAddress address : InetAddress.getAllByName(options.host())) {
                var socket = new Socket();
                try {
                    socket.connect(new InetSocketAddress(address, options.port()),
                            (int) Math.max(1, deadline.remaining().toMillis()));
                    socket.setTcpNoDelay(true);
                    socket.setKeepAlive(true);
                } catch (IOException e) {
                    socket.close();
                    failure = e;
                    continue;
                }
                var connection = new MySqlConnection(options, socket);
                Watchdog.add(connection.socket);
                try {
                    connection.open(deadline);
                    return connection;
                } catch (Throwable e) {
                    connection.state.abort();
                    connection.release();
                    throw e;
                }
            }
        } catch (IOException e) {
            failure = e;
        }
        throw new CannotGetConnectionException("Cannot connect to MySQL at " + options + ": " + failure, failure);
    }

    /** By default, verifies every server except those on the same machine. */
    private SslMode sslMode() {
        return options.sslMode() != null ? options.sslMode()
                : socket.socket().getInetAddress().isLoopbackAddress() ? SslMode.PREFERRED : SslMode.VERIFY_IDENTITY;
    }

    private void open(Deadline deadline) throws IOException {
        socket.readBy(deadline);
        authenticate(deadline);
        // Makes dates and times independent of the settings of the server
        execute("SET time_zone = '+00:00', autocommit = 1", deadline);
        try (var settings = select("SELECT @@server_uuid, @@max_allowed_packet, @@innodb_rollback_on_timeout", deadline)) {
            settings.next();
            serverId = settings.getString(1);
            serverMaxPacket = Math.toIntExact(settings.getLong(2));
            rollsBackOnLockTimeout = settings.getBoolean(3);
        }
    }

    private void authenticate(Deadline deadline) throws IOException {
        byte[] packet = channel.read();
        if (packet.length > 0 && (packet[0] & 0xff) == ERROR) {
            // For example, too many connections
            throw readError(packet);
        }
        var greeting = new PacketReader(packet);
        if (greeting.integer(1) != 10) {
            throw new MalformedPacketException("Unsupported protocol version. Is this a MySQL server?");
        }
        greeting.nullTerminated();
        connectionId = greeting.integer(4);
        var scrambleBytes = new ByteArrayOutputStream();
        scrambleBytes.writeBytes(greeting.bytes(8));
        long capabilities = greeting.skip(1).integer(2);
        capabilities |= greeting.skip(3).integer(2) << 16;
        int length = (int) greeting.integer(1);
        scrambleBytes.writeBytes(greeting.skip(10).bytes(Math.max(12, length - 9)));
        if (greeting.remaining() > 0) {
            // The scramble is followed by NUL
            greeting.skip(1);
        }
        byte[] scramble = scrambleBytes.toByteArray();
        String method = greeting.nullTerminated();
        if ((capabilities & REQUIRED_CAPABILITIES) != REQUIRED_CAPABILITIES) {
            throw new IOException("The server lacks required features; MySQL 8.4 or later is supported");
        }

        int clientCapabilities = REQUIRED_CAPABILITIES
                | (options.useAffectedRows() ? 0 : CLIENT_FOUND_ROWS)
                | (options.database().isEmpty() ? 0 : CLIENT_CONNECT_WITH_DB);
        if (!state.greeting((capabilities & CLIENT_SSL) != 0)) {
            throw new IOException("The server does not support TLS, which sslMode=" + sslMode() + " requires");
        }
        if (state.phase() == Phase.HANDSHAKE) {
            clientCapabilities |= CLIENT_SSL;
            channel.write(handshakeHeader(clientCapabilities).toByteArray());
            startTls(deadline);
            state.tlsEstablished();
        }

        byte[] response = Authentication.respond(method, options.password(), scramble);
        if (response == null) {
            // The server will ask for the right method
            method = Authentication.CACHING_SHA2;
            response = Authentication.respond(method, options.password(), scramble);
        }
        var handshake = handshakeHeader(clientCapabilities).nullTerminated(options.username()).prefixed(response);
        if (!options.database().isEmpty()) {
            handshake.nullTerminated(options.database());
        }
        channel.write(handshake.nullTerminated(method).toByteArray());

        for (int step = 0; step < MAX_AUTHENTICATION_STEPS; step++) {
            packet = channel.read();
            var in = new PacketReader(packet);
            switch ((int) in.integer(1)) {
                case OK -> {
                    state.authenticated();
                    return;
                }
                case ERROR -> throw readError(packet);
                // Another method
                case 0xfe -> {
                    method = in.nullTerminated();
                    byte[] data = in.rest();
                    if (data.length < 20) {
                        throw new MalformedPacketException("Invalid authentication data");
                    }
                    scramble = Arrays.copyOf(data, 20);
                    response = Authentication.respond(method, options.password(), scramble);
                    if (response == null) {
                        throw new IOException("Unsupported authentication method " + method);
                    }
                    channel.write(response);
                }
                case 0x01 -> {
                    if (!method.equals(Authentication.CACHING_SHA2)) {
                        throw new MalformedPacketException("Unexpected authentication data");
                    }
                    switch ((int) in.integer(1)) {
                        // The server knows the password already, and sends OK next
                        case 3 -> { }
                        case 4 -> sendPassword(scramble);
                        default -> throw new MalformedPacketException("Unexpected authentication data");
                    }
                }
                default -> throw new MalformedPacketException("Unexpected packet during authentication");
            }
        }
        throw new MalformedPacketException("The authentication does not end");
    }

    private static PacketWriter handshakeHeader(int capabilities) {
        return new PacketWriter().integer(capabilities, 4).integer(PacketChannel.MAX_PART, 4)
                .integer(UTF8MB4_0900_AI_CI, 1).bytes(new byte[23]);
    }

    private void startTls(Deadline deadline) throws IOException {
        SslMode mode = sslMode();
        var context = TlsContexts.create(mode, options.trust());
        try {
            socket.startClientTls(context.getSocketFactory(), options.host(), mode == SslMode.VERIFY_IDENTITY,
                    deadline.remaining());
        } catch (SSLException e) {
            if (mode != SslMode.VERIFY_CA && mode != SslMode.VERIFY_IDENTITY) {
                throw e;
            }
            throw new IOException("Cannot verify the server with sslMode=" + mode + ". Set trustCertificateKeyStoreUrl "
                    + "to the certificate of its authority. sslMode=REQUIRED would only encrypt, and not protect against "
                    + "servers that impersonate the real one", e);
        }
    }

    /** Called if the server has not stored a digest of the password yet, for example after a restart. */
    private void sendPassword(byte[] scramble) throws IOException {
        if (state.isTls()) {
            state.passwordRequested();
            channel.write(new PacketWriter().nullTerminated(options.password()).toByteArray());
            return;
        }
        if (!options.allowPublicKeyRetrieval()) {
            state.passwordRequested();
            throw new IOException("The server asks for the password, which is not sent without TLS. Use TLS, or set "
                    + "allowPublicKeyRetrieval=true if nobody can intercept the connection");
        }
        channel.write(new byte[] {2});
        var in = new PacketReader(channel.read());
        if (in.integer(1) != 1) {
            throw new MalformedPacketException("Expected a public key");
        }
        channel.write(Authentication.encrypt(options.password(), scramble, in.rest()));
    }

    @Override
    public ResultSet query(String sql, List<?> parameters, Duration timeout) {
        Deadline deadline = timeout == null ? null : Deadline.after(timeout);
        return switch (run(sql, parameters, deadline)) {
            case MySqlResultSet resultSet -> resultSet;
            default -> throw new InvalidDataAccessApiUsageException("The statement returned no rows. Use update()", null);
        };
    }

    @Override
    public UpdateResult update(String sql, List<?> parameters, Duration timeout) {
        Deadline deadline = timeout == null ? null : Deadline.after(timeout);
        return switch (run(sql, parameters, deadline)) {
            case MySqlResultSet resultSet -> {
                resultSet.close();
                throw new InvalidDataAccessApiUsageException("The statement returned rows. Use query()", null);
            }
            case UpdateResult result -> result;
            default -> throw new AssertionError();
        };
    }

    private MySqlResultSet select(String sql, Deadline deadline) {
        return (MySqlResultSet) run(sql, List.of(), deadline);
    }

    private void execute(String sql, Deadline deadline) {
        run(sql, List.of(), deadline);
    }

    /** Returns either a {@link MySqlResultSet} or an {@link UpdateResult}. */
    private Object run(String sql, List<?> parameters, Deadline deadline) {
        if (transactionLost) {
            throw new DataAccessException("The database has rolled back the transaction because of an earlier error. "
                    + "It cannot be continued", null);
        }
        if (parameters.isEmpty()) {
            byte[] command = new PacketWriter().integer(COM_QUERY, 1)
                    .bytes(sql.getBytes(StandardCharsets.UTF_8)).toByteArray();
            return exchange(command, deadline, () -> readResponse(false, deadline));
        }
        // Encoded first, so that unsupported values do not cause any communication
        var encoded = parameters.stream().map(Parameter::of).toList();
        Prepared statement = prepare(sql, deadline);
        if (statement.parameterCount != encoded.size()) {
            throw new InvalidDataAccessApiUsageException("The statement has " + statement.parameterCount
                    + " parameters, but " + encoded.size() + " values were given", null);
        }
        return exchange(executeCommand(statement, encoded), deadline, () -> readResponse(true, deadline));
    }

    private static byte[] executeCommand(Prepared statement, List<Parameter> parameters) {
        var command = new PacketWriter().integer(COM_STMT_EXECUTE, 1).integer(statement.id, 4)
                // No cursor, one iteration
                .integer(0, 1).integer(1, 4);
        var nulls = new byte[(parameters.size() + 7) / 8];
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).value() == null) {
                nulls[i / 8] |= (byte) (1 << i % 8);
            }
        }
        // The types follow
        command.bytes(nulls).integer(1, 1);
        parameters.forEach(parameter -> command.integer(parameter.type(), 2));
        parameters.stream().map(Parameter::value).filter(Objects::nonNull).forEach(command::bytes);
        return command.toByteArray();
    }

    private Prepared prepare(String sql, Deadline deadline) {
        Prepared cached = statements.get(sql);
        if (cached != null) {
            return cached;
        }
        byte[] command = new PacketWriter().integer(COM_STMT_PREPARE, 1)
                .bytes(sql.getBytes(StandardCharsets.UTF_8)).toByteArray();
        Prepared prepared = exchange(command, deadline, () -> {
            byte[] packet = channel.read();
            var in = new PacketReader(packet);
            int header = (int) in.integer(1);
            if (header == ERROR) {
                throw fail(packet);
            } else if (header != OK) {
                throw new MalformedPacketException("Unexpected response to a statement");
            }
            int id = (int) in.integer(4);
            int columnCount = (int) in.integer(2);
            int parameterCount = (int) in.integer(2);
            // The definitions are repeated when the statement runs
            for (int i = 0; i < columnCount + parameterCount; i++) {
                channel.read();
            }
            state.prepared();
            return new Prepared(id, parameterCount);
        });
        statements.put(sql, prepared);
        if (statements.size() > MAX_CACHED_STATEMENTS) {
            var eldest = statements.entrySet().iterator();
            closedStatements.add(eldest.next().getValue().id);
            eldest.remove();
        }
        return prepared;
    }

    @FunctionalInterface
    private interface Response<T> {
        T read() throws IOException;
    }

    /** Sends a command and reads the response, or its beginning. Closes the session if this fails. */
    private <T> T exchange(byte[] command, Deadline deadline, Response<T> response) {
        if (command.length > serverMaxPacket) {
            throw new InvalidDataAccessApiUsageException("The statement and its parameters have " + command.length
                    + " bytes, but the server accepts only " + serverMaxPacket + " (max_allowed_packet)", null);
        }
        switch (state.phase()) {
            case READY -> state.send();
            case CLOSED -> throw new DataAccessResourceFailureException("The connection is closed", null);
            default -> throw new InvalidDataAccessApiUsageException(
                    "The result of the previous query must be closed first", null);
        }
        return guard(deadline, () -> {
            for (int id : closedStatements) {
                channel.resetSequence();
                channel.write(new PacketWriter().integer(COM_STMT_CLOSE, 1).integer(id, 4).toByteArray());
            }
            closedStatements.clear();
            channel.resetSequence();
            channel.write(command);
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
            state.abort();
            release();
            throw new DataAccessResourceFailureException(e.getMessage(), e);
        } catch (IOException e) {
            abort();
            throw new DataAccessResourceFailureException("The connection to the server was lost: " + e.getMessage(), e);
        } catch (DataAccessException e) {
            // Reported by the server, after which the session continues
            throw e;
        } catch (Throwable e) {
            abort();
            throw e;
        }
    }

    private Object readResponse(boolean binary, Deadline deadline) throws IOException {
        byte[] packet = channel.read();
        var in = new PacketReader(packet);
        int header = packet.length == 0 ? -1 : packet[0] & 0xff;
        switch (header) {
            case OK -> {
                return readOk(packet);
            }
            case ERROR -> throw fail(packet);
            case LOCAL_INFILE -> throw new MalformedPacketException("The server asks for a local file, which is refused");
            default -> {
                long count = in.prefixedInteger();
                if (count < 1 || count > 4096) {
                    throw new MalformedPacketException("Invalid number of columns");
                }
                state.resultSet();
                var columns = new ArrayList<Column>();
                for (int i = 0; i < count; i++) {
                    columns.add(Column.read(new PacketReader(channel.read())));
                }
                state.columnsRead();
                return new MySqlResultSet(this, columns, binary, deadline);
            }
        }
    }

    @FunctionalInterface
    interface RowParser {
        byte[][] parse(byte[] packet) throws IOException;
    }

    /** Returns the next row, or null after the last one. */
    byte[][] readRow(RowParser parser, Deadline deadline) {
        if (state.phase() != Phase.ROWS) {
            throw new DataAccessResourceFailureException("The connection is closed", null);
        }
        return guard(deadline, () -> {
            byte[] packet = channel.read();
            int header = packet.length == 0 ? -1 : packet[0] & 0xff;
            if (header == ERROR) {
                throw fail(packet);
            }
            // The first value of a row can start with the same byte, but only if it is longer
            if (header == END_OF_ROWS && packet.length < PacketChannel.MAX_PART) {
                readOk(packet);
                return null;
            }
            return parser.parse(packet);
        });
    }

    private UpdateResult readOk(byte[] packet) throws IOException {
        var in = new PacketReader(packet).skip(1);
        long affected = in.prefixedInteger();
        long insertId = in.prefixedInteger();
        int status = (int) in.integer(2);
        if ((status & SERVER_MORE_RESULTS_EXISTS) != 0) {
            throw new MalformedPacketException("Unexpected second result");
        }
        // Without autocommit, the next statement would silently start a transaction
        state.ok((status & SERVER_STATUS_IN_TRANS) != 0 || (status & SERVER_STATUS_AUTOCOMMIT) == 0);
        return new UpdateResult(affected, insertId == 0 ? null
                : insertId > 0 ? (Number) insertId : new BigInteger(Long.toUnsignedString(insertId)));
    }

    /** Processes an error that ends a response. Returns the exception to throw. */
    private DataAccessException fail(byte[] packet) throws IOException {
        DataAccessException exception = readError(packet);
        int code = exception.getErrorCode();
        state.error();
        if (MySqlErrors.isFatal(code)) {
            state.abort();
            release();
        } else if (state.isInTransaction() && (code == MySqlErrors.DEADLOCK
                || code == MySqlErrors.LOCK_WAIT_TIMEOUT && rollsBackOnLockTimeout)) {
            transactionLost = true;
        }
        return exception;
    }

    private static DataAccessException readError(byte[] packet) throws IOException {
        var in = new PacketReader(packet).skip(1);
        int code = (int) in.integer(2);
        String message = new String(in.rest(), StandardCharsets.UTF_8);
        String state = "HY000";
        // Missing if the server refuses the connection right away
        if (message.startsWith("#") && message.length() >= 6) {
            state = message.substring(1, 6);
            message = message.substring(6);
        }
        return MySqlErrors.translate(code, state, message);
    }

    @Override
    public void begin(Isolation isolation, boolean readOnly) {
        if (state.isInTransaction()) {
            throw new InvalidDataAccessApiUsageException("A transaction is already in progress", null);
        }
        if (isolation != Isolation.DEFAULT) {
            // Applies only to the next transaction
            execute("SET TRANSACTION ISOLATION LEVEL " + isolation.name().replace('_', ' '), null);
        }
        execute(readOnly ? "START TRANSACTION READ ONLY" : "START TRANSACTION", null);
    }

    @Override
    public void commit() {
        execute("COMMIT", null);
    }

    @Override
    public void rollback() {
        transactionLost = false;
        execute("ROLLBACK", null);
    }

    @Override
    public boolean isReusable() {
        return state.isReusable();
    }

    @Override
    public boolean isValid(Duration timeout) {
        try {
            exchange(new byte[] {COM_PING}, Deadline.after(timeout), () -> readOk(channel.read()));
            return true;
        } catch (DataAccessException _) {
            return false;
        }
    }

    @Override
    public void abort() {
        Phase previous = state.abort();
        release();
        if (previous == Phase.AWAITING || previous == Phase.COLUMNS || previous == Phase.ROWS) {
            // The server does not notice by itself that nobody waits for the statement anymore
            Thread.ofVirtual().name("mysql-kill").start(this::kill);
        }
    }

    /**
     * Stops the statement that this closed session was running. Kills the whole session, because
     * its number is never reused, whereas killing a statement could hit the next one.
     */
    private void kill() {
        try (var other = connect(options, Deadline.after(KILL_TIMEOUT))) {
            // A load balancer could have selected a different server, on which the number means nothing
            if (!serverId.isEmpty() && serverId.equals(other.serverId)) {
                other.execute("KILL " + connectionId, Deadline.after(KILL_TIMEOUT));
            }
        } catch (DataAccessException e) {
            LOG.log(System.Logger.Level.DEBUG, "Cannot stop the statement of connection " + connectionId, e);
        }
    }

    /** Closes the session when nobody wants the rest of the rows. The server notices that while sending them. */
    void abandon() {
        state.abort();
        release();
    }

    private void release() {
        Watchdog.remove(socket);
        socket.abort();
    }

    @Override
    public void close() {
        if (state.abort() == Phase.READY) {
            try {
                channel.resetSequence();
                channel.write(new byte[] {COM_QUIT});
            } catch (IOException _) {
                // Closing is enough
            }
        }
        Watchdog.remove(socket);
        socket.close();
    }
}
