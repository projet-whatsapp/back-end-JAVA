
package com.whatsapp.client;

import com.whatsapp.protocol.Protocol;
import com.google.gson.JsonElement;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

public class ClientSocket {

    private static final String HOST = "localhost";
    private static final int PORT = 5000;

    private Socket socket;
    private BufferedReader input;
    private PrintWriter output;

    public boolean connect() {
        try {
            socket = new Socket(HOST, PORT);

            input = new BufferedReader(
                    new InputStreamReader(
                            socket.getInputStream(),
                            StandardCharsets.UTF_8
                    )
            );

            output = new PrintWriter(
                    new OutputStreamWriter(
                            socket.getOutputStream(),
                            StandardCharsets.UTF_8
                    ),
                    true
            );

            String response = Protocol.readFrame(
                    input,
                    Protocol.MAX_RESPONSE_LENGTH
            );

            if (response == null || !response.startsWith("CONNECTED|")) {
                disconnect();
                return false;
            }

            return true;

        } catch (IOException e) {
            System.out.println("Connection error: " + e.getMessage());
            disconnect();
            return false;
        }
    }

    // Existing legacy login
    public synchronized boolean login(String phone, String password) {
        if (!isConnected() || phone == null || password == null
                || phone.isEmpty() || password.isEmpty()) {
            return false;
        }

        String encodedPassword = Base64.getEncoder()
                .encodeToString(password.getBytes(StandardCharsets.UTF_8));

        sendMessage("LOGIN|" + phone + "|" + encodedPassword);

        String response = receiveMessage();

        return "LOGIN_SUCCESS".equals(response);
    }

    // Send a JSON request and receive its JSON response
    public synchronized Protocol.Envelope sendRequest(
            String type,
            Object payload
    ) throws IOException {

        if (!isConnected()) {
            throw new IOException("Client is not connected to the server.");
        }

        String requestId = UUID.randomUUID().toString();

        Protocol.Envelope request =
                Protocol.Envelope.request(requestId, type, payload);

        String json = Protocol.JSON.toJson(request);

        output.println(json);

        if (output.checkError()) {
            throw new IOException("Failed to send request to server.");
        }

        String responseJson = Protocol.readFrame(
                input,
                Protocol.MAX_RESPONSE_LENGTH
        );

        if (responseJson == null) {
            throw new IOException("Server closed the connection.");
        }

        Protocol.Envelope response =
                Protocol.JSON.fromJson(responseJson, Protocol.Envelope.class);

        if (response == null
                || !requestId.equals(response.requestId())) {
            throw new IOException("Invalid server response.");
        }

        if (!response.success()) {
            throw new IOException(
                    response.error() != null
                            ? response.error()
                            : "Request failed."
            );
        }

        return response;
    }

    // Update the connected user's profile
    public JsonElement updateProfile(
            String username,
            String fullName,
            String phoneNumber
    ) throws IOException {

        Map<String, Object> payload = Map.of(
                "username", username,
                "fullName", fullName,
                "phoneNumber", phoneNumber
        );

        Protocol.Envelope response =
                sendRequest("UPDATE_PROFILE", payload);

        return response.payload();
    }

    public void sendMessage(String message) {
        if (isConnected()) {
            output.println(message);
        }
    }

    public String receiveMessage() {
        try {
            if (isConnected()) {
                return input.readLine();
            }
        } catch (IOException e) {
            System.out.println("Receive error: " + e.getMessage());
        }

        return null;
    }

    public void disconnect() {
        try {
            if (socket != null && !socket.isClosed()) {
                if (output != null) {
                    output.println("QUIT");
                }

                socket.close();
            }
        } catch (IOException e) {
            System.out.println("Disconnect error: " + e.getMessage());
        }
    }

    public boolean isConnected() {
        return socket != null
                && socket.isConnected()
                && !socket.isClosed();
    }
}
