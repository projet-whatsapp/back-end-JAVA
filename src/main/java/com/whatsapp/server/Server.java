package com.whatsapp.server;

import com.whatsapp.dao.UserDAO;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.media.WebRtcSignaling;
import com.whatsapp.repository.ChatRepository;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Objects;
import java.nio.file.Path;
public class Server implements AutoCloseable {
    private final String bindHost;
    private final int port;
    private final ChatRepository repository;
    private final UserDAO userDAO;
    private final ClientManager clientManager = new ClientManager();
    private MediaTransferServer mediaTransferServer;
    private final Path mediaStorageDirectory =
            Path.of("uploads").toAbsolutePath().normalize();
    private final CallManager callManager = new CallManager();
    private final WebRtcSignaling webRtcSignaling = new WebRtcSignaling(callManager, clientManager);
    private volatile ServerSocket serverSocket;
    private volatile boolean stopping;

    public Server() {
        this(Protocol.setting("chat.server.bind", "CHAT_SERVER_BIND", "127.0.0.1"),
                Integer.parseInt(Protocol.setting("chat.server.port", "CHAT_SERVER_PORT", "5000")),
                new ChatRepository());

        this.mediaTransferServer =
                new MediaTransferServer(5001, mediaStorageDirectory);
    }

    public Server(int port, ChatRepository repository) {
        this("127.0.0.1", port, repository);
    }

    public Server(int port, ChatRepository repository, UserDAO userDAO) {
        this("127.0.0.1", port, repository, userDAO);
    }

    public Server(String bindHost, int port, ChatRepository repository) {
        this(bindHost, port, repository, new UserDAO());
    }

    public Server(String bindHost, int port, ChatRepository repository, UserDAO userDAO) {
        this.bindHost = Objects.requireNonNull(bindHost);
        if (port < 0 || port > 65_535) { throw new IllegalArgumentException("Invalid server port."); }
        this.port = port;
        this.repository = Objects.requireNonNull(repository);
        this.userDAO = Objects.requireNonNull(userDAO);
    }

    /** Blocks until stop() is called. Run on a background thread when embedded. */
    public void start() {
        synchronized (this) {
            if (serverSocket != null || stopping) {
                throw new IllegalStateException("This server has already been started or stopped.");
            }
            try {
                ServerSocket listener = new ServerSocket();
                listener.setReuseAddress(true);
                try {
                    listener.bind(new InetSocketAddress(bindHost, port));
                } catch (IOException exception) {
                    listener.close();
                    throw exception;
                }
                serverSocket = listener;
            } catch (IOException exception) {
                throw new IllegalStateException("Cannot start chat server on " + bindHost + ":" + port, exception);
            }
        }
        System.out.println("Chat server listening on " + bindHost + ":" + getPort());
        if (mediaTransferServer != null) {
            try {
                mediaTransferServer.start();
            } catch (IOException exception) {
                throw new IllegalStateException("Cannot start media server.", exception);
            }
        }
        try {
            while (!stopping) {
                Socket socket = serverSocket.accept();
                synchronized (this) {
                    if (stopping) {
                        socket.close();
                        break;
                    }
                    socket.setTcpNoDelay(true);
                    ClientHandler handler = new ClientHandler(
                            socket, clientManager, repository, userDAO, mediaStorageDirectory
                    );                    clientManager.addClient(handler);
                    ClientHandler handler = new ClientHandler(socket, clientManager, repository, userDAO, callManager, webRtcSignaling);
                    clientManager.addClient(handler);
                    Thread.ofVirtual().name("chat-client-" + handler.getClientId()).start(handler);
                }
            }
        } catch (IOException exception) {
            if (!stopping) { throw new IllegalStateException("Chat server stopped unexpectedly.", exception); }
        } finally { stop(); }
    }

    public int getPort() {
        ServerSocket listener = serverSocket;
        return listener == null ? 0 : listener.getLocalPort();
    }

    public synchronized void stop() {
        stopping = true;

        if (mediaTransferServer != null) {
            mediaTransferServer.close();
        }

        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) { }
        }
        clientManager.closeAll();
    }

    @Override
    public void close() { stop(); }
}
