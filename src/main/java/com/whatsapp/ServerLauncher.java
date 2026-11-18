
package com.whatsapp;

import com.whatsapp.server.Server;

public class ServerLauncher {

    public static void main(String[] args) {

        Server server = new Server();

        server.start();
    }
}
