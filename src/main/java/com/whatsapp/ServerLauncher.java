
package com.whatsapp;

import com.whatsapp.server.Server;

public class ServerLauncher {

    public static void main(String[] args) {

        Server server = new Server();

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "server-shutdown"));

        server.start();
    }
}
