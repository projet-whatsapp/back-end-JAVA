
package com.whatsapp.test;

import com.whatsapp.client.ClientSocket;

public class ClientSocketTest {

    public static void main(String[] args) {

        ClientSocket client = new ClientSocket();

        // Connexion
        if (client.connect()) {

            // Recevoir le message CONNECTED
            System.out.println(client.receiveMessage());

            // Envoyer PING
            client.sendMessage("PING");

            // Recevoir PONG
            System.out.println(client.receiveMessage());

            // Déconnexion
            client.sendMessage("QUIT");
            System.out.println(client.receiveMessage());

            client.disconnect();
        }
    }
}
